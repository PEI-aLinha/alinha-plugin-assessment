package pt.alinha.assessment.internal

import org.springframework.dao.ConcurrencyFailureException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import pt.alinha.assessment.internal.persistence.EvidenceWithdrawalEntity
import pt.alinha.assessment.internal.persistence.EvidenceWithdrawalRepository
import pt.alinha.assessment.internal.persistence.ProviderEvidenceEntity
import pt.alinha.assessment.internal.persistence.ProviderEvidenceRepository
import pt.alinha.core.compliance.Answer
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.EvidenceCollected
import pt.alinha.pluginapi.EvidenceOutcome
import pt.alinha.pluginapi.EvidenceStrength
import pt.alinha.pluginapi.EvidenceWithdrawn
import java.sql.SQLException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val MAX_ATTEMPTS = 3
private const val UNIQUE_VIOLATION = "23505"

/**
 * Keeps the providers' evidence (as#10, FR37, FR38) so the questionnaire can show which questions a provider verified
 * or contradicted. The recipe of docs/tenancy.md rule 4: `@Async @TransactionalEventListener` (after the publisher's
 * commit, on another thread), then [ProviderEvidenceRecorder], which runs as the event's tenant. `fallbackExecution`:
 * evidence published outside a transaction is stored too, rather than dropped without a trace.
 */
@Component
class ProviderEvidenceListener(private val recorder: ProviderEvidenceRecorder) {
    @Async
    @TransactionalEventListener(fallbackExecution = true)
    fun on(event: EvidenceCollected) = recorder.record(event)

    @Async
    @TransactionalEventListener(fallbackExecution = true)
    fun on(event: EvidenceWithdrawn) = recorder.withdraw(event)
}

/**
 * Stores one `EvidenceCollected`, or drops a provider's rows on `EvidenceWithdrawn`: `runAs(event)`, then its own transaction, so another tenant's evidence is never
 * touched.
 *
 * The event has no check id, and a provider gives each run new evidence ids. A tenant has one connection per provider,
 * so one run covers all its checks, and every event of a run has the same `occurredAt`. Of each provider and control
 * only the newest results are kept: a newer result removes the older ones, an older one arriving late is ignored, and
 * the same event twice writes nothing (same evidence id). A control a newer run says nothing about keeps its rows;
 * which of them still count is [standing]'s: a failure does, a pass does not. So the outcome does not depend on the
 * order the events arrive in, and nothing recovers without a pass.
 *
 * Evidence never sets an answer: it is shown beside the self-reported answer and given to the Compliance Engine, on
 * submit and in the live state, which stays the only source of control status (RNF05). It is a copy of what the
 * provider stored and audited, so it is not audited again.
 */
@Component
class ProviderEvidenceRecorder(
    private val tenants: TenantContext,
    private val tx: TransactionTemplate,
    private val evidence: ProviderEvidenceRepository,
    private val withdrawals: EvidenceWithdrawalRepository,
    private val liveState: LiveStateScheduler,
) {
    /** The provider's evidence up to the event no longer counts; the organization is evaluated again. */
    fun withdraw(event: EvidenceWithdrawn) {
        tenants.runAs(event) { retryOnConflict { tx.execute { drop(event) } } }
        liveState.request(event.tenantId)
    }

    private fun drop(event: EvidenceWithdrawn) {
        val at = event.occurredAt.truncatedTo(ChronoUnit.MICROS)
        val last = withdrawals.findAllBy().firstOrNull { it.provider == event.provider }
        // The latest one wins, whatever order they arrive in.
        if (last == null) {
            withdrawals.save(EvidenceWithdrawalEntity(UUID.randomUUID(), event.provider, at))
        } else if (at > last.withdrawnAt) {
            last.withdrawnAt = at
        }
        evidence.findAllByProviderOrderByIdAsc(event.provider).filter { it.collectedAt <= at }.forEach(evidence::delete)
    }

    fun record(event: EvidenceCollected) {
        val stored = tenants.runAs(event) { retryOnConflict { tx.execute { store(event) } } }
        if (stored == true) liveState.request(event.tenantId)
    }

    /** True when the evidence was new, so the organization has to be re-evaluated. */
    private fun store(event: EvidenceCollected): Boolean {
        // The column keeps microseconds and a provider's clock has nanoseconds: compared untruncated, the second event
        // of a run would look newer (and delete the first one's rows) or older (and be ignored).
        val run = event.occurredAt.truncatedTo(ChronoUnit.MICROS)
        // Ordered by id, so two runs deleting the same rows lock them in the same order and do not deadlock.
        val kept = evidence.findAllByProviderOrderByIdAsc(event.provider)
        if (kept.any { it.evidenceId == event.evidenceId }) return false
        val controls = event.controlIds - kept.filter { it.collectedAt > run }.map { it.controlId }.toSet()
        if (controls.isEmpty()) return false
        kept.filter { it.controlId in controls && it.collectedAt < run }.forEach(evidence::delete)
        controls.forEach { controlId ->
            evidence.save(
                ProviderEvidenceEntity(
                    UUID.randomUUID(), event.provider, event.evidenceId, controlId, event.outcome, event.strength,
                    run,
                ),
            )
        }
        return true
    }

    /**
     * Events of the same run, or the same event twice, at once: one transaction fails on the unique key, or on rows
     * another one already deleted, and a new transaction then sees what the other committed. Any other failure, or the
     * last one, propagates to the core's async handler, which logs it with the event's tenant and correlation id.
     */
    private fun <T> retryOnConflict(block: () -> T): T {
        var attempt = 1
        while (true) {
            try {
                return block()
            } catch (e: RuntimeException) {
                if (!retriable(e) || attempt >= MAX_ATTEMPTS) throw e
                attempt++
            }
        }
    }

    private fun retriable(e: RuntimeException) = when (e) {
        is ConcurrencyFailureException -> true
        is DataIntegrityViolationException ->
            generateSequence<Throwable>(e) { it.cause }.any { it is SQLException && it.sqlState == UNIQUE_VIOLATION }
        else -> false
    }
}

/** One provider result shown with a question. */
data class EvidenceView(val provider: String, val outcome: String, val strength: String, val collectedAt: Instant)

/**
 * What the providers say about a question's control (as#10). `verified`: nothing failed and at least one result was
 * technically or continuously verified. `not-satisfied`: a result failed, whatever its strength (a failed check is
 * evidence of a gap). [conflict]: the self-reported answer is "yes" but a provider says it is not so, for the consultant
 * to look at. Never a control status: that is the Compliance Engine's (RNF05).
 */
data class VerificationView(val status: String, val conflict: Boolean, val evidence: List<EvidenceView>)

/** Null when there is nothing to show: no evidence, or only weaker results that passed. [rows] are [standing] ones. */
internal fun verificationOf(rows: List<ProviderEvidenceEntity>?, answer: Answer?): VerificationView? {
    val latest = rows.orEmpty()
    val failed = latest.any { it.outcome == EvidenceOutcome.NOT_SATISFIED }
    if (!failed && latest.none { it.strength.isAtLeast(EvidenceStrength.TECHNICALLY_VERIFIED) }) return null
    return VerificationView(
        status = if (failed) "not-satisfied" else "verified",
        conflict = failed && answer == Answer.YES,
        evidence = latest.sortedWith(compareBy({ it.provider }, { it.outcome })).map {
            EvidenceView(it.provider, it.outcome.name.lowercase().replace('_', '-'), it.strength.name.lowercase().replace('_', '-'), it.collectedAt)
        },
    )
}

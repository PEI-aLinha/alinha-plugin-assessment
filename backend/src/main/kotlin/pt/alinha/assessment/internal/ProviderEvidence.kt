package pt.alinha.assessment.internal

import org.springframework.dao.ConcurrencyFailureException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import pt.alinha.assessment.internal.persistence.ProviderEvidenceEntity
import pt.alinha.assessment.internal.persistence.ProviderEvidenceRepository
import pt.alinha.core.compliance.Answer
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.EvidenceCollected
import pt.alinha.pluginapi.EvidenceOutcome
import pt.alinha.pluginapi.EvidenceStrength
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
}

/**
 * Stores one `EvidenceCollected`: `runAs(event)`, then its own transaction, so another tenant's evidence is never
 * touched.
 *
 * The event has no check id, and a provider gives each run new evidence ids. A tenant has one connection per provider,
 * so one run covers all its checks, and every event of a run has the same `occurredAt`: the provider's latest run is
 * its current state. A newer run removes all the provider's older rows, for every control, so a control the new run no
 * longer covers does not keep an old result. An event older than what is kept is ignored, and the same event twice
 * writes nothing (same evidence id). A run that produces no event at all leaves the previous one in place.
 *
 * Evidence never sets an answer or a result: it is shown beside the self-reported answer, and the Compliance Engine
 * stays the only source of control status (RNF05). It is a copy of what the provider stored and audited, so it is not
 * audited again.
 */
@Component
class ProviderEvidenceRecorder(
    private val tenants: TenantContext,
    private val tx: TransactionTemplate,
    private val evidence: ProviderEvidenceRepository,
) {
    fun record(event: EvidenceCollected) {
        tenants.runAs(event) { retryOnConflict { tx.executeWithoutResult { store(event) } } }
    }

    private fun store(event: EvidenceCollected) {
        // The column keeps microseconds and a provider's clock has nanoseconds: compared untruncated, the second event
        // of a run would look newer (and delete the first one's rows) or older (and be ignored).
        val run = event.occurredAt.truncatedTo(ChronoUnit.MICROS)
        // Ordered by id, so two runs deleting the same rows lock them in the same order and do not deadlock.
        val kept = evidence.findAllByProviderOrderByIdAsc(event.provider)
        if (kept.any { it.evidenceId == event.evidenceId || it.collectedAt > run }) return
        kept.filter { it.collectedAt < run }.forEach(evidence::delete)
        event.controlIds.forEach { controlId ->
            evidence.save(
                ProviderEvidenceEntity(
                    UUID.randomUUID(), event.provider, event.evidenceId, controlId, event.outcome, event.strength,
                    run,
                ),
            )
        }
    }

    /**
     * Events of the same run, or the same event twice, at once: one transaction fails on the unique key, or on rows
     * another one already deleted, and a new transaction then sees what the other committed. Any other failure, or the
     * last one, propagates to the core's async handler, which logs it with the event's tenant and correlation id.
     */
    private fun retryOnConflict(block: () -> Unit) {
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

/**
 * Null when there is nothing to show: no evidence, or only weaker results that passed. Of each provider only its latest
 * run counts, even if two runs were briefly both stored.
 */
internal fun verificationOf(rows: List<ProviderEvidenceEntity>?, answer: Answer?): VerificationView? {
    val latest = rows.orEmpty().groupBy { it.provider }.values.flatMap { ofProvider ->
        val last = ofProvider.maxOf { it.collectedAt }
        ofProvider.filter { it.collectedAt == last }
    }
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

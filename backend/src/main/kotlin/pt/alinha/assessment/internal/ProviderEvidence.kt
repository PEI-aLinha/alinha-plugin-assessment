package pt.alinha.assessment.internal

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
import java.sql.SQLException
import java.time.Instant
import java.util.UUID

private const val MAX_ATTEMPTS = 3
private const val UNIQUE_VIOLATION = "23505"

/**
 * Keeps the providers' evidence (as#10, FR37, FR38) so the questionnaire can show which questions a provider verified
 * or contradicted. The recipe of docs/tenancy.md rule 4: `@Async @TransactionalEventListener` (after the publisher's
 * commit, on another thread), then `runAs(event)`, and only then the transaction; another tenant's assessment is never
 * touched.
 *
 * The event has no check id, and a provider gives each run new evidence ids. A tenant has one connection per provider,
 * so one run covers all its checks, and every event of a run has the same `occurredAt`: per provider and control, the
 * latest run is the current state. Older rows of that provider and control are removed when a newer run arrives, and an
 * event older than what is kept is ignored. The same event twice writes nothing (same evidence id).
 *
 * Evidence never sets an answer or a result: it is shown beside the self-reported answer (verified, or a conflict), and
 * the Compliance Engine stays the only source of control status (RNF05). It is a copy of what the provider stored and
 * audited, so it is not audited again.
 */
@Component
class ProviderEvidenceListener(
    private val tenants: TenantContext,
    private val tx: TransactionTemplate,
    private val evidence: ProviderEvidenceRepository,
) {
    @Async
    @TransactionalEventListener(fallbackExecution = true)
    fun on(event: EvidenceCollected) {
        tenants.runAs(event) { retryOnConflict { tx.executeWithoutResult { record(event) } } }
    }

    private fun record(event: EvidenceCollected) {
        for (controlId in event.controlIds) {
            val kept = evidence.findAllByProviderAndControlId(event.provider, controlId)
            if (kept.any { it.evidenceId == event.evidenceId }) continue
            if (kept.any { it.collectedAt > event.occurredAt }) continue
            kept.filter { it.collectedAt < event.occurredAt }.forEach(evidence::delete)
            evidence.save(
                ProviderEvidenceEntity(
                    UUID.randomUUID(), event.provider, event.evidenceId, controlId, event.outcome, event.strength,
                    event.occurredAt,
                ),
            )
        }
    }

    /**
     * Two events of the same run, or the same event twice, at once: one commit fails on the unique key, and a new
     * transaction then sees the committed row. Any other failure, or the last one, propagates to the core's async
     * handler, which logs it with the event's tenant and correlation id.
     */
    private fun retryOnConflict(block: () -> Unit) {
        var attempt = 1
        while (true) {
            try {
                return block()
            } catch (e: DataIntegrityViolationException) {
                val duplicate = generateSequence<Throwable>(e) { it.cause }.any { it is SQLException && it.sqlState == UNIQUE_VIOLATION }
                if (!duplicate || attempt >= MAX_ATTEMPTS) throw e
                attempt++
            }
        }
    }
}

/** One provider result shown with a question. */
data class EvidenceView(val provider: String, val outcome: String, val strength: String, val collectedAt: Instant)

/**
 * What the providers say about a question's control (as#10). `verified`: every result passed. `not-satisfied`: at
 * least one failed. [conflict]: the self-reported answer is "yes" but a provider says it is not so, for the consultant
 * to look at. Never a control status: that is the Compliance Engine's (RNF05).
 */
data class VerificationView(val status: String, val conflict: Boolean, val evidence: List<EvidenceView>)

internal fun verificationOf(rows: List<ProviderEvidenceEntity>?, answer: Answer?): VerificationView? {
    if (rows.isNullOrEmpty()) return null
    val failed = rows.any { it.outcome == EvidenceOutcome.NOT_SATISFIED }
    return VerificationView(
        status = if (failed) "not-satisfied" else "verified",
        conflict = failed && answer == Answer.YES,
        evidence = rows.sortedWith(compareBy({ it.provider }, { it.outcome })).map {
            EvidenceView(it.provider, it.outcome.name.lowercase().replace('_', '-'), it.strength.name.lowercase().replace('_', '-'), it.collectedAt)
        },
    )
}

package pt.alinha.assessment.internal

import org.springframework.stereotype.Component
import pt.alinha.assessment.internal.persistence.EvidenceWithdrawalRepository
import pt.alinha.assessment.internal.persistence.ProviderEvidenceEntity
import pt.alinha.assessment.internal.persistence.ProviderEvidenceRepository
import pt.alinha.assessment.internal.persistence.StoredEvidence
import pt.alinha.core.compliance.Evidence
import pt.alinha.core.compliance.GapReason
import pt.alinha.pluginapi.EvidenceOutcome
import pt.alinha.pluginapi.EvidenceStrength
import pt.alinha.core.compliance.EvidenceStrength as EngineStrength

/** The evidence that counts today (assessment#70), for the questionnaire's controls: see [standing]. */
@Component
class CurrentEvidence(
    private val evidence: ProviderEvidenceRepository,
    private val withdrawals: EvidenceWithdrawalRepository,
) {
    /**
     * The standing rows of [controlIds]. All of the organization's rows are read: which run is a provider's latest
     * cannot be told from these controls' rows alone. Runs in the caller's transaction.
     */
    fun rows(controlIds: Collection<String>): List<ProviderEvidenceEntity> {
        val wanted = controlIds.toSet()
        return standing(notWithdrawn()).filter { it.controlId in wanted }
    }

    /**
     * The (control, provider) pairs whose newest result is a pass, standing or not: what shows that a failure was
     * answered and not only withdrawn. A pass older than the provider's latest run answers it just the same.
     */
    fun passes(): Set<Pair<String, String>> =
        notWithdrawn().filter { it.outcome == EvidenceOutcome.SATISFIED }.map { it.controlId to it.provider }.toSet()

    /** Checked on read too: a result collected before a withdrawal may be stored after it. */
    private fun notWithdrawn(): List<ProviderEvidenceEntity> {
        val withdrawn = withdrawals.findAllBy().associate { it.provider to it.withdrawnAt }
        return evidence.findAllBy().filter { row -> withdrawn[row.provider]?.let { row.collectedAt > it } ?: true }
    }

    /** In a fixed order, so the same evidence is always stored the same way. */
    fun of(controlIds: Collection<String>): List<StoredEvidence> =
        rows(controlIds)
            .map { StoredEvidence(it.controlId, it.provider, it.evidenceId, it.outcome, it.strength, it.collectedAt) }
            .sortedWith(compareBy({ it.controlId }, { it.provider }, { it.evidenceId.toString() }))
}

/**
 * What counts, of each provider and control: the newest results it has for that control, if they are of its latest run,
 * or failed. A run with no result for a control (a check it could not read, a partial collection) says nothing about
 * it, so an earlier failure stands until that provider reports the control again; an earlier pass does not.
 */
internal fun standing(rows: List<ProviderEvidenceEntity>): List<ProviderEvidenceEntity> =
    rows.groupBy { it.provider }.values.flatMap { ofProvider ->
        val latestRun = ofProvider.maxOf { it.collectedAt }
        ofProvider.groupBy { it.controlId }.values.flatMap { ofControl ->
            val newest = ofControl.maxOf { it.collectedAt }
            ofControl.filter {
                it.collectedAt == newest && (newest == latestRun || it.outcome == EvidenceOutcome.NOT_SATISFIED)
            }
        }
    }

internal fun StoredEvidence.forEngine() = Evidence(
    controlId = controlId,
    strength = strength.forEngine(),
    satisfied = outcome == EvidenceOutcome.SATISFIED,
    ref = "$provider:$evidenceId",
)

private fun EvidenceStrength.forEngine(): EngineStrength = when (this) {
    EvidenceStrength.SELF_REPORTED -> EngineStrength.SELF_REPORTED
    EvidenceStrength.DOCUMENT_VERIFIED -> EngineStrength.DOCUMENT_VERIFIED
    EvidenceStrength.TECHNICALLY_VERIFIED -> EngineStrength.TECHNICALLY_VERIFIED
    EvidenceStrength.CONTINUOUSLY_VERIFIED -> EngineStrength.CONTINUOUSLY_VERIFIED
}

/** The providers whose failed checks count against [controlId] (the engine ignores weaker failures). */
internal fun List<StoredEvidence>.failingProviders(controlId: String): List<String> =
    filter {
        it.controlId == controlId && it.outcome == EvidenceOutcome.NOT_SATISFIED &&
            it.strength.isAtLeast(EvidenceStrength.TECHNICALLY_VERIFIED)
    }.map { it.provider }.distinct().sorted()

/** The contract's value of a reason, e.g. `evidence-failed`. */
internal fun GapReason.wire(): String = name.lowercase().replace('_', '-')

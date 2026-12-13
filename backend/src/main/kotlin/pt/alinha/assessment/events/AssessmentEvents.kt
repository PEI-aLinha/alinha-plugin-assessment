package pt.alinha.assessment.events

import pt.alinha.pluginapi.DomainEvent
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.util.UUID

// Events published by this plugin (listed in plugin.yaml > publishes). They carry ids only.
//
// `runAs` must start outside a transaction, so listeners use `@Async @TransactionalEventListener` with no
// `@Transactional`, and open the transaction inside `tenants.runAs(event) { ... }` (docs/events.md in the main repo).

/** The organization submitted the assessment: its answers are frozen (assessment#5, FR10). */
data class AssessmentSubmitted(
    override val tenantId: TenantId,
    override val correlationId: UUID,
    val assessmentId: UUID,
    override val occurredAt: Instant = Instant.now(),
) : DomainEvent

/**
 * The Compliance Engine computed the assessment's results; they wait for the consultant (assessment#8). The
 * framework and catalogue version let a listener (dashboard-reports) group results without reading them back.
 *
 * [coverage] (0..1), [openGaps] (controls not compliant) and [engineVersion] are the engine's own figures for this
 * evaluation, so a read model can copy them from the event: a replay then rebuilds them, and an event delivered late
 * never takes a newer evaluation's figures (dashboard-reports#26). Counts and a share only, no personal data. Added
 * after the event was first published, so they default to null for anyone who builds the event without them.
 * [evaluatedControls] is how many controls the engine evaluated, the denominator of [coverage] and of [openGaps]
 * ("N of M controls"); null when the publisher does not say.
 */
data class AssessmentEvaluated(
    override val tenantId: TenantId,
    override val correlationId: UUID,
    val assessmentId: UUID,
    val framework: String,
    val catalogueVersion: Int,
    override val occurredAt: Instant = Instant.now(),
    val coverage: Double? = null,
    val openGaps: Int? = null,
    val engineVersion: String? = null,
    val evaluatedControls: Int? = null,
) : DomainEvent

/**
 * The consultant validated the assessment's results and its roadmap (assessment#8, FR11, FR14): only from then does
 * the client see them. It is also the consultant's approval of the AI-drafted roadmap: nothing AI-generated reaches the
 * client before it (AI Act; docs/events.md in the main repo). [validatedBy] is the consultant's token `sub`.
 *
 * Defined with the roadmap so its consumers (dashboard-reports, notifications) can be written against it; the
 * validation step of assessment#8 publishes it, and adds it to plugin.yaml > publishes in the same change.
 */
data class RoadmapValidated(
    override val tenantId: TenantId,
    override val correlationId: UUID,
    val assessmentId: UUID,
    val roadmapId: UUID,
    val validatedBy: String,
    override val occurredAt: Instant = Instant.now(),
    /** The consultant left a message for the client; its text is never in the event. */
    val hasNote: Boolean = false,
) : DomainEvent

/**
 * New evidence changed what holds for a validated assessment of [framework]: the controls it now fails
 * ([newlyFailing], told once until they recover) and those it no longer fails ([recovered]). Ids only. Published in
 * the transaction that stored the live state; the stored results are unchanged.
 */
data class ComplianceStateChanged(
    override val tenantId: TenantId,
    override val correlationId: UUID,
    override val occurredAt: Instant,
    val assessmentId: UUID,
    val framework: String,
    val newlyFailing: Set<String>,
    val recovered: Set<String>,
) : DomainEvent

/**
 * The consultant gave an evaluated assessment back to the client with a comment: its answers can change again, its
 * unvalidated results and roadmap are discarded and a new submission recomputes them. The reason is a comment of the
 * assessment's review thread (read it through the API); the event carries ids only, so notifications can tell the
 * client's responsible person. [returnedBy] is the consultant's token `sub`.
 */
data class AssessmentReturned(
    override val tenantId: TenantId,
    override val correlationId: UUID,
    val assessmentId: UUID,
    val returnedBy: String,
    override val occurredAt: Instant = Instant.now(),
) : DomainEvent

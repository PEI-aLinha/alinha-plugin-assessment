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
) : DomainEvent

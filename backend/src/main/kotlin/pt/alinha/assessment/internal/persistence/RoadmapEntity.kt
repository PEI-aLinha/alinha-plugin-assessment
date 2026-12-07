package pt.alinha.assessment.internal.persistence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import pt.alinha.assessment.internal.domain.ActionOwner
import pt.alinha.assessment.internal.domain.ActionPriority
import pt.alinha.assessment.internal.domain.AiOrderStatus
import pt.alinha.core.tenant.TenantOwnedEntity
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The roadmap planned for one assessment on submit (assessment#6), with the rules version that planned it. */
@Entity
@Table(schema = "assessment", name = "roadmap")
class RoadmapEntity(
    @Id val id: UUID,
    @Column(name = "assessment_id", updatable = false) val assessmentId: UUID,
    @Column(name = "rules_version", updatable = false) val rulesVersion: String,
    @Column(name = "generated_at", updatable = false) val generatedAt: Instant,
) : TenantOwnedEntity() {
    /** The AI's proposed order (RF22): null on a roadmap planned before it existed. */
    @Enumerated(EnumType.STRING) @Column(name = "ai_status") var aiStatus: AiOrderStatus? = null

    /** The `AiGateway.requestDraft` id: a draft for any other request is stale and ignored. */
    @Column(name = "ai_request_id") var aiRequestId: UUID? = null

    /** `AiDraftFailure` name when [aiStatus] is FAILED. */
    @Column(name = "ai_failure") var aiFailure: String? = null

    /** Provenance of the stored order (RNF14), set with READY. */
    @Column(name = "ai_model") var aiModel: String? = null
    @Column(name = "ai_prompt_version") var aiPromptVersion: String? = null
    @Column(name = "ai_generated_at") var aiGeneratedAt: Instant? = null
}

/** One action of a [RoadmapEntity]. */
@Entity
@Table(schema = "assessment", name = "roadmap_action")
class RoadmapActionEntity(
    @Id val id: UUID,
    @Column(name = "roadmap_id", updatable = false) val roadmapId: UUID,
    @Column(updatable = false) val position: Int,
    /** Null for a proposed action, which closes no catalogue control. */
    @Column(name = "control_id", updatable = false) val controlId: String?,
    @Column(updatable = false) val title: String,
    @Enumerated(EnumType.STRING) @Column(updatable = false) val priority: ActionPriority,
    @Enumerated(EnumType.STRING) @Column(updatable = false) val owner: ActionOwner,
    @Column(name = "due_on", updatable = false) val dueOn: LocalDate?,
    /** JSON array of strings. */
    @JdbcTypeCode(SqlTypes.JSON) @Column(name = "legal_references", updatable = false) val legalReferences: String,
    /** JSON array of strings. */
    @JdbcTypeCode(SqlTypes.JSON) @Column(updatable = false) val evidence: String,
    /** Proposed by a consultant (for example from the risk register), not planned from the catalogue. */
    @Column(updatable = false) val proposed: Boolean = false,
) : TenantOwnedEntity() {
    /** The AI's proposed position (1 first), once its order is READY; null for a proposal. */
    @Column(name = "ai_rank") var aiRank: Int? = null

    /** Why the AI put the action there (plain Portuguese, AI-generated). */
    @Column(name = "ai_rationale") var aiRationale: String? = null
}

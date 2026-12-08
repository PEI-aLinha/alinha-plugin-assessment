package pt.alinha.assessment.internal.persistence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import pt.alinha.core.tenant.TenantOwnedEntity
import java.time.Instant
import java.util.UUID

/** What the consultant decided about one AI suggestion. Only [ACCEPTED] items ever reach the client. */
enum class SuggestionDecision { PENDING, ACCEPTED, REJECTED }

/**
 * The AI's suggested order for a roadmap (FR21, FR22), with the provenance RNF14 asks. Never edited: the consultant
 * can only discard it (while none of its items is accepted) and ask for a new one. A discarded suggestion is kept.
 */
@Entity
@Table(schema = "assessment", name = "ai_suggestion")
class AiSuggestionEntity(
    @Id val id: UUID,
    @Column(name = "roadmap_id", updatable = false) val roadmapId: UUID,
    @Column(updatable = false) val model: String,
    @Column(name = "prompt_version", updatable = false) val promptVersion: String,
    /** JSON array of strings. */
    @JdbcTypeCode(SqlTypes.JSON) @Column(updatable = false) val sources: String,
    @Column(name = "generated_at", updatable = false) val generatedAt: Instant,
    @Column(name = "ai_generated", updatable = false) val aiGenerated: Boolean,
    @Column(name = "created_at", updatable = false) val createdAt: Instant,
) : TenantOwnedEntity() {
    @Column(name = "discarded_at") var discardedAt: Instant? = null
    @Column(name = "discarded_by") var discardedBy: String? = null
}

/** One suggested action of an [AiSuggestionEntity]; the decision is the only thing that changes. */
@Entity
@Table(schema = "assessment", name = "ai_suggestion_item")
class AiSuggestionItemEntity(
    @Id val id: UUID,
    @Column(name = "suggestion_id", updatable = false) val suggestionId: UUID,
    @Column(name = "action_id", updatable = false) val actionId: UUID,
    @Column(name = "suggested_rank", updatable = false) val suggestedRank: Int,
    @Column(updatable = false) val rationale: String,
    /** JSON array of strings. */
    @JdbcTypeCode(SqlTypes.JSON) @Column(updatable = false) val sources: String,
) : TenantOwnedEntity() {
    @Enumerated(EnumType.STRING) var decision: SuggestionDecision = SuggestionDecision.PENDING
    @Column(name = "decided_by") var decidedBy: String? = null
    @Column(name = "decided_at") var decidedAt: Instant? = null
}

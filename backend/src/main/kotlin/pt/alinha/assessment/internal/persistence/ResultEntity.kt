package pt.alinha.assessment.internal.persistence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import pt.alinha.core.tenant.TenantOwnedEntity
import pt.alinha.pluginapi.EvidenceOutcome
import pt.alinha.pluginapi.EvidenceStrength
import java.time.Instant
import java.util.UUID

/**
 * What the Compliance Engine computed for one assessment on submit. Never updated (RNF05). Levels are level ids of
 * the catalogue's scale (ADR 0007), not enum names, so other scales need no migration.
 */
@Entity
@Table(schema = "assessment", name = "result")
class ResultEntity(
    @Id val id: UUID,
    @Column(name = "assessment_id", updatable = false) val assessmentId: UUID,
    @Column(name = "engine_version", updatable = false) val engineVersion: String,
    @Column(name = "current_level", updatable = false) val currentLevel: String?,
    @Column(name = "target_level", updatable = false) val targetLevel: String,
    @Column(updatable = false) val coverage: Double,
    /** The [StoredControl]s as JSON, in catalogue order. */
    @JdbcTypeCode(SqlTypes.JSON) @Column(updatable = false) val controls: String,
    @Column(name = "evaluated_at", updatable = false) val evaluatedAt: Instant,
    /** The engine's whole Evaluation as JSON (alinha#235); null for results stored before it was kept. */
    @JdbcTypeCode(SqlTypes.JSON) @Column(updatable = false) val evaluation: String? = null,
    /** The [StoredEvidence]s the engine was given (assessment#70); null for results stored before it was kept. */
    @JdbcTypeCode(SqlTypes.JSON) @Column(updatable = false) val evidence: String? = null,
) : TenantOwnedEntity()

/** One control in [ResultEntity.controls]: a level id and the status enum name. */
data class StoredControl(val controlId: String, val level: String, val status: String)

/** One provider result in [ResultEntity.evidence] and given to the engine. */
data class StoredEvidence(
    val controlId: String,
    val provider: String,
    val evidenceId: UUID,
    val outcome: EvidenceOutcome,
    val strength: EvidenceStrength,
    val collectedAt: Instant,
)

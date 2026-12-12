package pt.alinha.assessment.internal.persistence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import org.springframework.data.repository.Repository
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.compliance.GapReason
import pt.alinha.core.tenant.TenantOwnedEntity
import java.time.Instant
import java.util.UUID

/** A control's live state in one assessment: what the engine says with today's evidence. */
@Entity
@Table(schema = "assessment", name = "control_state")
class ControlStateEntity(
    @Id val id: UUID,
    @Column(name = "assessment_id", nullable = false, updatable = false) val assessmentId: UUID,
    @Column(name = "control_id", nullable = false, updatable = false) val controlId: String,
    @Enumerated(EnumType.STRING) @Column(nullable = false) var status: ControlStatus,
    @Enumerated(EnumType.STRING) var reason: GapReason?,
    /** JSON array of the providers whose failed checks make it a gap. */
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false) var providers: String,
    @Column(nullable = false) var announced: Boolean,
    @Column(name = "task_assigned", nullable = false) var taskAssigned: Boolean,
    @Column(name = "changed_at", nullable = false) var changedAt: Instant,
) : TenantOwnedEntity()

/** Same rule as AssessmentRepository: derived queries only, always filtered by tenant. */
interface ControlStateRepository : Repository<ControlStateEntity, UUID> {
    fun save(entity: ControlStateEntity): ControlStateEntity

    fun findAllByAssessmentId(assessmentId: UUID): List<ControlStateEntity>
}

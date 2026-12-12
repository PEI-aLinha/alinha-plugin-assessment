package pt.alinha.assessment.internal.persistence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.repository.Repository
import pt.alinha.core.tenant.TenantOwnedEntity
import pt.alinha.pluginapi.EvidenceOutcome
import pt.alinha.pluginapi.EvidenceStrength
import java.time.Instant
import java.util.UUID

/**
 * One provider result for one control (as#10), from an `EvidenceCollected` event. Never written by a person: the
 * provider that collected it audited it. Rows are only added and removed, never changed.
 */
@Entity
@Table(schema = "assessment", name = "evidence")
class ProviderEvidenceEntity(
    @Id val id: UUID,
    @Column(nullable = false, updatable = false) val provider: String,
    @Column(name = "evidence_id", nullable = false, updatable = false) val evidenceId: UUID,
    @Column(name = "control_id", nullable = false, updatable = false) val controlId: String,
    @Enumerated(EnumType.STRING) @Column(nullable = false, updatable = false) val outcome: EvidenceOutcome,
    @Enumerated(EnumType.STRING) @Column(nullable = false, updatable = false) val strength: EvidenceStrength,
    @Column(name = "collected_at", nullable = false, updatable = false) val collectedAt: Instant,
) : TenantOwnedEntity()

/** Same rule as AssessmentRepository: derived queries only, always filtered by tenant. */
interface ProviderEvidenceRepository : Repository<ProviderEvidenceEntity, UUID> {
    fun save(entity: ProviderEvidenceEntity): ProviderEvidenceEntity

    fun delete(entity: ProviderEvidenceEntity)

    /** Every row of the organization: a few per provider and control. */
    fun findAllBy(): List<ProviderEvidenceEntity>

    /** Every control's rows of one provider, so a newer result can replace the older ones. */
    fun findAllByProviderOrderByIdAsc(provider: String): List<ProviderEvidenceEntity>
}

/** The last time a provider withdrew its evidence: nothing it collected up to then counts (EvidenceWithdrawn). */
@Entity
@Table(schema = "assessment", name = "evidence_withdrawal")
class EvidenceWithdrawalEntity(
    @Id val id: UUID,
    @Column(nullable = false, updatable = false) val provider: String,
    @Column(name = "withdrawn_at", nullable = false) var withdrawnAt: Instant,
) : TenantOwnedEntity()

/** Same rule as AssessmentRepository: derived queries only, always filtered by tenant. */
interface EvidenceWithdrawalRepository : Repository<EvidenceWithdrawalEntity, UUID> {
    fun save(entity: EvidenceWithdrawalEntity): EvidenceWithdrawalEntity

    fun findAllBy(): List<EvidenceWithdrawalEntity>
}

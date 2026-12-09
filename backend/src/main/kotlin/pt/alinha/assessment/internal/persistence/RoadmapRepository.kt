package pt.alinha.assessment.internal.persistence

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import java.util.UUID

/** Reads only, derived queries filtered by tenant; inserts go through `EntityManager.persist` (ids are ours). */
interface RoadmapRepository : Repository<RoadmapEntity, UUID> {
    /** Every roadmap of the organization (one per submitted assessment); `CurrentRoadmaps` picks one per framework. */
    fun findAllBy(): List<RoadmapEntity>

    /** A roadmap, row locked until the transaction ends, so two proposals never take the same position. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findForUpdateById(id: UUID): RoadmapEntity?

    /** The roadmap's assessment id, as a scalar: no entity loaded, so a later row lock reads it fresh. */
    @Query("select r.assessmentId from RoadmapEntity r where r.id = :id")
    fun findAssessmentIdById(id: UUID): UUID?
}

interface RoadmapActionRepository : Repository<RoadmapActionEntity, UUID> {
    fun findAllByRoadmapIdAndProposedFalseOrderByPosition(roadmapId: UUID): List<RoadmapActionEntity>

    /** The proposals made on [roadmapIds] (the roadmaps of one framework), whichever of them is current. */
    fun findAllByProposedTrueAndRoadmapIdIn(roadmapIds: Collection<UUID>): List<RoadmapActionEntity>

    /** Every action of the roadmap, proposed ones too, in the roadmap's order. */
    fun findAllByRoadmapIdOrderByPosition(roadmapId: UUID): List<RoadmapActionEntity>

    fun findAllByIdIn(ids: Collection<UUID>): List<RoadmapActionEntity>

    fun findFirstByRoadmapIdOrderByPositionDesc(roadmapId: UUID): RoadmapActionEntity?
}

package pt.alinha.assessment.internal.persistence

import org.springframework.data.repository.Repository
import java.util.UUID

/**
 * A plain Repository, not JpaRepository, like [AssessmentRepository]: findById/findAll do not exist, so every lookup
 * is a derived query, which always carries Hibernate's tenant restriction.
 */
interface AiSuggestionRepository : Repository<AiSuggestionEntity, UUID> {
    fun saveAndFlush(entity: AiSuggestionEntity): AiSuggestionEntity

    /** The roadmap's live suggestion: the one not discarded (at most one, by a partial unique index). */
    fun findOneByRoadmapIdAndDiscardedAtIsNull(roadmapId: UUID): AiSuggestionEntity?
}

/** A plain Repository, as [AiSuggestionRepository]. */
interface AiSuggestionItemRepository : Repository<AiSuggestionItemEntity, UUID> {
    fun saveAndFlush(entity: AiSuggestionItemEntity): AiSuggestionItemEntity

    fun findAllBySuggestionId(suggestionId: UUID): List<AiSuggestionItemEntity>

    fun findOneByIdAndSuggestionId(id: UUID, suggestionId: UUID): AiSuggestionItemEntity?
}

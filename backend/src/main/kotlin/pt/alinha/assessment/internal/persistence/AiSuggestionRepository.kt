package pt.alinha.assessment.internal.persistence

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface AiSuggestionRepository : JpaRepository<AiSuggestionEntity, UUID> {
    /** The roadmap's live suggestion: the one not discarded (at most one, by a partial unique index). */
    fun findOneByRoadmapIdAndDiscardedAtIsNull(roadmapId: UUID): AiSuggestionEntity?
}

interface AiSuggestionItemRepository : JpaRepository<AiSuggestionItemEntity, UUID> {
    fun findAllBySuggestionId(suggestionId: UUID): List<AiSuggestionItemEntity>

    fun findOneByIdAndSuggestionId(id: UUID, suggestionId: UUID): AiSuggestionItemEntity?
}

package pt.alinha.assessment.internal.web

import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import pt.alinha.assessment.internal.AiSuggestionService
import pt.alinha.assessment.internal.AiSuggestionsView
import pt.alinha.core.access.RequiresPermission
import java.util.UUID

/** The AI's suggested order of an assessment's roadmap (FR21, FR22): the consultant's tool. */
@RestController
@RequestMapping("/api/assessment")
class AiSuggestionController(private val suggestions: AiSuggestionService) {

    /** Asks the AI Gateway once; asking again returns the stored suggestion. Never an error because the AI failed. */
    @RequiresPermission("assessment", "review")
    @PostMapping("/assessments/{assessmentId}/ai-suggestions")
    fun request(@PathVariable assessmentId: UUID): AiSuggestionsView = suggestions.request(assessmentId)
}

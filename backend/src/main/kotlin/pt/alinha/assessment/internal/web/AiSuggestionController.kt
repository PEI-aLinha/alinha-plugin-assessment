package pt.alinha.assessment.internal.web

import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import pt.alinha.assessment.internal.AiSuggestionService
import pt.alinha.assessment.internal.AiSuggestionsView
import pt.alinha.assessment.internal.InvalidSuggestionDecisionException
import pt.alinha.assessment.internal.persistence.SuggestionDecision
import pt.alinha.core.access.Permissions
import pt.alinha.core.access.RequiresPermission
import java.util.UUID

/** Body of `PUT .../ai-suggestions/items/{itemId}`: `accepted` or `rejected`. Nullable so a missing value is a 400, not unreadable. */
data class AiSuggestionDecisionRequest(val decision: String? = null)

/** The AI's suggested order of an assessment's roadmap (FR21, FR22): the consultant's tool. */
@RestController
@RequestMapping("/api/assessment")
class AiSuggestionController(
    private val suggestions: AiSuggestionService,
    private val permissions: Permissions,
) {

    /**
     * Asks the AI Gateway once; asking again returns the stored suggestion until it is discarded. Never an error because
     * the AI failed; 409 when the assessment is not (or no longer, once the AI answers) `evaluated`.
     */
    @RequiresPermission("assessment", "review")
    @PostMapping("/assessments/{assessmentId}/ai-suggestions")
    fun request(@PathVariable("assessmentId") assessmentId: UUID): AiSuggestionsView = suggestions.request(assessmentId)

    /**
     * The consultant sees every item; the client's people nothing before the roadmap is validated and only accepted
     * items after. A reviewer is whoever holds `assessment:review`, as for the results.
     */
    @RequiresPermission("assessment", "read")
    @GetMapping("/assessments/{assessmentId}/ai-suggestions")
    fun read(@PathVariable assessmentId: UUID): AiSuggestionsView =
        suggestions.read(assessmentId, reviewer = permissions.has("assessment", "review"))

    /** Discards the suggestion while none of its items is accepted, so a new one can be asked for. */
    @RequiresPermission("assessment", "review")
    @DeleteMapping("/assessments/{assessmentId}/ai-suggestions")
    fun discard(@PathVariable assessmentId: UUID, request: HttpServletRequest): AiSuggestionsView =
        suggestions.discard(assessmentId, discardedBy = request.userPrincipal.name)

    /** Accepts or rejects one item; it can change until the assessment is validated. */
    @RequiresPermission("assessment", "review")
    @PutMapping("/assessments/{assessmentId}/ai-suggestions/items/{itemId}")
    fun decide(
        @PathVariable assessmentId: UUID,
        @PathVariable itemId: UUID,
        @RequestBody body: AiSuggestionDecisionRequest,
        request: HttpServletRequest,
    ): AiSuggestionsView {
        val decision = when (body.decision) {
            "accepted" -> SuggestionDecision.ACCEPTED
            "rejected" -> SuggestionDecision.REJECTED
            else -> throw InvalidSuggestionDecisionException(body.decision)
        }
        return suggestions.decide(assessmentId, itemId, decision, decidedBy = request.userPrincipal.name)
    }
}

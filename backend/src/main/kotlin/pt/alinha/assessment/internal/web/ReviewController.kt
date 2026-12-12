package pt.alinha.assessment.internal.web

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import pt.alinha.assessment.internal.AssessmentService
import pt.alinha.assessment.internal.AssessmentSummary
import pt.alinha.assessment.internal.CommentAuthor
import pt.alinha.assessment.internal.ReviewCommentView
import pt.alinha.assessment.internal.ReviewService
import pt.alinha.assessment.internal.persistence.CommentSide
import pt.alinha.core.access.Permissions
import pt.alinha.core.access.RequiresPermission
import java.util.UUID

/** Body of `POST /assessments/{id}/return`: why it goes back, in a few words. */
data class ReturnAssessmentRequest(val comment: String)

/** Body of `POST /assessments/{id}/comments`: on the whole assessment, a control or one of its questions. */
data class AddCommentRequest(val body: String, val controlId: String? = null, val questionId: String? = null)

/** The review thread of an assessment, shared by the consultant and the client's responsible person. */
@RestController
@RequestMapping("/api/assessment")
class ReviewController(
    private val review: ReviewService,
    private val assessments: AssessmentService,
    private val permissions: Permissions,
) {
    /** "Devolver ao cliente": evaluated -> draft, with the reason as the first message of the thread. */
    @RequiresPermission("assessment", "return")
    @PostMapping("/assessments/{assessmentId}/return")
    fun giveBack(
        @PathVariable("assessmentId") assessmentId: UUID,
        @RequestBody body: ReturnAssessmentRequest,
        request: HttpServletRequest,
    ): AssessmentSummary {
        review.giveBack(assessmentId, request.userPrincipal.name, body.comment)
        return assessments.summary(assessmentId)
    }

    @RequiresPermission("assessment", "read")
    @GetMapping("/assessments/{assessmentId}/comments")
    fun thread(@PathVariable("assessmentId") assessmentId: UUID): List<ReviewCommentView> = review.thread(assessmentId)

    @RequiresPermission("assessment", "comment")
    @PostMapping("/assessments/{assessmentId}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    fun comment(
        @PathVariable("assessmentId") assessmentId: UUID,
        @RequestBody body: AddCommentRequest,
        request: HttpServletRequest,
    ): ReviewCommentView {
        // The consultant's side is whoever may review (assessment:review), as for the results.
        val side = if (permissions.has("assessment", "review")) CommentSide.CONSULTANT else CommentSide.CLIENT
        return review.comment(assessmentId, CommentAuthor(request.userPrincipal.name, side), body.controlId, body.questionId, body.body)
    }
}

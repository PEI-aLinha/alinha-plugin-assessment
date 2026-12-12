package pt.alinha.assessment.internal.web

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import pt.alinha.assessment.internal.AssessmentDetail
import pt.alinha.assessment.internal.AssessmentPage
import pt.alinha.assessment.internal.AssessmentResults
import pt.alinha.assessment.internal.AssessmentService
import pt.alinha.assessment.internal.AssessmentSummary
import pt.alinha.assessment.internal.AssignedQuestion
import pt.alinha.assessment.internal.AssignedQuestionService
import pt.alinha.assessment.internal.DelegationService
import pt.alinha.assessment.internal.QuestionDelegation
import pt.alinha.assessment.internal.SavedAnswer
import pt.alinha.core.access.Permissions
import pt.alinha.core.access.RequiresPermission
import pt.alinha.core.compliance.Answer
import java.security.Principal
import java.time.LocalDate
import java.util.UUID

/**
 * Body of `POST /assessments`. The scope comes from the organization plugin (core#25): a `scope` still sent by an old
 * client is deprecated and ignored (unknown properties are not read).
 */
data class StartAssessmentRequest(val framework: String)

/**
 * Body of `PUT /assessments/{id}/answers/{questionId}` and of `PUT .../assigned-questions/{questionId}/answer`.
 * [version] is the answer's version the client last saw (0 when it saw none); without it the save is not checked
 * against changes made elsewhere (as#38).
 */
data class SaveAnswerRequest(val answer: Answer, val version: Int? = null)

/** Body of `PUT /assessments/{id}/delegations/{questionId}`: the analyst's `sub` and an optional due date (as#4). */
/** The optional message to the client; plain text. */
data class ValidateRoadmapRequest(val note: String? = null)

data class DelegateQuestionRequest(val assigneeId: String, val dueDate: LocalDate? = null)

@RestController
@RequestMapping("/api/assessment")
class AssessmentController(
    private val assessments: AssessmentService,
    private val assigned: AssignedQuestionService,
    private val delegations: DelegationService,
    private val permissions: Permissions,
) {

    @RequiresPermission("assessment", "start")
    @PostMapping("/assessments")
    @ResponseStatus(HttpStatus.CREATED)
    fun start(@RequestBody body: StartAssessmentRequest): AssessmentDetail = assessments.start(body.framework)

    @RequiresPermission("assessment", "read")
    @GetMapping("/assessments")
    fun list(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") pageSize: Int,
    ): AssessmentPage = assessments.list(page, pageSize)

    @RequiresPermission("assessment", "read")
    @GetMapping("/assessments/{assessmentId}")
    fun detail(@PathVariable("assessmentId") assessmentId: UUID): AssessmentDetail = assessments.detail(assessmentId)

    @RequiresPermission("assessment", "answer")
    @PutMapping("/assessments/{assessmentId}/answers/{questionId}")
    fun answer(
        @PathVariable("assessmentId") assessmentId: UUID,
        @PathVariable("questionId") questionId: String,
        @RequestBody body: SaveAnswerRequest,
        principal: Principal,
    ): SavedAnswer = assessments.saveAnswer(assessmentId, questionId, body.answer, body.version, principal.name)

    /**
     * One question delegated to the caller (assessment#37). The principal's name is the token's `sub`, the id tasks
     * are assigned to. 404 `QUESTION_NOT_ASSIGNED` without an open task for it.
     */
    @RequiresPermission("assessment", "answer-assigned")
    @GetMapping("/assessments/{assessmentId}/assigned-questions/{questionId}")
    fun assignedQuestion(
        @PathVariable("assessmentId") assessmentId: UUID,
        @PathVariable("questionId") questionId: String,
        principal: Principal,
    ): AssignedQuestion = assigned.question(assessmentId, questionId, principal.name)

    /** Saves the answer to a question delegated to the caller; same rules and audit as [answer]. */
    @RequiresPermission("assessment", "answer-assigned")
    @PutMapping("/assessments/{assessmentId}/assigned-questions/{questionId}/answer")
    fun answerAssigned(
        @PathVariable("assessmentId") assessmentId: UUID,
        @PathVariable("questionId") questionId: String,
        @RequestBody body: SaveAnswerRequest,
        principal: Principal,
    ): SavedAnswer = assigned.answer(assessmentId, questionId, body.answer, body.version, principal.name)

    /** The questions the Designated Officer delegated to analysts (as#4), open and done. */
    @RequiresPermission("assessment", "delegate")
    @GetMapping("/assessments/{assessmentId}/delegations")
    fun delegations(@PathVariable("assessmentId") assessmentId: UUID): List<QuestionDelegation> =
        delegations.delegations(assessmentId)

    /** Delegates one question to an analyst of the organization, as a task of theirs (as#4). */
    @RequiresPermission("assessment", "delegate")
    @PutMapping("/assessments/{assessmentId}/delegations/{questionId}")
    fun delegate(
        @PathVariable("assessmentId") assessmentId: UUID,
        @PathVariable("questionId") questionId: String,
        @RequestBody body: DelegateQuestionRequest,
    ): QuestionDelegation = delegations.delegate(assessmentId, questionId, body.assigneeId, body.dueDate)

    /** Takes a delegated question back; its task is removed (as#4). */
    @RequiresPermission("assessment", "delegate")
    @DeleteMapping("/assessments/{assessmentId}/delegations/{questionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun undelegate(@PathVariable("assessmentId") assessmentId: UUID, @PathVariable("questionId") questionId: String) =
        delegations.undelegate(assessmentId, questionId)

    @RequiresPermission("assessment", "submit")
    @PostMapping("/assessments/{assessmentId}/submit")
    fun submit(@PathVariable("assessmentId") assessmentId: UUID): AssessmentSummary = assessments.submit(assessmentId)

    /** The consultant validates the results and the roadmap; the client is told through RoadmapValidated (#8). */
    @RequiresPermission("assessment", "review")
    @PostMapping("/assessments/{assessmentId}/validate")
    fun validate(
        @PathVariable("assessmentId") assessmentId: UUID,
        request: HttpServletRequest,
        @RequestBody(required = false) body: ValidateRoadmapRequest?,
    ): AssessmentSummary =
        assessments.validate(assessmentId, validatedBy = request.userPrincipal.name, note = body?.note)

    /**
     * Everyone who reads assessments; the client's people only once the results are validated (assessment#8). A
     * reviewer is whoever holds `assessment:review`, in the registered role mapping.
     */
    @RequiresPermission("assessment", "read")
    @GetMapping("/assessments/{assessmentId}/results")
    fun results(@PathVariable("assessmentId") assessmentId: UUID): AssessmentResults =
        assessments.results(assessmentId, reviewer = permissions.has("assessment", "review"))
}

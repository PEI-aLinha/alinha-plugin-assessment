package pt.alinha.assessment.internal.web

import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import pt.alinha.assessment.internal.AiSuggestionHasAcceptedItemsException
import pt.alinha.assessment.internal.AiSuggestionNotFoundException
import pt.alinha.assessment.internal.AiSuggestionsClosedException
import pt.alinha.assessment.internal.InvalidSuggestionDecisionException
import pt.alinha.assessment.internal.AnswerChangedException
import pt.alinha.assessment.internal.AnswerNotOfferedException
import pt.alinha.assessment.internal.AssessmentAlreadyOpenException
import pt.alinha.assessment.internal.AssessmentIncompleteException
import pt.alinha.assessment.internal.AssigneeNotAnalystException
import pt.alinha.assessment.internal.InvalidActionProgressException
import pt.alinha.assessment.internal.RoadmapActionNotFoundException
import pt.alinha.assessment.internal.ResultsNotAvailableException
import pt.alinha.assessment.internal.InvalidProposalException
import pt.alinha.assessment.internal.InvalidValidationNoteException
import pt.alinha.assessment.internal.RoadmapNotFoundException
import pt.alinha.assessment.internal.AssessmentNotEditableException
import pt.alinha.assessment.internal.AssessmentNotFoundException
import pt.alinha.assessment.internal.AssessmentNotValidatableException
import pt.alinha.assessment.internal.AssessmentNotReturnableException
import pt.alinha.assessment.internal.CommentTargetNotFoundException
import pt.alinha.assessment.internal.InvalidReviewCommentException
import pt.alinha.assessment.internal.NobodyToRemindException
import pt.alinha.assessment.internal.ReminderTooSoonException
import pt.alinha.assessment.internal.ResultsUnderReviewException
import pt.alinha.assessment.internal.RoadmapNotPlannedException
import pt.alinha.assessment.internal.RoadmapUnderReviewException
import pt.alinha.assessment.internal.apiValue
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.CatalogueNotFoundException
import pt.alinha.assessment.internal.FrameworkNotInScopeException
import pt.alinha.assessment.internal.InvalidFrameworkException
import pt.alinha.assessment.internal.InvalidPageException
import pt.alinha.assessment.internal.QuestionNotAssignedException
import pt.alinha.assessment.internal.QuestionNotInAssessmentException
import pt.alinha.assessment.internal.ScopeNotAnsweredException
import tools.jackson.core.JacksonException

private const val VALIDATION_FAILED = "VALIDATION_FAILED"
private const val FIX_DATA = "Há dados por corrigir."
private const val INVALID_VALUE = "Este valor não é válido."
private const val UNREADABLE_BODY = "Não foi possível ler os dados enviados."
private const val MAX_CAUSE_DEPTH = 20

/** RFC 9457 Problem Details with `code` and `errors` (ADR 0003). `detail` is shown to the user, in Portuguese. */
@RestControllerAdvice(basePackageClasses = [AssessmentController::class])
class AssessmentProblems {

    /**
     * A body Jackson cannot read: malformed JSON, an unknown enum value or a missing field. Names the field when
     * Jackson knows it.
     */
    @ExceptionHandler
    fun unreadable(e: HttpMessageNotReadableException): ProblemDetail {
        val field = unreadableField(e)
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, VALIDATION_FAILED, if (field == null) UNREADABLE_BODY else FIX_DATA)
            .apply { setProperty("errors", listOfNotNull(field?.let { error(it, INVALID_VALUE) })) }
    }

    @ExceptionHandler
    fun invalidFramework(e: InvalidFrameworkException) =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, VALIDATION_FAILED, FIX_DATA)
            .apply { setProperty("errors", listOf(error("framework", "Este regulamento não é válido."))) }

    /** The contract declares `400` for the list's query parameters. */
    @ExceptionHandler
    fun invalidPage(e: InvalidPageException) =
        problem(HttpStatus.BAD_REQUEST, VALIDATION_FAILED, FIX_DATA)
            .apply { setProperty("errors", listOf(error(e.field, INVALID_VALUE))) }

    @ExceptionHandler
    fun notInScope(e: FrameworkNotInScopeException) = problem(
        HttpStatus.UNPROCESSABLE_CONTENT, "FRAMEWORK_NOT_IN_SCOPE",
        "Pelas respostas dadas, este regulamento não se aplica à sua organização.",
    )

    @ExceptionHandler
    fun scopeNotAnswered(e: ScopeNotAnsweredException) = problem(
        HttpStatus.CONFLICT, "SCOPE_NOT_ANSWERED",
        "Antes de começar, responda às perguntas do âmbito regulatório, na página da organização.",
    )

    @ExceptionHandler
    fun noCatalogue(e: CatalogueNotFoundException) = problem(
        HttpStatus.UNPROCESSABLE_CONTENT, "CATALOGUE_NOT_FOUND", "Ainda não há questionário para este regulamento.",
    )

    @ExceptionHandler
    fun alreadyOpen(e: AssessmentAlreadyOpenException) = problem(
        HttpStatus.CONFLICT, "ASSESSMENT_ALREADY_OPEN",
        "Já tem uma avaliação deste regulamento em curso. Continue essa avaliação.",
    ).apply { setProperty("assessmentId", e.existingId) }

    @ExceptionHandler
    fun notFound(e: AssessmentNotFoundException) =
        problem(HttpStatus.NOT_FOUND, "ASSESSMENT_NOT_FOUND", "Esta avaliação não existe.")

    @ExceptionHandler
    fun questionNotInAssessment(e: QuestionNotInAssessmentException) =
        problem(HttpStatus.NOT_FOUND, "QUESTION_NOT_IN_ASSESSMENT", "Esta pergunta não faz parte desta avaliação.")

    @ExceptionHandler
    fun questionNotAssigned(e: QuestionNotAssignedException) =
        problem(HttpStatus.NOT_FOUND, "QUESTION_NOT_ASSIGNED", "Esta pergunta não lhe foi atribuída.")

    @ExceptionHandler
    fun assigneeNotAnalyst(e: AssigneeNotAnalystException) =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, VALIDATION_FAILED, FIX_DATA).apply {
            setProperty("errors", listOf(error("assigneeId", "Escolha um analista da sua equipa.")))
        }

    @ExceptionHandler
    fun answerNotOffered(e: AnswerNotOfferedException) =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, VALIDATION_FAILED, FIX_DATA).apply {
            setProperty("errors", listOf(error("answer", "Esta resposta não é uma das opções desta pergunta.")))
        }

    /** The current answer goes in the body, so the client shows it without asking again. */
    @ExceptionHandler
    fun answerChanged(e: AnswerChangedException) = problem(
        HttpStatus.CONFLICT, "ANSWER_CHANGED",
        "Esta resposta foi alterada entretanto, noutro separador ou por outra pessoa.",
    ).apply {
        setProperty("questionId", e.questionId)
        setProperty("answer", e.answer.name.lowercase())
        setProperty("answeredAt", e.answeredAt.toString())
        setProperty("version", e.version)
    }

    @ExceptionHandler
    fun notEditable(e: AssessmentNotEditableException) = problem(
        HttpStatus.CONFLICT, "ASSESSMENT_NOT_EDITABLE",
        "Esta avaliação já foi entregue e as respostas já não podem ser alteradas.",
    )

    @ExceptionHandler
    fun incomplete(e: AssessmentIncompleteException) = problem(
        HttpStatus.UNPROCESSABLE_CONTENT, "ASSESSMENT_INCOMPLETE",
        "Ainda há perguntas por responder. Responda a todas antes de entregar a avaliação.",
    ).apply { setProperty("unanswered", e.unanswered) }

    @ExceptionHandler
    fun resultsNotAvailable(e: ResultsNotAvailableException) = problem(
        HttpStatus.CONFLICT, "RESULTS_NOT_AVAILABLE", "Esta avaliação ainda não tem resultados.",
    )

    @ExceptionHandler
    fun resultsUnderReview(e: ResultsUnderReviewException) = problem(
        HttpStatus.CONFLICT, "RESULTS_UNDER_REVIEW",
        "Os resultados estão em revisão e aparecem aqui depois de serem aprovados.",
    )

    @ExceptionHandler
    fun notValidatable(e: AssessmentNotValidatableException) = problem(
        HttpStatus.CONFLICT, "ASSESSMENT_NOT_VALIDATABLE",
        if (e.status == AssessmentStatus.VALIDATED) {
            "Esta avaliação já foi aprovada."
        } else {
            "Pode aprovar o plano de ação quando o cliente submeter a avaliação."
        },
    ).apply { setProperty("assessmentStatus", e.status.apiValue()) } // `status` is the Problem's HTTP status

    @ExceptionHandler
    fun roadmapNotPlanned(e: RoadmapNotPlannedException) = problem(
        HttpStatus.CONFLICT, "ROADMAP_NOT_PLANNED",
        "Esta avaliação foi feita antes de haver plano de ação e ainda não tem ações para aprovar.",
    )

    @ExceptionHandler
    fun aiSuggestionsClosed(e: AiSuggestionsClosedException) = problem(
        HttpStatus.CONFLICT, "AI_SUGGESTIONS_CLOSED",
        if (e.status == AssessmentStatus.VALIDATED) {
            "As sugestões da IA já não podem mudar: a avaliação já foi validada."
        } else {
            "As sugestões da IA só podem ser pedidas depois de os resultados estarem calculados."
        },
    )

    @ExceptionHandler
    fun aiSuggestionNotFound(e: AiSuggestionNotFoundException) = problem(
        HttpStatus.NOT_FOUND, "AI_SUGGESTION_NOT_FOUND", "Esta sugestão da IA não existe nesta avaliação.",
    )

    @ExceptionHandler
    fun aiSuggestionHasAcceptedItems(e: AiSuggestionHasAcceptedItemsException) = problem(
        HttpStatus.CONFLICT, "AI_SUGGESTION_HAS_ACCEPTED_ITEMS",
        "Já aceitou sugestões desta proposta. Para pedir outra, rejeite primeiro as que aceitou.",
    )

    @ExceptionHandler
    fun invalidSuggestionDecision(e: InvalidSuggestionDecisionException) =
        problem(HttpStatus.BAD_REQUEST, VALIDATION_FAILED, FIX_DATA)
            .apply { setProperty("errors", listOf(error("decision", INVALID_VALUE))) }

    /** `409`: the client's people read the roadmap only once the consultant validated it (RF22). */
    @ExceptionHandler
    fun roadmapUnderReview(e: RoadmapUnderReviewException) = problem(
        HttpStatus.CONFLICT, "ROADMAP_UNDER_REVIEW",
        "O roadmap está a ser revisto pela consultora. Aparece aqui depois de ser validado.",
    )

    /** `404` when reading; `409` when proposing an action, since the request itself is fine. */
    @ExceptionHandler
    fun noRoadmap(e: RoadmapNotFoundException) = problem(
        if (e.onWrite) HttpStatus.CONFLICT else HttpStatus.NOT_FOUND, "ROADMAP_NOT_FOUND",
        "Ainda não há roadmap: a avaliação tem de ser submetida primeiro.",
    )

    @ExceptionHandler
    fun invalidProposal(e: InvalidProposalException) =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, VALIDATION_FAILED, FIX_DATA)
            .apply { setProperty("errors", listOf(error("title", "Descreva a ação em poucas palavras."))) }

    @ExceptionHandler
    fun actionNotFound(e: RoadmapActionNotFoundException) =
        problem(HttpStatus.NOT_FOUND, "ROADMAP_ACTION_NOT_FOUND", "Esta ação não existe no plano.")

    @ExceptionHandler
    fun invalidProgress(e: InvalidActionProgressException) =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, VALIDATION_FAILED, FIX_DATA).apply {
            val message = if (e.field == "assigneeId") "Escolha uma pessoa da sua equipa." else INVALID_VALUE
            setProperty("errors", listOf(error(e.field, message)))
        }

    @ExceptionHandler
    fun notReturnable(e: AssessmentNotReturnableException) = problem(
        HttpStatus.CONFLICT, "ASSESSMENT_NOT_RETURNABLE",
        "Só pode devolver ao cliente uma avaliação submetida que ainda não foi aprovada.",
    ).apply { setProperty("assessmentStatus", e.status.apiValue()) }

    @ExceptionHandler
    fun commentTargetNotFound(e: CommentTargetNotFoundException) =
        problem(HttpStatus.NOT_FOUND, "COMMENT_TARGET_NOT_FOUND", "Esta medida ou pergunta não existe nesta avaliação.")

    @ExceptionHandler
    fun invalidComment(e: InvalidReviewCommentException) =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, VALIDATION_FAILED, FIX_DATA).apply {
            setProperty("errors", listOf(error(e.field, "Escreva um comentário com até 1000 caracteres.")))
        }

    @ExceptionHandler
    fun nobodyToRemind(e: NobodyToRemindException) =
        problem(HttpStatus.CONFLICT, "NOBODY_TO_REMIND", "Atribua primeiro a ação a uma pessoa.")

    @ExceptionHandler
    fun reminderTooSoon(e: ReminderTooSoonException) =
        problem(HttpStatus.CONFLICT, "REMINDER_TOO_SOON", "Esta pessoa já foi lembrada hoje.")
    @ExceptionHandler
    fun invalidValidationNote(e: InvalidValidationNoteException) =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, VALIDATION_FAILED, FIX_DATA)
            .apply { setProperty("errors", listOf(error("note", "A mensagem é demasiado longa."))) }

    private fun problem(status: HttpStatus, code: String, detail: String) =
        ProblemDetail.forStatusAndDetail(status, detail).apply { setProperty("code", code) }

    private fun error(field: String, message: String) = mapOf("field" to field, "message" to message)
}

/** The body's field Jackson failed on (`scope.gdpr`), or null if unknown. Same as the organization plugin's. */
private fun unreadableField(e: Throwable): String? =
    generateSequence(e) { it.cause }.take(MAX_CAUSE_DEPTH)
        .filterIsInstance<JacksonException>().firstOrNull()
        ?.path?.mapNotNull { it.propertyName }?.joinToString(".")?.ifEmpty { null }

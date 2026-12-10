package pt.alinha.assessment.internal

import org.springframework.stereotype.Component
import pt.alinha.assessment.AssessmentPlugin
import pt.alinha.core.aigateway.AssistantActionKind
import pt.alinha.core.aigateway.AssistantActionProvider
import pt.alinha.core.aigateway.AssistantActionSpec
import pt.alinha.core.aigateway.AssistantParamSpec
import pt.alinha.core.aigateway.AssistantParamType
import pt.alinha.core.aigateway.AssistantPermissionSpec
import pt.alinha.core.aigateway.AssistantRequestSpec

/**
 * The operations the assistant may PROPOSE on an assessment (ADR 0019). The model executes nothing: the person
 * confirms a card and the shell calls the endpoint with their own session, so `@RequiresPermission`, the tenant filter
 * and the audit of the endpoint apply as for a click on the page. These are the actions that need an id, which the
 * core's shared catalogue cannot carry: [AssessmentAssistantContext] gives the model the open assessment's id and the
 * next unanswered questions' ids to copy.
 *
 * Safety of the ids: the model may copy one wrongly or invent it. Nothing breaks: the endpoint filters by tenant, so
 * an unknown assessment is a 404 `ASSESSMENT_NOT_FOUND`, a question outside the assessment a 404
 * `QUESTION_NOT_IN_ASSESSMENT` (a malformed id a 400), and the card is only a proposal until the person confirms it.
 *
 * Deliberately not here (RNF12): validating results or the roadmap, which stay a consultant's own step; and a
 * navigation to one assessment's page, because the core's `navigate` actions take a closed list of pages, not ids.
 * The shared `open-page` already opens `assessment` and `assessment/results`.
 */
@Component
class AssessmentAssistantActions : AssistantActionProvider {
    override fun actions(): List<AssistantActionSpec> = listOf(answerQuestion(), submitAssessment())

    private fun answerQuestion() = AssistantActionSpec(
        id = ANSWER_QUESTION,
        kind = AssistantActionKind.WRITE,
        label = "Responder a uma pergunta da avaliação",
        description = "Saves the answer to ONE question of the organization's open assessment. Use it only when the " +
            "person has told you the answer. Copy assessmentId and questionId exactly from the facts of the " +
            "assessment section (open assessment and unanswered questions); never invent them. Always send version 0: " +
            "it only answers questions that have no answer yet, and the save is refused if someone answered meanwhile.",
        permission = permission(AssessmentPlugin.ANSWER),
        request = AssistantRequestSpec("PUT", "/assessment/assessments/{assessmentId}/answers/{questionId}"),
        params = listOf(
            AssistantParamSpec(
                name = "assessmentId", type = AssistantParamType.STRING, required = true, maxLength = UUID_LENGTH,
                label = "Avaliação (identificador)",
                description = "Id of the open assessment, copied exactly from the context facts",
            ),
            AssistantParamSpec(
                name = "questionId", type = AssistantParamType.STRING, required = true, maxLength = ID_LENGTH,
                label = "Pergunta (identificador)",
                description = "Id of an unanswered question, copied exactly from the context facts",
            ),
            AssistantParamSpec(
                name = "answer", type = AssistantParamType.ENUM, required = true,
                values = listOf("yes", "partial", "no", "unknown"),
                label = "Resposta",
                valueLabels = mapOf("yes" to "Sim", "partial" to "Parcialmente", "no" to "Não", "unknown" to "Não sei"),
                description = "The answer the person gave",
            ),
            // The endpoint's optimistic check (as#38): 0 means "I saw no answer". A save over an answer that exists
            // with a different value is then refused with 409 ANSWER_CHANGED instead of overwriting it silently.
            AssistantParamSpec(
                name = "version", type = AssistantParamType.INTEGER, required = true, minimum = 0, maximum = 0,
                label = "Versão da resposta (0: ainda sem resposta)",
                description = "Always 0: the question has no answer yet",
            ),
        ),
        summary = "Guardar a resposta à pergunta {questionId} da avaliação em curso. Confirme a resposta indicada abaixo.",
    )

    private fun submitAssessment() = AssistantActionSpec(
        id = SUBMIT_ASSESSMENT,
        kind = AssistantActionKind.WRITE,
        label = "Submeter a avaliação",
        description = "Submits the organization's open assessment for evaluation and the consultant's review. Propose " +
            "it only when the person asks to submit and every question is answered (see the progress fact). " +
            "Copy assessmentId exactly from the context facts.",
        permission = permission(AssessmentPlugin.SUBMIT),
        request = AssistantRequestSpec("POST", "/assessment/assessments/{assessmentId}/submit"),
        params = listOf(
            AssistantParamSpec(
                name = "assessmentId", type = AssistantParamType.STRING, required = true, maxLength = UUID_LENGTH,
                label = "Avaliação (identificador)",
                description = "Id of the open assessment, copied exactly from the context facts",
            ),
        ),
        summary = "Submeter a avaliação em curso para análise do consultor. Depois de submetida, já não pode alterar as respostas.",
    )

    private fun permission(permission: String): AssistantPermissionSpec {
        val (resource, action) = permission.split(':')
        return AssistantPermissionSpec(resource, action)
    }

    companion object {
        const val ANSWER_QUESTION = "answer-question"
        const val SUBMIT_ASSESSMENT = "submit-assessment"
        private const val UUID_LENGTH = 36
        private const val ID_LENGTH = 64
    }
}

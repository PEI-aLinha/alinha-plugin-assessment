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
 * The operation the assistant may PROPOSE on an assessment (ADR 0019): submitting it. The model executes nothing: the
 * person confirms a card and the shell calls the endpoint with their own session, so `@RequiresPermission`, the tenant
 * filter and the audit of the endpoint apply as for a click on the page. It needs an id, which the core's shared
 * catalogue cannot carry: [AssessmentAssistantContext] gives the model the open assessment's id to copy.
 *
 * Safety of the id: the model may copy it wrongly or invent it. Nothing breaks: the endpoint filters by tenant, so an
 * unknown assessment is a 404 `ASSESSMENT_NOT_FOUND` (a malformed id a 400).
 *
 * Deliberately not here: answering a question, because the answers are the Compliance Engine's input and the model must
 * not propose them (RNF05); validating results or the roadmap, which stay a consultant's own step (RNF12); and a
 * navigation to one assessment's page, because the core's `navigate` actions take a closed list of pages, not ids.
 * The shared `open-page` already opens `assessment` and `assessment/results`.
 */
@Component
class AssessmentAssistantActions : AssistantActionProvider {
    override fun actions(): List<AssistantActionSpec> = listOf(submitAssessment())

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
        const val SUBMIT_ASSESSMENT = "submit-assessment"
        private const val UUID_LENGTH = 36
    }
}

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
 * Answering questions, delegating and the roadmap are in [AssessmentChatActions]: the AI may propose an answer, and only
 * the person's confirmation on the card saves it (control status still comes only from the Compliance Engine, RNF05).
 * Deliberately not here: validating results or the roadmap (the AI only drafts a suggested order), which stay a
 * consultant's own step (RNF12); and a navigation to one assessment's page, because the core's `navigate` actions take a closed list of pages, not ids.
 * The shared `open-page` already opens `assessment` and `assessment/results`.
 */
@Component
class AssessmentAssistantActions : AssistantActionProvider {
    override fun actions(): List<AssistantActionSpec> = listOf(submitAssessment(), requestAiRoadmap())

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

    /**
     * Asks the AI for its suggested order of the roadmap («Pedir sugestões à IA», FR21/FR22): the same endpoint as the
     * button on «Revisão», so it asks once, stores a draft and the consultant still accepts or rejects each item. It
     * only proposes a draft: validating stays a click of the consultant's (RNF12). Only a consultant holds
     * `assessment:review`, so the assistant offers it to nobody else.
     */
    private fun requestAiRoadmap() = AssistantActionSpec(
        id = REQUEST_AI_ROADMAP,
        kind = AssistantActionKind.WRITE,
        label = "Pedir sugestões da IA para o plano",
        description = "Asks the AI for a suggested order of the open assessment's roadmap, as a draft the consultant " +
            "accepts or rejects item by item. It never validates anything. Propose it only when the consultant asks " +
            "for the AI's suggestions. Copy assessmentId exactly from the context facts.",
        permission = permission(AssessmentPlugin.REVIEW),
        request = AssistantRequestSpec("POST", "/assessment/assessments/{assessmentId}/ai-suggestions"),
        params = listOf(
            AssistantParamSpec(
                name = "assessmentId", type = AssistantParamType.STRING, required = true, maxLength = UUID_LENGTH,
                label = "Avaliação (identificador)",
                description = "Id of the assessment under review, copied exactly from the context facts",
            ),
        ),
        summary = "Pedir à IA uma ordem sugerida para o plano da avaliação. É só uma proposta: decide o consultor.",
    )

    private fun permission(permission: String): AssistantPermissionSpec {
        val (resource, action) = permission.split(':')
        return AssistantPermissionSpec(resource, action)
    }

    companion object {
        const val SUBMIT_ASSESSMENT = "submit-assessment"
        const val REQUEST_AI_ROADMAP = "request-ai-roadmap"
        private const val UUID_LENGTH = 36
    }
}

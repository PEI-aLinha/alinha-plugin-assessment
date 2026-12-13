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
 * What the assistant may PROPOSE while a person works through the questionnaire and the roadmap (ADR 0019, 0023): the
 * AI may propose an answer, and only the person's confirmation on the card saves it. The model executes nothing: the
 * shell calls the endpoint with the person's own session, so `@RequiresPermission`, the tenant filter and the audit of
 * the endpoint apply as for a click on the page. The control's status still comes only from the Compliance Engine
 * (RNF05), computed from the saved answers.
 *
 * Questions and analysts are named by entities that [ListQuestionnaireTool], [ListAssignedQuestionsTool] and
 * [ListAssignableAnalystsTool] return, so the model never decides which record. `version` is never sent: the save then
 * is not checked against changes made elsewhere, which is right for a person confirming a card.
 *
 * Roadmap follow-up (assign, state, reminder) is the person's own confirmed card, as is the questionnaire.
 * Deliberately not here: validating or returning results or the roadmap, and submitting (that one is in
 * [AssessmentAssistantActions]), which stay the consultant's and the Designated Officer's own step (RNF12).
 */
@Component
class AssessmentChatActions : AssistantActionProvider {
    override fun actions(): List<AssistantActionSpec> = listOf(
        saveAnswer(), saveAssignedAnswer(), delegateQuestion(), undelegateQuestion(), createRoadmapAction(),
        assignRoadmapAction(), updateRoadmapProgress(), remindRoadmapAction(),
    )

    private fun saveAnswer() = AssistantActionSpec(
        id = SAVE_ANSWER,
        kind = AssistantActionKind.WRITE,
        label = "Responder a uma pergunta",
        description = "Saves the answer to one question of the open assessment, which the AI only proposes and the person " +
            "confirms. Take assessmentId from the context facts or list_questionnaire, and questionId from " +
            "list_questionnaire. Propose it only when the person gave or agreed the answer.",
        permission = permission(AssessmentPlugin.ANSWER),
        request = AssistantRequestSpec("PUT", "/assessment/assessments/{assessmentId}/answers/{questionId}"),
        params = listOf(assessmentId(), questionId(QUESTION_ENTITY), answer()),
        summary = "Responder «{answer}» à pergunta «{questionId}». A resposta só é guardada depois de confirmar.",
    )

    private fun saveAssignedAnswer() = AssistantActionSpec(
        id = SAVE_ASSIGNED_ANSWER,
        kind = AssistantActionKind.WRITE,
        label = "Responder a uma pergunta atribuída",
        description = "Saves the analyst's answer to a question delegated to them, which the AI only proposes and the " +
            "person confirms. Take assessmentId and questionId from list_assigned_questions.",
        permission = permission(AssessmentPlugin.ANSWER_ASSIGNED),
        request = AssistantRequestSpec("PUT", "/assessment/assessments/{assessmentId}/assigned-questions/{questionId}/answer"),
        params = listOf(assessmentId(), questionId(ASSIGNED_QUESTION_ENTITY), answer()),
        summary = "Responder «{answer}» à pergunta atribuída «{questionId}». A resposta só é guardada depois de confirmar.",
    )

    private fun delegateQuestion() = AssistantActionSpec(
        id = DELEGATE_QUESTION,
        kind = AssistantActionKind.WRITE,
        label = "Delegar uma pergunta",
        description = "Gives one question of the open assessment to an analyst of the team, who is notified and answers " +
            "it instead. Take questionId from list_questionnaire and assigneeId from list_assignable_analysts.",
        permission = permission(AssessmentPlugin.DELEGATE),
        request = AssistantRequestSpec("PUT", "/assessment/assessments/{assessmentId}/delegations/{questionId}"),
        params = listOf(
            assessmentId(),
            questionId(QUESTION_ENTITY),
            AssistantParamSpec(
                name = "assigneeId", type = AssistantParamType.STRING, required = true, entity = ANALYST_ENTITY,
                label = "Analista", description = "The analyst, as list_assignable_analysts names them.",
            ),
            AssistantParamSpec(
                name = "dueDate", type = AssistantParamType.STRING, maxLength = DATE_LENGTH, label = "Prazo",
                description = "Optional due date as yyyy-MM-dd.",
            ),
        ),
        summary = "Delegar a pergunta «{questionId}» ao analista «{assigneeId}». Passa a ser ele a responder.",
    )

    private fun undelegateQuestion() = AssistantActionSpec(
        id = UNDELEGATE_QUESTION,
        kind = AssistantActionKind.WRITE,
        label = "Retirar a delegação de uma pergunta",
        description = "Destructive: takes a delegated question back from the analyst: its task is removed and the analyst can no " +
            "longer see or answer it. Take questionId from list_questionnaire. Propose it only when the person asks.",
        permission = permission(AssessmentPlugin.DELEGATE),
        request = AssistantRequestSpec("DELETE", "/assessment/assessments/{assessmentId}/delegations/{questionId}"),
        params = listOf(assessmentId(), questionId(QUESTION_ENTITY)),
        summary = "Retirar a pergunta «{questionId}» ao analista a quem foi delegada. O analista deixa de a ver e de lhe poder responder.",
    )

    private fun createRoadmapAction() = AssistantActionSpec(
        id = CREATE_ROADMAP_ACTION,
        kind = AssistantActionKind.WRITE,
        label = "Acrescentar uma ação ao roteiro",
        description = "Adds an action, by its title, at the end of the roadmap of a framework as a consultant's " +
            "proposal. It never validates the roadmap. Propose it only when the consultant asks for that action.",
        permission = permission(AssessmentPlugin.ROADMAP_EDIT),
        request = AssistantRequestSpec("POST", "/assessment/roadmap/actions"),
        params = listOf(
            AssistantParamSpec(
                name = "title", type = AssistantParamType.STRING, required = true, maxLength = TITLE_LENGTH, label = "Ação",
                description = "What to do, 5 to $TITLE_LENGTH characters, in European Portuguese.",
            ),
            AssistantParamSpec(
                name = "framework", type = AssistantParamType.STRING, maxLength = FRAMEWORK_LENGTH, label = "Referencial",
                description = "Catalogue id of the framework, e.g. nis2-qnrcs; the default roadmap when absent.",
            ),
        ),
        summary = "Acrescentar ao roteiro a ação «{title}».",
    )

    private fun roadmapActionId() = AssistantParamSpec(
        name = "actionId", type = AssistantParamType.STRING, required = true, entity = ROADMAP_ACTION_ENTITY, label = "Ação",
        description = "The roadmap action, as list_roadmap_actions names it.",
    )

    private fun assignRoadmapAction() = AssistantActionSpec(
        id = ASSIGN_ROADMAP_ACTION,
        kind = AssistantActionKind.WRITE,
        label = "Atribuir uma ação do roteiro",
        description = "Gives an action of the validated roadmap to a person of the client, who is notified, or changes " +
            "who has it. Take actionId from list_roadmap_actions and assigneeId from list_roadmap_assignees.",
        permission = permission(AssessmentPlugin.ROADMAP_ASSIGN),
        request = AssistantRequestSpec("PUT", "/assessment/roadmap/actions/{actionId}/assignment"),
        params = listOf(
            roadmapActionId(),
            AssistantParamSpec(
                name = "assigneeId", type = AssistantParamType.STRING, required = true, entity = ANALYST_ENTITY,
                label = "Pessoa", description = "The person, as list_roadmap_assignees names them.",
            ),
            AssistantParamSpec(
                name = "dueDate", type = AssistantParamType.STRING, maxLength = DATE_LENGTH, label = "Prazo",
                description = "Optional due date as yyyy-MM-dd; the date already chosen when absent.",
            ),
        ),
        summary = "Atribuir a ação «{actionId}» a «{assigneeId}». A pessoa é avisada.",
    )

    private fun updateRoadmapProgress() = AssistantActionSpec(
        id = UPDATE_ROADMAP_PROGRESS,
        kind = AssistantActionKind.WRITE,
        label = "Atualizar o estado de uma ação do roteiro",
        description = "Sets where an action of the validated roadmap is: to do, in progress or done. Who has it and the " +
            "date stay. Take actionId from list_roadmap_actions. Propose it only when the person says it.",
        permission = permission(AssessmentPlugin.ROADMAP_PROGRESS),
        request = AssistantRequestSpec("PUT", "/assessment/roadmap/actions/{actionId}/status"),
        params = listOf(
            roadmapActionId(),
            AssistantParamSpec(
                name = "status", type = AssistantParamType.ENUM, required = true, label = "Estado",
                description = "The new state of the action.",
                values = listOf("todo", "in-progress", "done"),
                valueLabels = mapOf("todo" to "Por fazer", "in-progress" to "Em curso", "done" to "Concluída"),
            ),
        ),
        summary = "Alterar o estado da ação «{actionId}». O novo estado está indicado abaixo.",
    )

    private fun remindRoadmapAction() = AssistantActionSpec(
        id = REMIND_ROADMAP_ACTION,
        kind = AssistantActionKind.WRITE,
        label = "Lembrar uma ação do roteiro",
        description = "Reminds the person who has an action of the validated roadmap, at most once a day. Take actionId " +
            "from list_roadmap_actions, only for an action that has someone.",
        permission = permission(AssessmentPlugin.ROADMAP_ASSIGN),
        request = AssistantRequestSpec("POST", "/assessment/roadmap/actions/{actionId}/remind"),
        params = listOf(roadmapActionId()),
        summary = "Lembrar a pessoa que tem a ação «{actionId}».",
    )

    private fun assessmentId() = AssistantParamSpec(
        name = "assessmentId", type = AssistantParamType.STRING, required = true, maxLength = UUID_LENGTH,
        label = "Avaliação (identificador)", description = "Id of the assessment, copied exactly from the tool facts.",
    )

    private fun questionId(entity: String) = AssistantParamSpec(
        name = "questionId", type = AssistantParamType.STRING, required = true, entity = entity, label = "Pergunta",
        description = "The question, as the tool that listed it names it.",
    )

    private fun answer() = AssistantParamSpec(
        name = "answer", type = AssistantParamType.ENUM, required = true, label = "Resposta",
        description = "The answer to propose, one the question offers.",
        values = listOf("yes", "partial", "no", "unknown"),
        valueLabels = mapOf("yes" to "Sim", "partial" to "Em parte", "no" to "Não", "unknown" to "Não sei"),
    )

    private fun permission(permission: String): AssistantPermissionSpec {
        val (resource, action) = permission.split(':')
        return AssistantPermissionSpec(resource, action)
    }

    companion object {
        const val SAVE_ANSWER = "save-answer"
        const val SAVE_ASSIGNED_ANSWER = "save-assigned-answer"
        const val DELEGATE_QUESTION = "delegate-question"
        const val UNDELEGATE_QUESTION = "undelegate-question"
        const val CREATE_ROADMAP_ACTION = "create-roadmap-action"
        const val ASSIGN_ROADMAP_ACTION = "assign-roadmap-action"
        const val UPDATE_ROADMAP_PROGRESS = "update-roadmap-progress"
        const val REMIND_ROADMAP_ACTION = "remind-roadmap-action"
        private const val UUID_LENGTH = 36
        private const val DATE_LENGTH = 10
        private const val TITLE_LENGTH = 200
        private const val FRAMEWORK_LENGTH = 100
    }
}

package pt.alinha.assessment.internal

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.persistence.AnswerRepository
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.AssistantEntity
import pt.alinha.core.aigateway.AssistantFact
import pt.alinha.core.aigateway.AssistantParamSpec
import pt.alinha.core.aigateway.AssistantParamType
import pt.alinha.core.aigateway.AssistantPermissionSpec
import pt.alinha.core.aigateway.AssistantTool
import pt.alinha.core.aigateway.AssistantToolResult
import pt.alinha.core.aigateway.AssistantToolSpec
import pt.alinha.core.compliance.Answer
import pt.alinha.core.compliance.Control
import pt.alinha.core.compliance.Question
import java.util.UUID

private const val MAX_QUESTIONS = 20
private const val QUESTION_ID_MAX = 100
private const val DOMAIN_MAX = 100
private val ANSWER_ASSIGNED = AssistantPermissionSpec("assessment", "answer-assigned")
private val STATES = listOf("answered", "unanswered")

private fun AssistantCaller.can(permission: AssistantPermissionSpec) = can(permission.resource, permission.action)

/** The entity type the assistant's `save-assigned-answer` names its question by. */
internal const val ASSIGNED_QUESTION_ENTITY = "assigned-question"
private const val ENTITY_LABEL_MAX = 80

/** What the person reads on a card for [text]: the question itself, short. */
internal fun shortLabel(text: String): String =
    text.trim().let { if (it.length <= ENTITY_LABEL_MAX) it else it.take(ENTITY_LABEL_MAX - 1).trimEnd() + "…" }

/** The answer as the person reads it (pt-PT). */
internal fun Answer.label(): String = when (this) {
    Answer.YES -> "Sim"
    Answer.PARTIAL -> "Em parte"
    Answer.NO -> "Não"
    Answer.UNKNOWN -> "Não sei"
}

/** A question delegated to the caller, with the control it belongs to and its current answer, if any. */
internal data class AssignedItem(val assessmentId: UUID, val control: Control, val question: Question, val answer: Answer?) {
    val answered: Boolean get() = answer != null
    val entity: AssistantEntity get() = AssistantEntity(ASSIGNED_QUESTION_ENTITY, question.id, shortLabel(question.text))

    /** The catalogue has no domains: the control id's part before the first hyphen (`GR.CO-1-S` -> `GR.CO`). */
    val domain: String get() = control.id.substringBefore('-')
}

/**
 * What the two assigned-question tools share (ADR 0023): the questions with an open task assigned to the caller, found
 * as [AssignedQuestionService] finds them for the endpoints, so an analyst sees exactly the questions they could open.
 * The repositories filter by the request's tenant. Nothing of the rest of the assessment is read: no results, no other
 * question and no other person's answer, only whether this question has one.
 */
@Component
internal class AssignedQuestionReader(
    private val assigned: AssignedQuestionService,
    private val assessments: AssessmentRepository,
    private val service: AssessmentService,
    private val answers: AnswerRepository,
) {
    @Transactional(readOnly = true)
    fun of(subject: String): List<AssignedItem> {
        val answered = HashMap<UUID, Map<String, Answer>>()
        return assigned.delegatedTo(subject).mapNotNull { (assessmentId, questionId) ->
            val assessment = assessments.findOneById(assessmentId) ?: return@mapNotNull null
            val questionnaire = service.questionnaire(assessment)
            val question = questionnaire.question(questionId) ?: return@mapNotNull null
            val control = questionnaire.controls.first { c -> c.questions.any { it.id == questionId } }
            val done = answered.getOrPut(assessmentId) { answers.findAllByAssessmentId(assessmentId).associate { it.questionId to it.value } }
            AssignedItem(assessmentId, control, question, done[questionId])
        }.sortedWith(compareBy({ it.control.id }, { it.question.id }))
    }
}

/**
 * The analyst's own delegated questions (ADR 0023), as `GET .../assigned-questions/{questionId}` lets them open each:
 * only those with an open task assigned to the caller's `sub` in this organization. Never another analyst's, the
 * Designated Officer's own, the assessment's progress or its results (`assessment:answer-assigned` gives none).
 */
@Component
internal class ListAssignedQuestionsTool(
    private val reader: AssessmentAssistantReader,
    private val assigned: AssignedQuestionReader,
) : AssistantTool {
    override val spec = AssistantToolSpec(
        name = "list_assigned_questions",
        label = "As minhas perguntas atribuídas",
        description = "Lists the questions of an assessment that the Designated Officer delegated to the signed-in " +
            "analyst: question id, assessmentId, control id and title, domain, whether it is already answered and its current answer. Only the " +
            "caller's own; never other people's questions, answers or any assessment result.",
        permission = ANSWER_ASSIGNED,
        params = listOf(
            AssistantParamSpec("status", AssistantParamType.ENUM, description = "Only questions in this state.", values = STATES),
            AssistantParamSpec(
                "domain", AssistantParamType.STRING, maxLength = DOMAIN_MAX,
                description = "Only questions whose control is in this domain (the control id before its first hyphen).",
            ),
            AssistantParamSpec(
                "limit", AssistantParamType.INTEGER, minimum = 1, maximum = MAX_QUESTIONS,
                description = "How many questions to return; $MAX_QUESTIONS when absent.",
            ),
        ),
    )

    @Transactional(readOnly = true)
    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.can(ANSWER_ASSIGNED) || !reader.isCurrentTenant(caller)) return null
        val subject = caller.subject ?: return null
        val status = args["status"] as String?
        val domain = args["domain"] as String?
        val found = assigned.of(subject).filter {
            (status == null || it.answered == (status == "answered")) && (domain == null || it.domain.equals(domain, ignoreCase = true))
        }
        if (found.isEmpty()) return null
        val items = found.take(args["limit"] as Int? ?: MAX_QUESTIONS).map {
            val state = if (it.answered) "já respondida" else "por responder"
            val current = it.answer?.let { answer -> "; resposta atual: ${answer.label()}" }.orEmpty()
            AssistantFact(
                it.question.id,
                "avaliação (assessmentId): ${it.assessmentId}; controlo ${it.control.id}: ${it.control.title}; " +
                    "domínio: ${it.domain}; $state$current",
            )
        }
        return AssistantToolResult(
            listOf(AssistantFact("Perguntas atribuídas", found.size.toString())) + items,
            found.take(args["limit"] as Int? ?: MAX_QUESTIONS).map { it.entity },
        )
    }
}

/**
 * Explains one of the caller's delegated questions (ADR 0023) from the immutable catalogue the assessment is pinned to:
 * what is asked, why it matters, an example, and what evidence its control normally needs. Plain catalogue text, as the
 * question page shows it. Nothing about the assessment's results or status, and nothing for a question that is not the
 * caller's: it is not found, as for the endpoint, so another analyst's question is not given away.
 */
@Component
internal class ExplainAssignedQuestionTool(
    private val reader: AssessmentAssistantReader,
    private val assigned: AssignedQuestionReader,
) : AssistantTool {
    override val spec = AssistantToolSpec(
        name = "explain_assigned_question",
        label = "Explicação de uma pergunta atribuída",
        description = "Explains one question delegated to the signed-in analyst: the question, why it matters, an " +
            "example and the evidence the control normally needs, from the catalogue. Take the question id from " +
            "list_assigned_questions. Never gives results or other people's answers.",
        permission = ANSWER_ASSIGNED,
        params = listOf(
            AssistantParamSpec(
                "questionId", AssistantParamType.STRING, required = true, maxLength = QUESTION_ID_MAX,
                description = "Id of an assigned question, as list_assigned_questions gives it.",
            ),
        ),
    )

    @Transactional(readOnly = true)
    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.can(ANSWER_ASSIGNED) || !reader.isCurrentTenant(caller)) return null
        val subject = caller.subject ?: return null
        val id = args["questionId"] as String
        val item = assigned.of(subject).firstOrNull { it.question.id == id } ?: return null
        val control = item.control
        return AssistantToolResult(
            listOfNotNull(
                AssistantFact("Pergunta", item.question.text),
                AssistantFact("Avaliação (assessmentId)", item.assessmentId.toString()),
                AssistantFact("Resposta atual", item.answer?.label() ?: "por responder"),
                AssistantFact("Porque importa", item.question.explanation),
                AssistantFact("Exemplo", item.question.example).takeIf { item.question.example.isNotBlank() },
                AssistantFact("Controlo", "${control.id}: ${control.title}"),
                AssistantFact("Tipo de controlo", if (control.technical) "técnico" else "organizacional"),
                AssistantFact("Evidência normalmente necessária", control.evidence.joinToString("; ")).takeIf { control.evidence.isNotEmpty() },
            ),
            listOf(item.entity),
        )
    }
}

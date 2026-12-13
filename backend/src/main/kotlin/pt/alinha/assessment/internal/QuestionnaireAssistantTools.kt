package pt.alinha.assessment.internal

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.domain.Questionnaire
import pt.alinha.assessment.internal.persistence.AnswerRepository
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.AssistantEntity
import pt.alinha.core.aigateway.AssistantFact
import pt.alinha.core.aigateway.AssistantParamSpec
import pt.alinha.core.aigateway.AssistantParamType
import pt.alinha.core.aigateway.AssistantPermissionSpec
import pt.alinha.core.aigateway.AssistantTool
import pt.alinha.core.aigateway.AssistantToolResult
import pt.alinha.core.aigateway.AssistantToolSpec
import pt.alinha.core.compliance.CatalogueRegistry
import pt.alinha.core.tenant.TenantMembership
import org.slf4j.LoggerFactory

/** The entity type `save-answer` and `delegate-question` name their question by. */
internal const val QUESTION_ENTITY = "question"

/** The entity type `delegate-question` names its analyst by. */
internal const val ANALYST_ENTITY = "analyst"

private const val PAGE_SIZE = 25
private const val MAX_OFFSET = 10_000
private const val SECTION_MAX = 100
private const val FRAMEWORK_MAX_LENGTH = 100
private const val ANALYST_ROLE = "analyst"
private val ANSWER = AssistantPermissionSpec("assessment", "answer")
private val DELEGATE = AssistantPermissionSpec("assessment", "delegate")

private fun AssistantCaller.may(permission: AssistantPermissionSpec) = can(permission.resource, permission.action)

/**
 * The open questionnaire, a page at a time (ADR 0023), for the Designated Officer who answers it (`assessment:answer`):
 * per question its id, text, current answer and section, so the assistant can walk through it and PROPOSE an answer
 * the person confirms on a card (`save-answer`). The answers listed are the person's own saved ones; the assistant's
 * proposals are never stored until confirmed, and no control status or result is given (RNF05). The questions are
 * named as `question` entities, which is what `save-answer` and `delegate-question` may refer to.
 */
@Component
internal class ListQuestionnaireTool(
    private val reader: AssessmentAssistantReader,
    private val answers: AnswerRepository,
    private val catalogues: CatalogueRegistry,
) : AssistantTool {
    override val spec = AssistantToolSpec(
        name = "list_questionnaire",
        label = "Questionário em curso",
        description = "Lists the questions of the organization's open (in progress) assessment, $PAGE_SIZE at a time: " +
            "assessmentId, then per question its id, text, section, control and current answer. Use the section " +
            "filter (the start of the control id, e.g. GV) and offset to walk through it. Use it before proposing an " +
            "answer or a delegation.",
        permission = ANSWER,
        params = listOf(
            AssistantParamSpec(
                "section", AssistantParamType.STRING, maxLength = SECTION_MAX,
                description = "Only questions whose control id starts with this (the section, e.g. GV).",
            ),
            AssistantParamSpec(
                "status", AssistantParamType.ENUM, values = listOf("answered", "unanswered"),
                description = "Only answered or unanswered questions.",
            ),
            AssistantParamSpec(
                "offset", AssistantParamType.INTEGER, minimum = 0, maximum = MAX_OFFSET,
                description = "How many matching questions to skip; 0 when absent.",
            ),
            AssistantParamSpec(
                "framework", AssistantParamType.STRING, maxLength = FRAMEWORK_MAX_LENGTH,
                description = "Catalogue id of the framework, e.g. nis2-qnrcs; the newest open assessment when absent.",
            ),
        ),
        progress = "A ver as perguntas do questionário…",
    )

    @Transactional(readOnly = true)
    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.may(ANSWER) || !reader.isCurrentTenant(caller)) return null
        val open = reader.latestPerFramework(args["framework"] as String?) { it == AssessmentStatus.DRAFT }.firstOrNull() ?: return null
        val catalogue = catalogues.get(open.framework, open.catalogueVersion) ?: return null
        val questionnaire = Questionnaire(catalogue, open.maxLevel)
        val saved = answers.findAllByAssessmentId(open.id).associate { it.questionId to it.value }
        val section = (args["section"] as String?)?.lowercase()
        val status = args["status"] as String?
        val matching = questionnaire.controls
            .filter { section == null || it.id.lowercase().startsWith(section) }
            .flatMap { control -> control.questions.map { control to it } }
            .filter { (_, question) -> status == null || (question.id in saved) == (status == "answered") }
        if (matching.isEmpty()) return null
        val offset = args["offset"] as Int? ?: 0
        val page = matching.drop(offset).take(PAGE_SIZE)
        val summary = AssistantFact(
            "Questionário — ${reader.titleOf(open)}",
            "assessmentId: ${open.id}; ${matching.size} perguntas encontradas; a mostrar ${page.size} a partir da posição $offset; " +
                "${saved.keys.count { questionnaire.question(it) != null }} de ${questionnaire.questionCount} respondidas",
        )
        val items = page.map { (control, question) ->
            val current = saved[question.id]?.label() ?: "por responder"
            AssistantFact(
                question.id,
                "${question.text} | secção: ${control.id.substringBefore('-')}; controlo ${control.id}: ${control.title}; " +
                    "opções: ${question.answers.joinToString("/") { it.name.lowercase() }}; resposta atual: $current",
            )
        }
        val more = (offset + page.size).takeIf { it < matching.size }
            ?.let { AssistantFact("Mais perguntas", "use offset=$it para ver as seguintes") }
        return AssistantToolResult(
            listOf(summary) + items + listOfNotNull(more),
            page.map { (_, question) -> AssistantEntity(QUESTION_ENTITY, question.id, shortLabel(question.text)) },
        )
    }
}

/**
 * The organization's analysts, as the people a question may be delegated to (`delegate-question`): who `PUT
 * .../delegations/{questionId}` accepts, taken from the core's [TenantMembership] as [DelegationService] does. They are
 * named only by first name and role, never by e-mail (RNF13); the account id is the entity's id, which the model never
 * sees as a fact.
 */
@Component
internal class ListAssignableAnalystsTool(
    private val reader: AssessmentAssistantReader,
    private val members: TenantMembership,
) : AssistantTool {
    private val log = LoggerFactory.getLogger(javaClass)

    override val spec = AssistantToolSpec(
        name = "list_assignable_analysts",
        label = "Analistas disponíveis",
        description = "Lists the organization's analysts a question can be delegated to (first name and role only). " +
            "Use it before proposing to delegate a question.",
        permission = DELEGATE,
        progress = "A ver os analistas da equipa…",
    )

    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.may(DELEGATE) || !reader.isCurrentTenant(caller)) return null
        val analysts = runCatching { members.members() }
            .onFailure { log.warn("Assignable analysts not listed: {}", it.javaClass.simpleName) }
            .getOrNull().orEmpty().filter { it.role == ANALYST_ROLE }
        if (analysts.isEmpty()) return null
        val seen = HashMap<String, Int>()
        val entities = analysts.map { member ->
            val base = firstName(member.name)
            val count = seen.merge(base, 1, Int::plus)!!
            AssistantEntity(ANALYST_ENTITY, member.subject, if (count == 1) base else "$base $count")
        }
        val facts = listOf(AssistantFact("Analistas", entities.size.toString())) +
            entities.map { AssistantFact(it.label, "analista; id=${it.id}") }
        return AssistantToolResult(facts, entities)
    }

    /** The first word of the name, or the role when the account has none: never the e-mail. */
    private fun firstName(name: String?): String =
        name?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() && '@' !in it }?.let { "$it (analista)" } ?: "Analista"
}

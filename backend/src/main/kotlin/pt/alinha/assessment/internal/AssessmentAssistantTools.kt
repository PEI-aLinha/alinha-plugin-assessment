package pt.alinha.assessment.internal

import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.domain.ActionPriority
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.domain.Questionnaire
import pt.alinha.assessment.internal.persistence.AnswerRepository
import pt.alinha.assessment.internal.persistence.AssessmentEntity
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.ResultRepository
import pt.alinha.assessment.internal.persistence.StoredControl
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.AssistantFact
import pt.alinha.core.aigateway.AssistantParamSpec
import pt.alinha.core.aigateway.AssistantParamType
import pt.alinha.core.aigateway.AssistantPermissionSpec
import pt.alinha.core.aigateway.AssistantTool
import pt.alinha.core.aigateway.AssistantToolResult
import pt.alinha.core.aigateway.AssistantToolSpec
import pt.alinha.core.compliance.CatalogueRegistry
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.tenant.TenantContext
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.time.ZoneId

/** Most items a list tool gives; with its summary facts, within the core's facts per result. */
private const val MAX_ITEMS = 20
private const val MAX_ASSESSMENTS = 50
private const val MAX_FRAMEWORKS = 4
private const val MAX_PENDING_CONTROLS = 8
private const val FRAMEWORK_MAX = 100
private const val PERCENT = 100
private val LISBON: ZoneId = ZoneId.of("Europe/Lisbon")
private val NEWEST_FIRST: Sort = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))

private val ASSESSMENT_READ = AssistantPermissionSpec("assessment", "read")
private val ROADMAP_READ = AssistantPermissionSpec("roadmap", "read")

private val STATUS_LABEL = mapOf(
    AssessmentStatus.DRAFT to "em curso",
    AssessmentStatus.SUBMITTED to "submetida",
    AssessmentStatus.EVALUATED to "avaliada, a aguardar validação",
    AssessmentStatus.VALIDATED to "validada",
)
internal val CONTROL_STATUS_LABEL = mapOf(
    ControlStatus.COMPLIANT to "conforme",
    ControlStatus.PARTIAL to "parcial",
    ControlStatus.GAP to "lacuna",
)
/** Gaps first, then partial controls, then the compliant ones; each in the catalogue's order (the sort is stable). */
private val SEVERITY = mapOf(ControlStatus.GAP to 0, ControlStatus.PARTIAL to 1, ControlStatus.COMPLIANT to 2)
private val PRIORITY_LABEL = mapOf(ActionPriority.HIGH to "alta", ActionPriority.MEDIUM to "média", ActionPriority.LOW to "baixa")

private fun AssistantCaller.can(permission: AssistantPermissionSpec) = can(permission.resource, permission.action)

private val FRAMEWORK_PARAM = AssistantParamSpec(
    "framework", AssistantParamType.STRING, maxLength = FRAMEWORK_MAX,
    description = "Only this framework's catalogue id, e.g. nis2-qnrcs; every framework when absent.",
)

private fun limitParam(what: String) = AssistantParamSpec(
    "limit", AssistantParamType.INTEGER, description = "How many $what to return; $MAX_ITEMS when absent.",
    minimum = 1, maximum = MAX_ITEMS,
)

private fun Map<String, Any?>.limit() = this["limit"] as Int? ?: MAX_ITEMS

private fun Instant.day() = atZone(LISBON).toLocalDate()

/** What the three tools share: the organization's assessments, read as its own endpoints read them. */
@Component
class AssessmentAssistantReader(
    private val assessments: AssessmentRepository,
    private val catalogues: CatalogueRegistry,
    private val tenants: TenantContext,
) {
    /**
     * The repositories filter by the request's tenant (TenantOwnedEntity), so a caller for another organization gets
     * nothing rather than this one's data.
     */
    fun isCurrentTenant(caller: AssistantCaller) = runCatching { tenants.current() }.getOrNull() == caller.tenant

    /** The newest assessment of each framework ([framework] only when given), newest framework first. */
    fun latestPerFramework(framework: String?, accepts: (AssessmentStatus) -> Boolean = { true }): List<AssessmentEntity> =
        assessments.findAllBy(PageRequest.of(0, MAX_ASSESSMENTS, NEWEST_FIRST)).content
            .filter { (framework == null || it.framework == framework) && accepts(it.status) }
            .distinctBy { it.framework }
            .take(MAX_FRAMEWORKS)

    fun titleOf(assessment: AssessmentEntity): String =
        catalogues.get(assessment.framework, assessment.catalogueVersion)?.title ?: assessment.framework
}

/**
 * The state of the organization's assessments (ADR 0023), as `GET /api/assessment/assessments` shows it to whoever reads
 * them (`assessment:read`): per framework the newest assessment, its state, progress, and which controls still have
 * questions to answer. The catalogue has no domains: its controls stand for them. No answers and no question ids: `list_questionnaire` gives those to who answers; the control status is only the engine's (RNF05).
 * The day it was submitted only for who may see the results (the consultant, or anyone once they are validated).
 */
@Component
class GetAssessmentStatusTool(
    private val reader: AssessmentAssistantReader,
    private val answers: AnswerRepository,
    private val results: ResultRepository,
    private val catalogues: CatalogueRegistry,
) : AssistantTool {
    override val spec = AssistantToolSpec(
        name = "get_assessment_status",
        label = "Estado da avaliação",
        description = "The state of the organization's assessments: for each framework its latest assessment's state " +
            "(in progress, evaluated awaiting validation, validated), how many questions are answered, how many " +
            "controls are complete, which controls still have questions to answer and when it was submitted.",
        permission = ASSESSMENT_READ,
        params = listOf(FRAMEWORK_PARAM),
    )

    @Transactional(readOnly = true)
    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.can(ASSESSMENT_READ) || !reader.isCurrentTenant(caller)) return null
        val latest = reader.latestPerFramework(args["framework"] as String?)
        if (latest.isEmpty()) return null
        return AssistantToolResult(latest.flatMap { facts(caller, it) })
    }

    private fun facts(caller: AssistantCaller, assessment: AssessmentEntity): List<AssistantFact> {
        val title = reader.titleOf(assessment)
        val catalogue = catalogues.get(assessment.framework, assessment.catalogueVersion)
        val questionnaire = catalogue?.let { Questionnaire(it, assessment.maxLevel) }
        val answered = answers.findAllByAssessmentId(assessment.id).map { it.questionId }.toSet()
        val parts = mutableListOf("estado: ${STATUS_LABEL.getValue(assessment.status)}")
        val pending = questionnaire?.controls.orEmpty().filter { control -> control.questions.any { it.id !in answered } }
        if (questionnaire != null) {
            val done = questionnaire.controls.size - pending.size
            parts += "perguntas respondidas: ${answered.count { questionnaire.question(it) != null }} de ${questionnaire.questionCount}"
            parts += "controlos completos: $done de ${questionnaire.controls.size}"
        }
        parts += "atualizada em: ${assessment.updatedAt.day()}"
        submittedOn(caller, assessment)?.let { parts += "submetida em: $it" }
        val summary = AssistantFact(title, parts.joinToString("; "))
        if (assessment.status != AssessmentStatus.DRAFT || pending.isEmpty()) return listOf(summary)
        val names = pending.take(MAX_PENDING_CONTROLS).joinToString("; ") { it.title }
        val more = if (pending.size > MAX_PENDING_CONTROLS) " (e mais ${pending.size - MAX_PENDING_CONTROLS})" else ""
        return listOf(summary, AssistantFact("Por responder — $title", names + more))
    }

    /** The results endpoint's rule: the reviewer reads them as soon as they exist, the client's people once validated. */
    private fun submittedOn(caller: AssistantCaller, assessment: AssessmentEntity) =
        if (assessment.status == AssessmentStatus.DRAFT) {
            null
        } else if (caller.can("assessment", "review") || assessment.status == AssessmentStatus.VALIDATED) {
            results.findOneByAssessmentId(assessment.id)?.evaluatedAt?.day()
        } else {
            null
        }
}

/**
 * The Compliance Engine's stored results (ADR 0023), as `GET /api/assessment/assessments/{id}/results` shows them: the
 * consultant (`assessment:review`) as soon as they exist, the client's people only once the assessment is validated, and
 * before that only that they are under review. Statuses and levels are the engine's, never an LLM's (RNF05).
 */
@Component
class ListAssessmentResultsTool(
    private val reader: AssessmentAssistantReader,
    private val results: ResultRepository,
    private val catalogues: CatalogueRegistry,
    private val json: JsonMapper,
) : AssistantTool {
    override val spec = AssistantToolSpec(
        name = "list_assessment_results",
        label = "Resultados da avaliação",
        description = "The Compliance Engine's results of the latest evaluated assessment of each framework: how many " +
            "controls are compliant, partial or a gap, the current and target level and coverage, and each control's " +
            "status. Filter by status or by control id prefix (controls are grouped by the start of their id).",
        permission = ASSESSMENT_READ,
        params = listOf(
            FRAMEWORK_PARAM,
            AssistantParamSpec(
                "status", AssistantParamType.ENUM, description = "Only controls with this status.",
                values = ControlStatus.entries.map { it.name.lowercase() },
            ),
            AssistantParamSpec(
                "domain", AssistantParamType.STRING, maxLength = FRAMEWORK_MAX,
                description = "Only controls whose id starts with this text (their domain, e.g. a prefix from an earlier answer).",
            ),
            limitParam("controls"),
        ),
    )

    @Transactional(readOnly = true)
    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.can(ASSESSMENT_READ) || !reader.isCurrentTenant(caller)) return null
        val framework = args["framework"] as String?
        val reviewer = caller.can("assessment", "review")
        val visible = reader.latestPerFramework(framework) { it == AssessmentStatus.VALIDATED || (reviewer && it == AssessmentStatus.EVALUATED) }
        if (visible.isEmpty()) {
            val awaiting = reader.latestPerFramework(framework) { it == AssessmentStatus.EVALUATED }
            return awaiting.takeIf { it.isNotEmpty() }
                ?.let { AssistantToolResult(listOf(AssistantFact("Resultados", "em validação pelo consultor"))) }
        }
        val status = (args["status"] as String?)?.let { ControlStatus.valueOf(it.uppercase()) }
        val prefix = (args["domain"] as String?)?.lowercase()
        val read = visible.mapNotNull { assessment -> results.findOneByAssessmentId(assessment.id)?.let { assessment to it } }
        if (read.isEmpty()) return null
        val summaries = read.map { (assessment, result) -> summary(assessment, result.controls, result.currentLevel, result.targetLevel, result.coverage) }
        val controls = read.flatMap { (assessment, result) ->
            val titles = catalogues.get(assessment.framework, assessment.catalogueVersion)?.controls?.associate { it.id to it.title }.orEmpty()
            json.readValue(result.controls, Array<StoredControl>::class.java)
                .map { ControlStatus.valueOf(it.status) to it.controlId }
                .filter { (s, id) -> (status == null || s == status) && (prefix == null || id.lowercase().startsWith(prefix)) }
                .map { (s, id) -> Triple(s, id, titles[id] ?: id) }
        }.sortedBy { (s, _, _) -> SEVERITY.getValue(s) }
        val items = controls.take(args.limit()).map { (s, id, title) -> AssistantFact(id, "$title: ${CONTROL_STATUS_LABEL.getValue(s)}") }
        return AssistantToolResult(summaries + AssistantFact("Controlos encontrados", controls.size.toString()) + items)
    }

    private fun summary(assessment: AssessmentEntity, controlsJson: String, current: String?, target: String, coverage: Double): AssistantFact {
        val counts = json.readValue(controlsJson, Array<StoredControl>::class.java).groupingBy { ControlStatus.valueOf(it.status) }.eachCount()
        val levels = catalogues.get(assessment.framework, assessment.catalogueVersion)?.levels.orEmpty().associate { it.id to it.label }
        val value = "${counts[ControlStatus.COMPLIANT] ?: 0} conformes, ${counts[ControlStatus.PARTIAL] ?: 0} parciais, " +
            "${counts[ControlStatus.GAP] ?: 0} lacunas; nível atual: ${current?.let { levels[it] ?: it } ?: "nenhum"} " +
            "(alvo: ${levels[target] ?: target}); cobertura: ${Math.round(coverage * PERCENT)}%"
        return AssistantFact("Resultado — ${reader.titleOf(assessment)}", value)
    }
}

/**
 * The remediation roadmap (ADR 0023), as `GET /api/assessment/roadmap` shows it (`roadmap:read`): the client's people only
 * once the consultant has validated it (before that only «em preparação», RF22, RNF12), whoever edits it (`roadmap:edit`)
 * also before. Titles, priority and due date only: never the AI's rationale, the owner or the linked risks.
 */
@Component
class GetRoadmapTool(
    private val reader: AssessmentAssistantReader,
    private val roadmaps: RoadmapReader,
    private val assessments: AssessmentRepository,
) : AssistantTool {
    override val spec = AssistantToolSpec(
        name = "get_roadmap",
        label = "Roteiro",
        description = "The remediation roadmap: whether the consultant has validated it, and its actions in order with " +
            "title, priority and due date. Without a framework, the default roadmap (NIS2/QNRCS when there is one).",
        permission = ROADMAP_READ,
        params = listOf(FRAMEWORK_PARAM, limitParam("actions")),
    )

    @Transactional(readOnly = true)
    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.can(ROADMAP_READ) || !reader.isCurrentTenant(caller)) return null
        val framework = args["framework"] as String?
        val validated = roadmaps.validated(framework) ?: return null
        val editor = caller.can("roadmap", "edit")
        if (!validated && !editor) return AssistantToolResult(listOf(AssistantFact("Roteiro", "em preparação")))
        val roadmap = roadmaps.visibleTo(reviewer = editor, framework = framework) ?: return null
        val title = assessments.findOneById(roadmap.assessmentId)?.let(reader::titleOf) ?: roadmap.framework
        val state = if (validated) "validado" else "por validar"
        val actions = roadmap.actions.sortedBy { it.rank }.take(args.limit()).mapIndexed { index, action ->
            val priority = ActionPriority.valueOf(action.priority.uppercase()).let(PRIORITY_LABEL::getValue)
            val parts = listOfNotNull(
                action.title,
                "prioridade: $priority",
                "prazo: ${action.dueOn ?: "sem prazo"}",
                "proposta pelo consultor".takeIf { action.proposed },
            )
            AssistantFact("Ação ${index + 1}", parts.joinToString("; "))
        }
        return AssistantToolResult(listOf(AssistantFact("Roteiro — $title", "$state; ${roadmap.actions.size} ações")) + actions)
    }
}

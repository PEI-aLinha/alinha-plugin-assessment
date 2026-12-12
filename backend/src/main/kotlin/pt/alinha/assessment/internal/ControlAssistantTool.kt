package pt.alinha.assessment.internal

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.persistence.AssessmentEntity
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
import pt.alinha.core.compliance.Catalogue
import pt.alinha.core.compliance.CatalogueRegistry
import pt.alinha.core.compliance.Control
import pt.alinha.core.compliance.ControlStatus
import tools.jackson.databind.json.JsonMapper

private const val MAX_REQUIREMENTS = 3
private const val MAX_REQUIREMENT_TEXT = 300
private const val MAX_GUIDANCE = 600
private const val CONTROL_ID_MAX = 100
private val ASSESSMENT_READ = AssistantPermissionSpec("assessment", "read")

private fun AssistantCaller.can(permission: AssistantPermissionSpec) = can(permission.resource, permission.action)

/**
 * Explains a control or a gap (ADR 0023) from the immutable catalogue of the framework: id, title, the legislation it
 * answers (the catalogue's own requirement reference and text), guidance and the evidence normally needed. The
 * control's status is added only when the caller may see the results, by the rule of `list_assessment_results`
 * (the consultant once evaluated, the client's people once validated), and then it is the Compliance Engine's stored
 * status, never the tool's own (RNF05). An analyst is not offered this tool (they lack `assessment:read`): they use
 * `explain_assigned_question` for their own questions.
 */
@Component
class GetControlTool(
    private val reader: AssessmentAssistantReader,
    private val catalogues: CatalogueRegistry,
    private val results: ResultRepository,
    private val json: JsonMapper,
) : AssistantTool {
    override val spec = AssistantToolSpec(
        name = "get_control",
        label = "Explicação de um controlo",
        description = "Explains one control from the framework's catalogue: title, the requirement of the law it " +
            "answers, guidance, and the evidence normally needed; and, only when the person may see the results, the " +
            "Compliance Engine's current status of that control. Use it when asked what a control or a gap means.",
        permission = ASSESSMENT_READ,
        params = listOf(
            AssistantParamSpec(
                "controlId", AssistantParamType.STRING, required = true, maxLength = CONTROL_ID_MAX,
                description = "Id of the control, e.g. from list_assessment_results.",
            ),
            AssistantParamSpec(
                "framework", AssistantParamType.STRING, maxLength = CONTROL_ID_MAX,
                description = "Only this framework's catalogue id, e.g. nis2-qnrcs.",
            ),
        ),
    )

    @Transactional(readOnly = true)
    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.can(ASSESSMENT_READ) || !reader.isCurrentTenant(caller)) return null
        val controlId = args["controlId"] as String
        val framework = args["framework"] as String?
        val (catalogue, control) = sources(framework).firstNotNullOfOrNull { catalogue ->
            catalogue.controls.firstOrNull { it.id.equals(controlId, ignoreCase = true) }?.let { catalogue to it }
        } ?: return null
        val status = status(caller, catalogue.framework, control.id)
        return AssistantToolResult(facts(catalogue, control, status))
    }

    /** The catalogue each framework's latest assessment is pinned to, then the newest offered one of the others. */
    private fun sources(framework: String?): List<Catalogue> {
        val pinned = reader.latestPerFramework(framework).mapNotNull { catalogues.get(it.framework, it.catalogueVersion) }
        val others = catalogues.all()
            .filter { (framework == null || it.framework == framework) && pinned.none { p -> p.framework == it.framework } }
            .groupBy { it.framework }.values.map { versions -> versions.maxBy { it.version } }
        return pinned + others
    }

    private fun status(caller: AssistantCaller, framework: String, controlId: String): ControlStatus? {
        val reviewer = caller.can("assessment", "review")
        val visible: AssessmentEntity = reader.latestPerFramework(framework) {
            it == AssessmentStatus.VALIDATED || (reviewer && it == AssessmentStatus.EVALUATED)
        }.firstOrNull() ?: return null
        val stored = results.findOneByAssessmentId(visible.id) ?: return null
        return json.readValue(stored.controls, Array<StoredControl>::class.java)
            .firstOrNull { it.controlId == controlId }?.status?.let(ControlStatus::valueOf)
    }

    private fun facts(catalogue: Catalogue, control: Control, status: ControlStatus?): List<AssistantFact> {
        val level = catalogue.levels.firstOrNull { it.id == control.level }?.label ?: control.level
        val requirements = catalogue.requirements.filter { control.id in it.controls }.take(MAX_REQUIREMENTS)
        val guidance = control.questions.joinToString(" ") { it.explanation }.take(MAX_GUIDANCE)
        return listOfNotNull(
            AssistantFact("Controlo", "${control.id}: ${control.title}"),
            AssistantFact("Catálogo", catalogue.title),
            AssistantFact("Nível mínimo que o exige", "$level; ${if (control.technical) "técnico" else "organizacional"}"),
        ) + requirements.map { AssistantFact("Requisito", "${it.reference}: ${it.text.take(MAX_REQUIREMENT_TEXT)}") } + listOfNotNull(
            AssistantFact("Evidência normalmente necessária", control.evidence.joinToString("; ")).takeIf { control.evidence.isNotEmpty() },
            AssistantFact("Orientação", guidance).takeIf { guidance.isNotBlank() },
            status?.let { AssistantFact("Estado atual (Compliance Engine)", CONTROL_STATUS_LABEL.getValue(it)) },
        )
    }
}

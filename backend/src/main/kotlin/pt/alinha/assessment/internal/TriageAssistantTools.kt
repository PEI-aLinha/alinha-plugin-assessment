package pt.alinha.assessment.internal

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.domain.Triage
import pt.alinha.assessment.internal.domain.TriageFinding
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.AssistantEntity
import pt.alinha.core.aigateway.AssistantFact
import pt.alinha.core.aigateway.AssistantParamSpec
import pt.alinha.core.aigateway.AssistantParamType
import pt.alinha.core.aigateway.AssistantPermissionSpec
import pt.alinha.core.aigateway.AssistantTool
import pt.alinha.core.aigateway.AssistantToolResult
import pt.alinha.core.aigateway.AssistantToolSpec

private const val FACTS_PER_LIST = 12
private const val TRIAGE_FRAMEWORK_MAX = 100
private val REVIEW = AssistantPermissionSpec("assessment", "review")
private val ROADMAP_EDIT_SPEC = AssistantPermissionSpec("roadmap", "edit")

private val QUESTION_REASON = mapOf(
    "unanswered" to "por responder",
    "conflict" to "respondida «Sim», mas um fornecedor indica o contrário",
    "unknown" to "respondida «Não sei»",
)
private val ACTION_REASON = mapOf(
    "overdue" to "prazo ultrapassado",
    "no-due-date" to "sem prazo",
    "ranked-low" to "prioridade alta atrás de ações menos urgentes",
    "already-compliant" to "o controlo já está conforme",
)

private fun AssistantCaller.may(permission: AssistantPermissionSpec) = can(permission.resource, permission.action)

private fun Triage.facts(subject: String, reasons: Map<String, String>): List<AssistantFact> {
    val counts = AssistantFact(
        "Triagem — $subject",
        "${this.counts.blocking} a resolver; ${this.counts.attention} a rever; ${this.counts.ok} sem observações. " +
            "Só assinala o que olhar: a decisão de validar ou devolver é do consultor.",
    )
    fun lines(title: String, findings: List<TriageFinding>) = findings.take(FACTS_PER_LIST).map {
        AssistantFact(title, "${it.subjectId}: ${it.title} (${reasons[it.code] ?: it.code})")
    }
    return listOf(counts) + lines("A resolver", blocking) + lines("A rever", attention)
}

private fun Triage.entities(type: String, label: (TriageFinding) -> String): List<AssistantEntity> =
    (blocking + attention).take(FACTS_PER_LIST * 2).distinctBy { it.subjectId }
        .map { AssistantEntity(type, it.subjectId, label(it)) }

/**
 * A deterministic first look at the assessment waiting for the consultant's review ([ReviewTriage]): the answers that are
 * missing, "não sei", or contradicted by a provider. Read-only support for the consultant's own decision: it never
 * proposes validating or returning (RNF12), and the facts are the platform's, never an AI verdict.
 */
@Component
internal class TriageAssessmentTool(
    private val reader: AssessmentAssistantReader,
    private val triage: ReviewTriageService,
) : AssistantTool {
    override val spec = AssistantToolSpec(
        name = "triage_assessment",
        label = "Triagem da avaliação",
        description = "A first look at the assessment waiting for the consultant's review: counts of questions to resolve, " +
            "to look at and without remarks, and the findings (unanswered, 'unknown', or answered yes but contradicted by " +
            "a provider). Only supports the consultant's decision; never say it is ready to validate.",
        permission = REVIEW,
        params = listOf(
            AssistantParamSpec(
                "framework", AssistantParamType.STRING, maxLength = TRIAGE_FRAMEWORK_MAX,
                description = "Catalogue id of the framework, e.g. nis2-qnrcs; the newest one under review when absent.",
            ),
        ),
        progress = "A fazer a triagem da avaliação…",
    )

    @Transactional(readOnly = true)
    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.may(REVIEW) || !reader.isCurrentTenant(caller)) return null
        val assessment = reader.latestPerFramework(args["framework"] as String?) { it == AssessmentStatus.EVALUATED }
            .firstOrNull() ?: return null
        val view = triage.assessment(assessment.id)
        return AssistantToolResult(
            view.triage.facts(reader.titleOf(assessment), QUESTION_REASON),
            view.triage.entities(QUESTION_ENTITY) { shortLabel(it.title) },
        )
    }
}

/**
 * The same first look at the roadmap the consultant validates (`roadmap:edit`): actions without a due date, overdue,
 * high priority but ranked behind less urgent ones, or for a control that is already compliant. No verdict (RNF12).
 */
@Component
internal class TriageRoadmapTool(
    private val reader: AssessmentAssistantReader,
    private val triage: ReviewTriageService,
) : AssistantTool {
    override val spec = AssistantToolSpec(
        name = "triage_roadmap",
        label = "Triagem do roteiro",
        description = "A first look at the roadmap the consultant validates: counts of actions to resolve, to look at and " +
            "without remarks, and the findings (overdue, no due date, high priority ranked low, control already " +
            "compliant). Only supports the consultant's decision; never say it is ready to validate.",
        permission = ROADMAP_EDIT_SPEC,
        params = listOf(
            AssistantParamSpec(
                "framework", AssistantParamType.STRING, maxLength = TRIAGE_FRAMEWORK_MAX,
                description = "Catalogue id of the framework, e.g. nis2-qnrcs; the default roadmap when absent.",
            ),
        ),
        progress = "A fazer a triagem do roteiro…",
    )

    @Transactional(readOnly = true)
    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.may(ROADMAP_EDIT_SPEC) || !reader.isCurrentTenant(caller)) return null
        val view = triage.roadmap(args["framework"] as String?) ?: return null
        val seen = HashMap<String, Int>()
        return AssistantToolResult(
            view.triage.facts(view.framework, ACTION_REASON),
            view.triage.entities(ROADMAP_ACTION_ENTITY) { finding ->
                val base = shortLabel(finding.title)
                val count = seen.merge(base, 1, Int::plus)!!
                if (count == 1) base else "$base $count"
            },
        )
    }
}

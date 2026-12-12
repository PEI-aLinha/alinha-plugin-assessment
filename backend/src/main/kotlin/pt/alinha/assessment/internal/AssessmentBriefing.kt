package pt.alinha.assessment.internal

import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.domain.Questionnaire
import pt.alinha.assessment.internal.persistence.AnswerRepository
import pt.alinha.assessment.internal.persistence.AssessmentEntity
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.ResultRepository
import pt.alinha.assessment.internal.persistence.StoredControl
import pt.alinha.core.aigateway.AssistantBriefingProvider
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.BriefingAction
import pt.alinha.core.aigateway.BriefingItem
import pt.alinha.core.aigateway.BriefingSection
import pt.alinha.core.aigateway.BriefingStatus
import pt.alinha.core.compliance.CatalogueRegistry
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.tenant.TenantContext
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import java.time.ZoneId

/**
 * The assessment's part of the consultant's briefing (ADR 0024): per framework the latest assessment's state and how many
 * questions are answered; for what the caller may read, the Compliance Engine's stored counts (gaps, partial controls,
 * compliant ones: RNF05, never an LLM); and the roadmap: validated or not, its actions by priority and how many are past
 * their due date. Visibility as the endpoints': results before validation need `assessment:review`, the roadmap before
 * validation `roadmap:edit` (RNF12). Counts only: never an answer, a note or a person.
 */
@Component
class AssessmentBriefing(
    private val assessments: AssessmentRepository,
    private val answers: AnswerRepository,
    private val results: ResultRepository,
    private val catalogues: CatalogueRegistry,
    private val roadmaps: RoadmapReader,
    private val tenants: TenantContext,
    private val json: JsonMapper,
) : AssistantBriefingProvider {
    override val id = "assessment"
    override val order = 20

    @Transactional(readOnly = true)
    override fun briefingFor(caller: AssistantCaller): BriefingSection? {
        if (!caller.has(READ)) return null
        // The repositories filter by the request's tenant; a caller for another organization gets nothing.
        if (runCatching { tenants.current() }.getOrNull() != caller.tenant) return null
        val reviewer = caller.has(REVIEW)
        val latest = assessments.findAllBy(PageRequest.of(0, MAX_ASSESSMENTS, NEWEST_FIRST)).content
            .distinctBy { it.framework }.take(MAX_FRAMEWORKS)
        if (latest.isEmpty()) {
            return BriefingSection(
                id, TITLE, BriefingStatus.NONE, listOf(BriefingItem("Avaliação", "ainda não foi iniciada", ROUTE)),
                listOf(BriefingAction("Pedir ao cliente que inicie a avaliação", "Ainda não há nenhuma avaliação.", ROUTE, PRIORITY_START)),
            )
        }
        val facts = latest.map { factsOf(it, reviewer, caller.has(ROADMAP_READ), caller.has(ROADMAP_EDIT)) }
        val items = facts.flatMap { it.items }
        val actions = facts.flatMap { it.actions }
        val attention = facts.any { it.attention }
        return BriefingSection(id, TITLE, if (attention) BriefingStatus.ATTENTION else BriefingStatus.OK, items, actions)
    }

    private data class Facts(val items: List<BriefingItem>, val actions: List<BriefingAction>, val attention: Boolean)

    private fun factsOf(assessment: AssessmentEntity, reviewer: Boolean, roadmapRead: Boolean, roadmapEdit: Boolean): Facts {
        val title = catalogues.get(assessment.framework, assessment.catalogueVersion)?.title ?: assessment.framework
        val items = mutableListOf(BriefingItem("$title: estado", STATUS_LABELS.getValue(assessment.status), ROUTE))
        val actions = mutableListOf<BriefingAction>()
        var attention = assessment.status != AssessmentStatus.VALIDATED
        progress(assessment)?.let { (answered, total) ->
            items += BriefingItem("$title: perguntas respondidas", "$answered de $total", ROUTE)
            if (assessment.status == AssessmentStatus.DRAFT && answered < total) {
                actions += BriefingAction(
                    "Acompanhar o preenchimento da avaliação", "$title: $answered de $total perguntas respondidas.", ROUTE, PRIORITY_FILL,
                )
            }
        }
        val visibleResults = assessment.status == AssessmentStatus.VALIDATED || (reviewer && assessment.status == AssessmentStatus.EVALUATED)
        if (visibleResults) {
            counts(assessment)?.let {
                items += BriefingItem("$title: resultado", "${it.gaps} lacunas, ${it.partial} parciais, ${it.compliant} conformes", RESULTS_ROUTE)
                if (it.gaps + it.partial > 0) attention = true
            }
        }
        if (assessment.status == AssessmentStatus.EVALUATED && reviewer) {
            actions += BriefingAction(
                "Validar a avaliação e o roteiro",
                "$title: os resultados estão avaliados e o roteiro ainda não foi validado.",
                REVIEW_ROUTE, PRIORITY_VALIDATE,
            )
        }
        if (roadmapRead && assessment.status in WITH_ROADMAP) {
            val roadmap = roadmapFacts(assessment.framework, title, roadmapEdit)
            roadmap.item?.let { items += it }
            if (roadmap.overdue > 0) {
                attention = true
                actions += BriefingAction(
                    "Rever as ações do roteiro com prazo ultrapassado", "$title: ${roadmap.overdue} ação(ões) passaram o prazo.",
                    ROADMAP_ROUTE, PRIORITY_OVERDUE,
                )
            }
        }
        return Facts(items, actions, attention)
    }

    /** Answered and total questions of the assessment's questionnaire; null when its catalogue is not loaded. */
    private fun progress(assessment: AssessmentEntity): Pair<Int, Int>? {
        val catalogue = catalogues.get(assessment.framework, assessment.catalogueVersion) ?: return null
        val questionnaire = Questionnaire(catalogue, assessment.maxLevel)
        val known = questionnaire.controls.flatMap { it.questions }.map { it.id }.toSet()
        val answered = answers.findAllByAssessmentId(assessment.id).count { it.questionId in known }
        return answered to questionnaire.questionCount
    }

    private data class Counts(val gaps: Int, val partial: Int, val compliant: Int)

    private fun counts(assessment: AssessmentEntity): Counts? {
        val result = results.findOneByAssessmentId(assessment.id) ?: return null
        val controls = json.readValue(result.controls, Array<StoredControl>::class.java)
        fun count(status: ControlStatus) = controls.count { it.status == status.name }
        return Counts(count(ControlStatus.GAP), count(ControlStatus.PARTIAL), count(ControlStatus.COMPLIANT))
    }

    private data class RoadmapFacts(val item: BriefingItem?, val overdue: Int)

    private fun roadmapFacts(framework: String, title: String, editor: Boolean): RoadmapFacts {
        val roadmap = roadmaps.visibleTo(reviewer = editor, framework = framework)
        if (roadmap == null) {
            val note = if (editor) null else BriefingItem("$title: roteiro", "em preparação", ROADMAP_ROUTE)
            return RoadmapFacts(note, 0)
        }
        val today = LocalDate.now(LISBON)
        val overdue = roadmap.actions.count { it.dueOn?.isBefore(today) == true }
        val byPriority = listOf("high" to "alta", "medium" to "média", "low" to "baixa")
            .map { (key, label) -> label to roadmap.actions.count { it.priority == key } }
            .filter { it.second > 0 }
            .joinToString(", ") { "${it.first} ${it.second}" }
        val state = if (roadmap.validated) "validado" else "por validar"
        val value = buildString {
            append("$state; ${roadmap.actions.size} ações")
            if (byPriority.isNotEmpty()) append(" (prioridade $byPriority)")
            append("; $overdue com prazo ultrapassado")
        }
        return RoadmapFacts(BriefingItem("$title: roteiro", value, ROADMAP_ROUTE), overdue)
    }

    private fun AssistantCaller.has(permission: String): Boolean {
        val (resource, action) = permission.split(':')
        return can(resource, action)
    }

    private companion object {
        const val READ = "assessment:read"
        const val REVIEW = "assessment:review"
        const val ROADMAP_READ = "roadmap:read"
        const val ROADMAP_EDIT = "roadmap:edit"
        const val TITLE = "Avaliação e roteiro"
        const val ROUTE = "assessment"
        const val RESULTS_ROUTE = "assessment/results"
        const val ROADMAP_ROUTE = "assessment/roadmap"
        const val REVIEW_ROUTE = "assessment/review"
        const val PRIORITY_VALIDATE = 10
        const val PRIORITY_OVERDUE = 25
        const val PRIORITY_FILL = 40
        const val PRIORITY_START = 50
        const val MAX_ASSESSMENTS = 50
        const val MAX_FRAMEWORKS = 4
        val LISBON: ZoneId = ZoneId.of("Europe/Lisbon")
        val NEWEST_FIRST: Sort = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))
        val WITH_ROADMAP = setOf(AssessmentStatus.SUBMITTED, AssessmentStatus.EVALUATED, AssessmentStatus.VALIDATED)
        val STATUS_LABELS = mapOf(
            AssessmentStatus.DRAFT to "em curso",
            AssessmentStatus.SUBMITTED to "submetida",
            AssessmentStatus.EVALUATED to "avaliada, a aguardar validação",
            AssessmentStatus.VALIDATED to "validada",
        )
    }
}

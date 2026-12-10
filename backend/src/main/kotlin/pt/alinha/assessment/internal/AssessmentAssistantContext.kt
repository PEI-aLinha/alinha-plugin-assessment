package pt.alinha.assessment.internal

import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import pt.alinha.assessment.AssessmentPlugin
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.persistence.AssessmentEntity
import pt.alinha.assessment.internal.domain.Questionnaire
import pt.alinha.assessment.internal.persistence.AnswerRepository
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.ResultRepository
import pt.alinha.assessment.internal.persistence.StoredControl
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.AssistantContextProvider
import pt.alinha.core.aigateway.AssistantContextSection
import pt.alinha.core.aigateway.AssistantFact
import pt.alinha.core.compliance.CatalogueRegistry
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.tenant.TenantContext
import tools.jackson.databind.json.JsonMapper

/**
 * What the assistant knows about the organization's assessments (ADR 0017): the latest assessment, the Compliance
 * Engine's stored results per framework (RNF05: counted here, never judged by an LLM), the top gaps and the default
 * roadmap, and, for who may answer or submit, the open assessment's id and the next unanswered questions' ids (the
 * assistant's actions need them, ADR 0019). Read-only, only [AssistantCaller.tenant]. The same visibility as the endpoints: results only once validated
 * unless the caller reviews them (`assessment:review`), and the roadmap only once validated unless the caller edits it
 * (`roadmap:edit`, RF22): the client gets «em preparação» and no actions. No AI rationale ever goes out (RNF12).
 */
@Component
class AssessmentAssistantContext(
    private val assessments: AssessmentRepository,
    private val answers: AnswerRepository,
    private val results: ResultRepository,
    private val catalogues: CatalogueRegistry,
    private val roadmaps: RoadmapReader,
    private val tenants: TenantContext,
    private val json: JsonMapper,
    transactions: PlatformTransactionManager,
) : AssistantContextProvider {
    override val id = "assessment"
    override val label = "Avaliação"

    private val reading = TransactionTemplate(transactions).apply { isReadOnly = true }

    override fun contextFor(caller: AssistantCaller): AssistantContextSection? {
        if (!caller.has(AssessmentPlugin.READ)) return null
        // The repositories filter by the request's tenant (TenantOwnedEntity); runAs is refused inside a request, so a
        // caller for another organization gets nothing rather than this one's data.
        if (tenants.current() != caller.tenant) return null
        val assessmentFacts = reading.execute { assessmentFacts(caller) }.orEmpty()
        if (assessmentFacts.isEmpty()) return null
        val facts = assessmentFacts + if (caller.has(AssessmentPlugin.ROADMAP_READ)) roadmapFacts(caller) else emptyList()
        return AssistantContextSection(facts.take(AssistantContextSection.MAX_FACTS))
    }

    /** Empty when the organization has no assessment. */
    private fun assessmentFacts(caller: AssistantCaller): List<AssistantFact> {
        val reviewer = caller.has(AssessmentPlugin.REVIEW)
        val all = assessments.findAllBy(PageRequest.of(0, MAX_ASSESSMENTS, NEWEST_FIRST)).content
        val latest = all.firstOrNull() ?: return emptyList()
        val evaluated = all
            .filter { it.status == AssessmentStatus.VALIDATED || (reviewer && it.status == AssessmentStatus.EVALUATED) }
            .distinctBy { it.framework }
        val summaries = evaluated.mapNotNull { summaryOf(it) }
        val gaps = summaries.flatMap { it.gaps }.take(MAX_GAPS)
            .map { (control, title) -> AssistantFact(control, title) }
        return listOf(
            AssistantFact("Avaliação mais recente", "${titleOf(latest)}: ${STATUS_LABELS.getValue(latest.status)}"),
            AssistantFact("Versão do catálogo", "${latest.framework} v${latest.catalogueVersion}"),
        ) + openAssessmentFacts(caller, all) + summaries.map { it.fact } + gaps
    }

    /**
     * The ids the assistant's actions need (`answer-question`, `submit-assessment`, ADR 0019), as short facts the model
     * copies exactly: the newest open (DRAFT) assessment's id with its progress, and the next few unanswered questions
     * as `id=<question id>; <text>`. Ids are the assessment's UUID and the catalogue's question ids, never personal data.
     * Only for a caller who may answer or submit (the endpoints' own permissions); a wrong id is a 404 at the endpoint.
     */
    private fun openAssessmentFacts(caller: AssistantCaller, all: List<AssessmentEntity>): List<AssistantFact> {
        val canAnswer = caller.has(AssessmentPlugin.ANSWER)
        if (!canAnswer && !caller.has(AssessmentPlugin.SUBMIT)) return emptyList()
        val open = all.firstOrNull { it.status == AssessmentStatus.DRAFT } ?: return emptyList()
        val catalogue = catalogues.get(open.framework, open.catalogueVersion) ?: return emptyList()
        val questionnaire = Questionnaire(catalogue, open.maxLevel)
        val answered = answers.findAllByAssessmentId(open.id).map { it.questionId }.toSet()
        val unanswered = questionnaire.controls.flatMap { it.questions }.filter { it.id !in answered }
        val facts = mutableListOf(
            AssistantFact("Avaliação em curso (id)", "id=${open.id}; ${titleOf(open)}"),
            AssistantFact(
                "Progresso da avaliação em curso",
                "${questionnaire.questionCount - unanswered.size} de ${questionnaire.questionCount} perguntas respondidas",
            ),
        )
        if (canAnswer) {
            unanswered.take(MAX_OPEN_QUESTIONS).forEachIndexed { index, question ->
                facts += AssistantFact("Pergunta por responder ${index + 1}", "id=${question.id}; ${question.text.take(MAX_QUESTION_TEXT)}")
            }
        }
        return facts
    }

    private data class FrameworkSummary(val fact: AssistantFact, val gaps: List<Pair<String, String>>)

    /** Counts of the stored result's control statuses, as the Compliance Engine computed them; null without a result. */
    private fun summaryOf(assessment: AssessmentEntity): FrameworkSummary? {
        val result = results.findOneByAssessmentId(assessment.id) ?: return null
        val controls = json.readValue(result.controls, Array<StoredControl>::class.java).toList()
        val counts = controls.groupingBy { ControlStatus.valueOf(it.status) }.eachCount()
        val titles = catalogues.get(assessment.framework, assessment.catalogueVersion)?.controls
            ?.associate { it.id to it.title }.orEmpty()
        val level = result.currentLevel ?: "nenhum"
        val value = "${counts[ControlStatus.COMPLIANT] ?: 0} conformes, ${counts[ControlStatus.PARTIAL] ?: 0} parciais, " +
            "${counts[ControlStatus.GAP] ?: 0} lacunas; nível atual: $level (alvo: ${result.targetLevel})"
        // Full gaps first, then partial ones, each in catalogue order.
        val gaps = controls.filter { it.status != ControlStatus.COMPLIANT.name }
            .sortedBy { it.status != ControlStatus.GAP.name }
            .map { it.controlId to (titles[it.controlId] ?: it.controlId) }
        return FrameworkSummary(AssistantFact("Resultado — ${titleOf(assessment)}", value), gaps)
    }

    private fun roadmapFacts(caller: AssistantCaller): List<AssistantFact> {
        val validated = roadmaps.validated() ?: return emptyList()
        val editor = caller.has(AssessmentPlugin.ROADMAP_EDIT)
        if (!validated && !editor) return listOf(AssistantFact("Roteiro", "em preparação"))
        val roadmap = roadmaps.visibleTo(reviewer = editor) ?: return emptyList()
        val state = if (validated) "validado" else "por validar"
        // Titles only: never the AI's rationale (RNF12).
        val actions = roadmap.actions.sortedBy { it.rank }.take(MAX_ACTIONS)
            .mapIndexed { index, action -> AssistantFact("Ação ${index + 1}", action.title) }
        return listOf(AssistantFact("Roteiro", "$state (${roadmap.actions.size} ações)")) + actions
    }

    private fun titleOf(assessment: AssessmentEntity): String =
        catalogues.get(assessment.framework, assessment.catalogueVersion)?.title ?: assessment.framework

    private fun AssistantCaller.has(permission: String): Boolean {
        val (resource, action) = permission.split(':')
        return can(resource, action)
    }

    companion object {
        private const val MAX_ASSESSMENTS = 50
        private const val MAX_GAPS = 8
        private const val MAX_ACTIONS = 5
        const val MAX_OPEN_QUESTIONS = 5
        const val MAX_QUESTION_TEXT = 120
        private val NEWEST_FIRST: Sort = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))
        private val STATUS_LABELS = mapOf(
            AssessmentStatus.DRAFT to "em curso",
            AssessmentStatus.SUBMITTED to "submetida",
            AssessmentStatus.EVALUATED to "avaliada, a aguardar validação",
            AssessmentStatus.VALIDATED to "validada",
        )
    }
}

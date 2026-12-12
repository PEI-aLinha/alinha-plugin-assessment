package pt.alinha.assessment.internal

import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import pt.alinha.assessment.events.ComplianceStateChanged
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.domain.Questionnaire
import pt.alinha.assessment.internal.persistence.AnswerRepository
import pt.alinha.assessment.internal.persistence.AssessmentEntity
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.ControlStateEntity
import pt.alinha.assessment.internal.persistence.ControlStateRepository
import pt.alinha.assessment.internal.persistence.ResultRepository
import pt.alinha.assessment.internal.persistence.StoredControl
import pt.alinha.assessment.internal.persistence.StoredEvidence
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.compliance.ComplianceEngine
import pt.alinha.core.compliance.ControlEvaluation
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.compliance.GapReason
import pt.alinha.core.tenant.CorrelationContext
import pt.alinha.core.tenant.TenantContext
import pt.alinha.core.tenant.TenantMembership
import pt.alinha.organization.api.TaskApi
import pt.alinha.organization.api.TaskAssignment
import pt.alinha.organization.api.TaskStatus
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The task to fix a control that evidence now fails; its reference is `<framework>/<controlId>`. */
internal const val FIX_TASK_TYPE = "assessment-control-fix"
private const val FIX_TASK_LABEL = "Corrigir medida de segurança"
private const val MAX_TASK_TITLE = 200
private const val RESPONSIBLE = "responsible"
private val EVALUATED_OR_VALIDATED = listOf(AssessmentStatus.EVALUATED, AssessmentStatus.VALIDATED)

/**
 * The live state: the Compliance Engine re-run, with today's evidence, over the latest validated assessment of each
 * framework (what the client sees) and over a newer one still under review (for the consultant). Deterministic, never
 * an LLM (RNF05); the stored results are never changed.
 *
 * It compares the evidence and the stored state, not events, so it can run any number of times and in any order. Only
 * a validated assessment publishes [ComplianceStateChanged] and creates tasks: nothing reaches the client before.
 */
@Service
class LiveStateService(
    private val assessments: AssessmentRepository,
    private val service: AssessmentService,
    private val answers: AnswerRepository,
    private val results: ResultRepository,
    private val states: ControlStateRepository,
    private val evidence: CurrentEvidence,
    private val engine: ComplianceEngine,
    private val tasks: TaskApi,
    private val members: TenantMembership,
    private val audit: AuditTrail,
    private val events: ApplicationEventPublisher,
    private val tenants: TenantContext,
    private val correlation: CorrelationContext,
    private val json: JsonMapper,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val tx = TransactionTemplate(transactionManager)

    /** Re-evaluates the current organization. Call it outside a transaction, as the tenant (`runAs`). */
    fun refresh() {
        val targets = tx.execute { targets() }.orEmpty()
        // Outside the transaction: the member list may ask the identity provider.
        val officer = if (targets.any { it.status == AssessmentStatus.VALIDATED }) officer() else null
        targets.forEach { target -> tx.executeWithoutResult { refresh(target.id, officer) } }
    }

    private fun targets(): List<AssessmentEntity> =
        assessments.findAllByStatusIn(EVALUATED_OR_VALIDATED).groupBy { it.framework }.values.flatMap { ofFramework ->
            val validated = ofFramework.filter { it.status == AssessmentStatus.VALIDATED }.maxByOrNull { it.createdAt }
            val underReview = ofFramework.filter { it.status == AssessmentStatus.EVALUATED }.maxByOrNull { it.createdAt }
            listOfNotNull(validated, underReview?.takeIf { validated == null || it.createdAt > validated.createdAt })
        }

    /** Who gets the fix tasks; null (no task yet, tried again next time) when there is nobody or nobody can say. */
    private fun officer(): String? = try {
        members.members().filter { it.role == RESPONSIBLE }.minOfOrNull { it.subject }
    } catch (e: RuntimeException) {
        log.warn("The members cannot be read: the fix tasks are created at the next evaluation", e)
        null
    }

    private fun refresh(id: UUID, officer: String?) {
        // The row lock orders this with the validation and with another evaluation of the same assessment.
        val assessment = assessments.findForUpdateById(id) ?: return
        val result = results.findOneByAssessmentId(id) ?: return
        val clientFacing = assessment.status == AssessmentStatus.VALIDATED
        val questionnaire = service.questionnaire(assessment)
        val current = evidence.of(questionnaire.controls.map { it.id })
        val rows = states.findAllByAssessmentId(id).associateBy { it.controlId }
        if (current.isEmpty() && rows.isEmpty()) {
            if (clientFacing) closeFixTasks(assessment.framework, emptySet(), emptySet(), evidence.passes())
            return
        }
        val passes = evidence.passes()
        val saved = answers.findAllByAssessmentId(id).associate { it.questionId to it.value }
        val evaluation = engine.evaluate(questionnaire.catalogue, result.targetLevel, saved, current.map { it.forEngine() })
        val storedStatus = json.readValue(result.controls, Array<StoredControl>::class.java)
            .associate { it.controlId to ControlStatus.valueOf(it.status) }

        val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val newlyFailing = mutableSetOf<String>()
        val recovered = mutableSetOf<String>()
        val withdrawn = mutableSetOf<String>()
        var written = false
        evaluation.controls.forEach { control ->
            val failing = control.reason == GapReason.EVIDENCE_FAILED
            val row = rows[control.controlId]
            var announced = row?.announced == true
            // A gap already on submit is not news, until it has been something else since.
            val wasGap = storedStatus[control.controlId] == ControlStatus.GAP && (row == null || row.status == ControlStatus.GAP)
            if (clientFacing && failing && !announced && !wasGap) {
                announced = true
                newlyFailing += control.controlId
            } else if (clientFacing && !failing && announced) {
                announced = false
                if (answeredByPass(row, passes)) recovered += control.controlId else withdrawn += control.controlId
            }
            var taskAssigned = announced && row?.taskAssigned == true
            if (clientFacing && announced && !taskAssigned && officer != null) {
                assignFix(assessment.framework, control, questionnaire, officer)
                taskAssigned = true
            }
            written = store(id, row, control, current, announced, taskAssigned, now) || written
        }
        if (clientFacing) {
            val failing = evaluation.controls.filter { it.reason == GapReason.EVIDENCE_FAILED }.map { it.controlId }.toSet()
            closeFixTasks(assessment.framework, failing, withdrawn, passes)
        }
        if (newlyFailing.isNotEmpty() || recovered.isNotEmpty()) {
            events.publishEvent(
                ComplianceStateChanged(
                    tenants.current(), correlation.current(), now, id, assessment.framework, newlyFailing, recovered,
                ),
            )
        }
        if (written) {
            // Ids and the framework only: the Designated Officer reads the history before validation (assessment#8).
            audit.record("assessment.live_state.updated", "assessment", id.toString(), mapOf("framework" to assessment.framework))
        }
    }

    /** True when something was written. */
    private fun store(
        assessmentId: UUID,
        row: ControlStateEntity?,
        control: ControlEvaluation,
        current: List<StoredEvidence>,
        announced: Boolean,
        taskAssigned: Boolean,
        now: Instant,
    ): Boolean {
        val providers = if (control.reason == GapReason.EVIDENCE_FAILED) current.failingProviders(control.controlId) else emptyList()
        val providersJson = json.writeValueAsString(providers)
        if (row == null) {
            states.save(
                ControlStateEntity(
                    UUID.randomUUID(), assessmentId, control.controlId, control.status, control.reason, providersJson,
                    announced, taskAssigned, now,
                ),
            )
            return true
        }
        // jsonb does not keep the text as written, so the lists are compared, not the strings.
        val stateChanged = row.status != control.status || row.reason != control.reason ||
            json.readValue(row.providers, Array<String>::class.java).toList() != providers
        if (!stateChanged && row.announced == announced && row.taskAssigned == taskAssigned) return false
        if (stateChanged) {
            row.status = control.status
            row.reason = control.reason
            row.providers = providersJson
            row.changedAt = now
        }
        row.announced = announced
        row.taskAssigned = taskAssigned
        return true
    }

    private fun assignFix(framework: String, control: ControlEvaluation, questionnaire: Questionnaire, officer: String) {
        val title = questionnaire.controls.firstOrNull { it.id == control.controlId }?.title ?: control.controlId
        tasks.assign(
            TaskAssignment(
                type = FIX_TASK_TYPE,
                typeLabel = FIX_TASK_LABEL,
                reference = "$framework/${control.controlId}",
                title = "Corrigir: $title".take(MAX_TASK_TITLE),
                assigneeId = officer,
                link = "assessment/results",
            ),
        )
    }

    /** Every provider that failed the control now passes it. Otherwise the failure was only withdrawn. */
    private fun answeredByPass(row: ControlStateEntity?, passes: Set<Pair<String, String>>): Boolean =
        row != null && json.readValue(row.providers, Array<String>::class.java).all { (row.controlId to it) in passes }

    /**
     * Closes the framework's open fix tasks of controls that evidence no longer fails, also from an older assessment.
     * Done only with a pass to show for it: when the evidence was [withdrawn], or there is none, the task is taken back.
     */
    private fun closeFixTasks(framework: String, failing: Set<String>, withdrawn: Set<String>, passes: Set<Pair<String, String>>) {
        val prefix = "$framework/"
        val passed = passes.map { it.first }.toSet() - withdrawn
        tasks.tasks(FIX_TASK_TYPE)
            .filter { it.status == TaskStatus.OPEN && it.reference.startsWith(prefix) }
            .forEach {
                val control = it.reference.removePrefix(prefix)
                when (control) {
                    in failing -> Unit
                    in passed -> tasks.complete(FIX_TASK_TYPE, it.reference)
                    else -> tasks.unassign(FIX_TASK_TYPE, it.reference)
                }
            }
    }
}

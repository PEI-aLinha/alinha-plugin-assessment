package pt.alinha.assessment.internal

import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.events.AssessmentSubmitted
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.tenant.TenantMembership
import pt.alinha.organization.api.TaskApi
import pt.alinha.organization.api.TaskAssignment
import pt.alinha.organization.api.TaskStatus
import pt.alinha.organization.api.TaskView
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private const val ENTITY_TYPE = "assessment"
private const val ANALYST = "analyst"
private const val TYPE_LABEL = "Pergunta da avaliação"
private const val MAX_TITLE = 200

/** A question the Designated Officer gave to an analyst (as#4): the organization plugin's task for it. */
data class QuestionDelegation(
    val questionId: String,
    /** The analyst's `sub`, named through `/api/users/names`. */
    val assigneeId: String,
    val dueDate: LocalDate?,
    /** `open` while the analyst works on it, `done` once they marked the task as done. */
    val status: String,
    val assignedAt: Instant,
    val completedAt: Instant?,
)

/**
 * The Designated Officer delegates questions of the assessment to the organization's analysts (assessment#4, FR08,
 * US14). A delegation is a task of the organization plugin (TaskApi) with the type and reference of [QuestionTask],
 * which [AssignedQuestionService] checks when the analyst reads or answers; it creates `TaskAssigned`, so the analyst
 * is notified. Each change is audited here as well, on the assessment, with the question and task ids only: who the
 * task went to is in the task's own entry (organization plugin), and an analyst's `sub` must not sit in `details`,
 * where the yearly pseudonymisation of the audit trail does not reach it (RNF15, ADR 0013).
 *
 * Delegating needs a draft, like answering: after submission nobody can answer any more. Taking a question back does
 * not, so the Designated Officer can always clear the analyst's list.
 */
@Service
class DelegationService(
    private val assessments: AssessmentService,
    private val assessmentRepository: AssessmentRepository,
    private val tasks: TaskApi,
    private val members: TenantMembership,
    private val audit: AuditTrail,
) {

    /** The assessment's delegated questions, open and done, in question id order. */
    @Transactional(readOnly = true)
    fun delegations(assessmentId: UUID): List<QuestionDelegation> {
        assessmentRepository.findOneById(assessmentId) ?: throw AssessmentNotFoundException()
        return questionTasks(assessmentId).map { (questionId, task) -> task.toDelegation(questionId) }
            .sortedBy { it.questionId }
    }

    /**
     * Gives [questionId] to the analyst [assigneeId] (a `sub`), replacing whoever had it; a task already done is
     * reopened. The same analyst and due date again change nothing and record nothing.
     *
     * @throws AssigneeNotAnalystException when [assigneeId] is not an analyst of the current organization (the
     *   Designated Officer included: they answer in the questionnaire itself).
     */
    @Transactional
    fun delegate(assessmentId: UUID, questionId: String, assigneeId: String, dueDate: LocalDate?): QuestionDelegation {
        // An unknown assessment (or another organization's) is 404 before anything reaches the identity provider.
        assessmentRepository.findOneById(assessmentId) ?: throw AssessmentNotFoundException()
        // Before the row lock: the member list may ask the identity provider.
        val analyst = members.members().any { it.subject == assigneeId && it.role == ANALYST }
        // The row lock orders this with answers and the submit, so a submitted assessment gets no new delegation.
        val assessment = assessmentRepository.findForUpdateById(assessmentId) ?: throw AssessmentNotFoundException()
        if (!assessment.status.acceptsAnswers) throw AssessmentNotEditableException(assessment.status)
        val questionnaire = assessments.questionnaire(assessment)
        questionnaire.question(questionId) ?: throw QuestionNotInAssessmentException(questionId)
        if (!analyst) throw AssigneeNotAnalystException()

        val reference = QuestionTask.reference(assessmentId, questionId)
        val before = tasks.tasks(QuestionTask.TYPE).firstOrNull { it.reference == reference }
        if (before != null && before.status == TaskStatus.OPEN && before.assigneeId == assigneeId &&
            before.dueDate == dueDate
        ) {
            return before.toDelegation(questionId)
        }
        val control = questionnaire.controls.first { control -> control.questions.any { it.id == questionId } }
        val task = tasks.assign(
            TaskAssignment(
                type = QuestionTask.TYPE,
                typeLabel = TYPE_LABEL,
                reference = reference,
                title = "Responder a uma pergunta sobre: ${control.title}".take(MAX_TITLE),
                assigneeId = assigneeId,
                dueDate = dueDate,
                link = "assessment/$assessmentId/questions/$questionId",
            ),
        )
        audit.record(
            "assessment.question.delegated", ENTITY_TYPE, assessmentId.toString(),
            mapOf("questionId" to questionId, "taskId" to task.id.toString()),
        )
        return task.toDelegation(questionId)
    }

    /** Takes [questionId] back: its task is removed, open or done. Nothing happens, and nothing is recorded, without one. */
    @Transactional
    fun undelegate(assessmentId: UUID, questionId: String) {
        assessmentRepository.findForUpdateById(assessmentId) ?: throw AssessmentNotFoundException()
        val reference = QuestionTask.reference(assessmentId, questionId)
        val before = tasks.tasks(QuestionTask.TYPE).firstOrNull { it.reference == reference } ?: return
        tasks.unassign(QuestionTask.TYPE, reference)
        audit.record(
            "assessment.question.undelegated", ENTITY_TYPE, assessmentId.toString(),
            mapOf("questionId" to questionId, "taskId" to before.id.toString()),
        )
    }

    /**
     * A submitted assessment takes no more answers, so an analyst's open question task could never be completed: it
     * is removed with the submit, in the same transaction, and audited as a take-back. A done task stays: it says who
     * answered.
     */
    @EventListener
    fun on(event: AssessmentSubmitted) {
        questionTasks(event.assessmentId).filter { (_, task) -> task.status == TaskStatus.OPEN }.forEach { (questionId, task) ->
            tasks.unassign(QuestionTask.TYPE, task.reference)
            audit.record(
                "assessment.question.undelegated", ENTITY_TYPE, event.assessmentId.toString(),
                mapOf("questionId" to questionId, "taskId" to task.id.toString()),
            )
        }
    }

    /** The question tasks of [assessmentId], keyed by question id. */
    private fun questionTasks(assessmentId: UUID): List<Pair<String, TaskView>> {
        val prefix = QuestionTask.reference(assessmentId, "")
        return tasks.tasks(QuestionTask.TYPE).filter { it.reference.startsWith(prefix) }
            .map { it.reference.removePrefix(prefix) to it }
    }

    private fun TaskView.toDelegation(questionId: String) = QuestionDelegation(
        questionId = questionId,
        assigneeId = assigneeId,
        dueDate = dueDate,
        status = status.name.lowercase(),
        assignedAt = assignedAt,
        completedAt = completedAt,
    )
}

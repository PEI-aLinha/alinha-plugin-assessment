package pt.alinha.assessment.internal

import jakarta.persistence.EntityManager
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import pt.alinha.assessment.events.AssessmentSubmitted
import pt.alinha.assessment.internal.domain.ActionStatus
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.RoadmapActionEntity
import pt.alinha.assessment.internal.persistence.RoadmapActionRepository
import pt.alinha.assessment.internal.persistence.RoadmapRepository
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.tenant.TenantMember
import pt.alinha.core.tenant.TenantMembership
import pt.alinha.organization.api.TaskApi
import pt.alinha.organization.api.TaskAssignment
import pt.alinha.organization.api.TaskReminder
import pt.alinha.organization.api.TaskStatus
import pt.alinha.organization.events.TaskCancelled
import pt.alinha.organization.events.TaskCompleted
import java.time.LocalDate
import java.util.UUID

/** The task of an action's assignee; its reference is the action id. */
internal const val ACTION_TASK_TYPE = "assessment-roadmap-action"
private const val ACTION_TASK_LABEL = "Ação do plano"
private const val MAX_ACTION_TASK_TITLE = 200
private val ASSIGNABLE_ROLES = setOf("responsible", "analyst")

/** One person an action can be given to: the token `sub` and the role in the organization. */
data class AssigneeView(val id: String, val role: String)

/** `RoadmapActionProgress` in the contract. It replaces the three: a null assignee or date clears it. */
data class ActionProgressRequest(val status: String? = null, val assigneeId: String? = null, val dueDate: LocalDate? = null)

/**
 * The organization follows up its validated plan: where each action is, who does it and until when. The assignee gets
 * the action as a task of the organization plugin (TaskApi), closed when the action is done. The task list can also
 * close or cancel it, which the events below write back, in the same transaction.
 */
@Service
class RoadmapProgressService(
    private val actions: RoadmapActionRepository,
    private val assessments: AssessmentRepository,
    private val roadmaps: RoadmapRepository,
    private val current: CurrentRoadmaps,
    private val reader: RoadmapReader,
    private val tasks: TaskApi,
    private val members: TenantMembership,
    private val audit: AuditTrail,
    private val entities: EntityManager,
    transactionManager: PlatformTransactionManager,
) {
    private val writing = TransactionTemplate(transactionManager)

    /**
     * Only actions of a current, validated plan: before that there is nothing the client was given to do. Returns the
     * action as `GET /roadmap` shows it.
     */
    fun update(actionId: UUID, request: ActionProgressRequest): RoadmapActionView {
        val status = ActionStatus.of(request.status) ?: throw InvalidActionProgressException("status")
        // Outside the transaction: the member list may ask the identity provider.
        val assignee = request.assigneeId?.let(::member)
        val framework = checkNotNull(writing.execute { write(actionId, status, assignee, request.dueDate) })
        return reader.current(framework).actions.first { it.id == actionId }
    }

    /**
     * Only the state changes (`roadmap:progress`): who has the action and the date chosen stay as they are, which
     * [update] would clear. What the chat's `update-roadmap-progress` card sends.
     */
    fun setStatus(actionId: UUID, status: String?): RoadmapActionView {
        val action = find(actionId) ?: throw RoadmapActionNotFoundException()
        return update(actionId, ActionProgressRequest(status, action.assigneeId, action.clientDueOn))
    }

    /** The people of the organization an action can be given to, for the consultant's choice. Names come from `/api/users/names`. */
    fun assignees(): List<AssigneeView> =
        members.members().filter { it.role in ASSIGNABLE_ROLES }.map { AssigneeView(it.subject, it.role) }

    /**
     * The consultant gives an action to a person of the client, or changes who has it (`roadmap:assign`): the same task
     * and audit as the client's own follow-up, with the state kept. [dueDate] null keeps the date already chosen.
     */
    fun assign(actionId: UUID, assigneeId: String?, dueDate: LocalDate?): RoadmapActionView {
        if (assigneeId.isNullOrBlank()) throw InvalidActionProgressException("assigneeId")
        val action = find(actionId) ?: throw RoadmapActionNotFoundException()
        return update(actionId, ActionProgressRequest(action.status.wire, assigneeId, dueDate ?: action.clientDueOn))
    }

    /**
     * Asks the action's assignee about it, at most once a day: the organization plugin publishes
     * `TaskReminderRequested`. Audited here with the action id only.
     */
    fun remind(actionId: UUID) {
        val outcome = checkNotNull(writing.execute { remindInTransaction(actionId) })
        when (outcome) {
            TaskReminder.SENT -> Unit
            TaskReminder.TOO_SOON -> throw ReminderTooSoonException()
            TaskReminder.NO_OPEN_TASK -> throw NobodyToRemindException()
        }
    }

    private fun remindInTransaction(actionId: UUID): TaskReminder {
        val action = find(actionId) ?: throw RoadmapActionNotFoundException()
        val plan = current.all().firstOrNull { of ->
            action.roadmapId == of.roadmap.id || (action.proposed && of.ofFramework.any { it.id == action.roadmapId })
        } ?: throw RoadmapActionNotFoundException()
        if (plan.assessment.status != AssessmentStatus.VALIDATED) throw RoadmapUnderReviewException()
        if (action.assigneeId == null) throw NobodyToRemindException()
        val outcome = tasks.remind(ACTION_TASK_TYPE, action.id.toString())
        if (outcome == TaskReminder.SENT) {
            audit.record("roadmap.action.reminded", "roadmap", plan.roadmap.id.toString(), mapOf("actionId" to action.id.toString()))
        }
        return outcome
    }

    private fun member(subject: String): TenantMember =
        members.members().firstOrNull { it.subject == subject && it.role in ASSIGNABLE_ROLES }
            ?: throw InvalidActionProgressException("assigneeId")

    /** Returns the framework of the action's plan. */
    private fun write(actionId: UUID, status: ActionStatus, assignee: TenantMember?, dueDate: LocalDate?): String {
        val action = find(actionId) ?: throw RoadmapActionNotFoundException()
        val plan = current.all().firstOrNull { of ->
            action.roadmapId == of.roadmap.id || (action.proposed && of.ofFramework.any { it.id == action.roadmapId })
        } ?: throw RoadmapActionNotFoundException()
        if (plan.assessment.status != AssessmentStatus.VALIDATED) throw RoadmapUnderReviewException()
        // Two changes of the same plan run one at a time; the action is read again under the lock.
        roadmaps.findForUpdateById(plan.roadmap.id)
        entities.refresh(action)

        // The planned date sent back is not a change of date.
        val chosen = dueDate.takeIf { it != action.dueOn }
        val changed = listOfNotNull(
            "status".takeIf { action.status != status },
            "assigneeId".takeIf { action.assigneeId != assignee?.subject },
            "dueDate".takeIf { action.clientDueOn != chosen },
        )
        if (changed.isEmpty()) return plan.framework
        action.status = status
        action.assigneeId = assignee?.subject
        action.clientDueOn = chosen
        // No assignee id in the details: it is a person's, and details are never pseudonymised (ADR 0013).
        audit.record(
            "roadmap.action.progress", "roadmap", plan.roadmap.id.toString(),
            mapOf("actionId" to action.id.toString(), "status" to status.wire, "fields" to changed),
        )
        syncTask(action, assignee)
        return plan.framework
    }

    private fun syncTask(action: RoadmapActionEntity, assignee: TenantMember?) {
        val reference = action.id.toString()
        when {
            action.status == ActionStatus.DONE -> tasks.complete(ACTION_TASK_TYPE, reference)
            assignee == null -> tasks.unassign(ACTION_TASK_TYPE, reference)
            else -> tasks.assign(
                TaskAssignment(
                    type = ACTION_TASK_TYPE,
                    typeLabel = ACTION_TASK_LABEL,
                    reference = reference,
                    title = action.title.take(MAX_ACTION_TASK_TITLE),
                    assigneeId = assignee.subject,
                    dueDate = action.clientDueOn ?: action.dueOn,
                    // Only the Designated Officer can open the plan page.
                    link = "assessment/roadmap".takeIf { assignee.role == "responsible" },
                ),
            )
        }
    }

    /** The assignee marked the task as done in the task list. */
    @Transactional
    @EventListener
    fun on(event: TaskCompleted) {
        val action = actionOfTask(event.type, event.reference) ?: return
        if (action.status == ActionStatus.DONE) return
        action.status = ActionStatus.DONE
        audit.record(
            "roadmap.action.progress", "roadmap", action.roadmapId.toString(),
            mapOf("actionId" to action.id.toString(), "status" to action.status.wire, "fields" to listOf("status")),
        )
    }

    /** The task was taken back: the action has nobody. */
    @Transactional
    @EventListener
    fun on(event: TaskCancelled) {
        takeAssigneeOff(actionOfTask(event.type, event.reference) ?: return)
    }

    private fun takeAssigneeOff(action: RoadmapActionEntity) {
        if (action.assigneeId == null) return
        action.assigneeId = null
        audit.record(
            "roadmap.action.progress", "roadmap", action.roadmapId.toString(),
            mapOf("actionId" to action.id.toString(), "status" to action.status.wire, "fields" to listOf("assigneeId")),
        )
    }

    private fun actionOfTask(type: String, reference: String): RoadmapActionEntity? {
        if (type != ACTION_TASK_TYPE) return null
        return runCatching { UUID.fromString(reference) }.getOrNull()?.let(::find)
    }

    /**
     * A new submission plans a new roadmap of its framework, and the planned actions of the earlier ones can no longer
     * be followed up: their open tasks are cancelled and their assignee taken off (audited), in the submit's
     * transaction. `TaskApi.unassign` publishes no [TaskCancelled], so it is done here. Proposed actions stay on the new roadmap, so their tasks stay; done tasks are history.
     */
    @EventListener
    fun on(event: AssessmentSubmitted) {
        val open = tasks.tasks(ACTION_TASK_TYPE).filter { it.status == TaskStatus.OPEN }
        if (open.isEmpty()) return
        val framework = assessments.findAllByIdIn(listOf(event.assessmentId)).single().framework
        val superseded = current.all().firstOrNull { it.framework == framework }
            ?.ofFramework?.filter { it.assessmentId != event.assessmentId }?.map { it.id }?.toSet().orEmpty()
        open.forEach { task ->
            val action = actionOfTask(task.type, task.reference)
            if (action == null || action.proposed || action.roadmapId !in superseded) return@forEach
            tasks.unassign(ACTION_TASK_TYPE, task.reference)
            takeAssigneeOff(action)
        }
    }

    private fun find(id: UUID): RoadmapActionEntity? = actions.findAllByIdIn(listOf(id)).firstOrNull()
}

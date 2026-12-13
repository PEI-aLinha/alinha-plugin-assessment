package pt.alinha.assessment.internal

import pt.alinha.core.tenant.TenantContext
import pt.alinha.organization.api.TaskApi
import pt.alinha.organization.api.TaskReminder
import pt.alinha.organization.api.TaskAssignment
import pt.alinha.organization.api.TaskStatus
import pt.alinha.organization.api.TaskView
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The organization plugin's TaskService.LINK: a path in the client area, no segment starting with a dot. Dots inside a
 * segment (catalogue ids such as `GR.CO-3-B-Q1`) since organization#74.
 */
private val LINK = Regex("^[A-Za-z0-9_-][A-Za-z0-9._-]*(/[A-Za-z0-9_-][A-Za-z0-9._-]*)*$")

/** Stands in for the organization plugin's tasks: one task per (tenant, type, reference), like the real one. */
class FakeTaskApi(private val tenants: TenantContext) : TaskApi {
    private val tasks = ConcurrentHashMap<Triple<TenantId, String, String>, TaskView>()

    /** Gives the work to [assigneeId] in [tenant], as the Designated Officer would through assessment#4. */
    fun delegate(
        tenant: UUID,
        type: String,
        reference: String,
        assigneeId: String,
        status: TaskStatus = TaskStatus.OPEN,
        dueDate: LocalDate? = null,
    ) {
        tasks[Triple(TenantId(tenant), type, reference)] = TaskView(
            id = UUID.randomUUID(), type = type, typeLabel = "Pergunta da avaliação", reference = reference,
            title = "Responder à pergunta", link = null, assigneeId = assigneeId, dueDate = dueDate, status = status,
            assignedAt = Instant.now(), completedAt = if (status == TaskStatus.DONE) Instant.now() else null,
        )
    }

    /** Keeps the whole assignment, reopened if it was done, and refuses a link the real one refuses. */
    override fun assign(assignment: TaskAssignment): TaskView {
        require(assignment.link == null || LINK.matches(assignment.link!!)) { "Task link not valid: ${assignment.link}" }
        val key = Triple(tenants.current(), assignment.type, assignment.reference)
        val task = TaskView(
            id = tasks[key]?.id ?: UUID.randomUUID(), type = assignment.type, typeLabel = assignment.typeLabel,
            reference = assignment.reference, title = assignment.title, link = assignment.link,
            assigneeId = assignment.assigneeId, dueDate = assignment.dueDate, status = TaskStatus.OPEN,
            assignedAt = Instant.now(), completedAt = null,
        )
        tasks[key] = task
        return task
    }

    override fun unassign(type: String, reference: String) {
        tasks.remove(Triple(tenants.current(), type, reference))
    }

    override fun complete(type: String, reference: String) {
        tasks.computeIfPresent(Triple(tenants.current(), type, reference)) { _, task ->
            task.copy(status = TaskStatus.DONE, completedAt = Instant.now())
        }
    }

    /** Reminders asked for, as (type, reference). */
    val reminders = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())

    override fun remind(type: String, reference: String): TaskReminder {
        val task = tasks[Triple(tenants.current(), type, reference)]
        if (task == null || task.status == TaskStatus.DONE) return TaskReminder.NO_OPEN_TASK
        if (reminders.contains(type to reference)) return TaskReminder.TOO_SOON
        reminders += type to reference
        return TaskReminder.SENT
    }

    override fun tasks(type: String): List<TaskView> =
        tasks.filterKeys { (tenant, taskType) -> tenant == tenants.current() && taskType == type }.values.toList()
}

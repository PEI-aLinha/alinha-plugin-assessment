package pt.alinha.assessment.internal

import pt.alinha.core.tenant.TenantContext
import pt.alinha.organization.api.TaskApi
import pt.alinha.organization.api.TaskAssignment
import pt.alinha.organization.api.TaskStatus
import pt.alinha.organization.api.TaskView
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Stands in for the organization plugin's tasks: one task per (tenant, type, reference), like the real one. */
class FakeTaskApi(private val tenants: TenantContext) : TaskApi {
    private val tasks = ConcurrentHashMap<Triple<TenantId, String, String>, TaskView>()

    /** Gives the work to [assigneeId] in [tenant], as the Designated Officer would through assessment#4. */
    fun delegate(tenant: UUID, type: String, reference: String, assigneeId: String, status: TaskStatus = TaskStatus.OPEN) {
        tasks[Triple(TenantId(tenant), type, reference)] = TaskView(
            id = UUID.randomUUID(), type = type, typeLabel = "Pergunta da avaliação", reference = reference,
            title = "Responder à pergunta", link = null, assigneeId = assigneeId, dueDate = null, status = status,
            assignedAt = Instant.now(), completedAt = if (status == TaskStatus.DONE) Instant.now() else null,
        )
    }

    override fun assign(assignment: TaskAssignment): TaskView {
        delegate(tenants.current().value, assignment.type, assignment.reference, assignment.assigneeId)
        return tasks.getValue(Triple(tenants.current(), assignment.type, assignment.reference))
    }

    override fun unassign(type: String, reference: String) {
        tasks.remove(Triple(tenants.current(), type, reference))
    }

    override fun complete(type: String, reference: String) {
        tasks.computeIfPresent(Triple(tenants.current(), type, reference)) { _, task ->
            task.copy(status = TaskStatus.DONE, completedAt = Instant.now())
        }
    }

    override fun tasks(type: String): List<TaskView> =
        tasks.filterKeys { (tenant, taskType) -> tenant == tenants.current() && taskType == type }.values.toList()
}

package pt.alinha.assessment.internal

import pt.alinha.core.aigateway.AiDraft
import pt.alinha.core.aigateway.AiDraftRequest
import pt.alinha.core.aigateway.AiDraftStatus
import pt.alinha.core.aigateway.AiDrafts
import pt.alinha.core.aigateway.AiGateway
import pt.alinha.core.aigateway.AiQuestionRequest
import pt.alinha.core.aigateway.AiRequest
import pt.alinha.core.aigateway.AiTask
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The core's AI Gateway and draft store without the AI Service: [requestDraft] records what was asked, [complete] gives
 * a request its draft as the retrier would, and [recordProvenance] records what was called (the real one audits it).
 */
class FakeAiGateway(private val tenants: TenantContext) : AiGateway, AiDrafts {
    data class Requested(val id: UUID, val tenant: TenantId, val request: AiRequest, val requestedBy: String, val entityType: String, val entityId: String)
    data class Provenance(val tenant: TenantId, val draft: AiDraft, val task: AiTask, val entityType: String, val entityId: String)

    val requested = CopyOnWriteArrayList<Requested>()
    val provenance = CopyOnWriteArrayList<Provenance>()
    private val drafts = ConcurrentHashMap<UUID, AiDraft>()

    fun requestFor(entityId: UUID): Requested = requested.single { it.entityId == entityId.toString() }

    fun complete(requestId: UUID, draft: AiDraft) { drafts[requestId] = draft }

    override fun requestDraft(request: AiRequest, requestedBy: String, entityType: String, entityId: String): UUID =
        UUID.randomUUID().also { requested += Requested(it, tenants.current(), request, requestedBy, entityType, entityId) }

    override fun find(requestId: UUID, requestedBy: String): AiDraftRequest? {
        val asked = requested.find { it.id == requestId && it.requestedBy == requestedBy && it.tenant == tenants.current() } ?: return null
        val draft = drafts[requestId] ?: return null
        return AiDraftRequest(requestId, asked.request.task, requestedBy, asked.entityType, asked.entityId, AiDraftStatus.COMPLETED, 0, draft, null, Instant.now())
    }

    override fun recordProvenance(draft: AiDraft, task: AiTask, entityType: String, entityId: String) {
        provenance += Provenance(tenants.current(), draft, task, entityType, entityId)
    }

    override fun draft(request: AiRequest): AiDraft = throw UnsupportedOperationException()
    override fun ask(request: AiQuestionRequest): AiDraft = throw UnsupportedOperationException()
}

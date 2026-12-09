package pt.alinha.assessment.internal

import pt.alinha.core.aigateway.AiDraft
import pt.alinha.core.aigateway.AiDraftItem
import pt.alinha.core.aigateway.AiDraftRequest
import pt.alinha.core.aigateway.AiDraftStatus
import pt.alinha.core.aigateway.AiDrafts
import pt.alinha.core.aigateway.AiGateway
import pt.alinha.core.aigateway.AiQuestionRequest
import pt.alinha.core.aigateway.AiRequest
import pt.alinha.core.aigateway.AiTask
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The core's AI Gateway and draft store without the AI Service.
 *
 * - Synchronous (the consultant's AI suggestions): [answer] builds the draft [draft] returns (or throws what the
 *   gateway would), and [requests] keeps what the plugin sent.
 * - Queued (the roadmap's AI order, RF22): [requestDraft] records what was asked in [requested], and [complete] gives
 *   a request its draft as the retrier would.
 *
 * [recordProvenance] accepts only a draft this fake handed out, as the real gateway does, keeps it in [provenance] and
 * audits it in the real Audit Trail. [reset] in `@BeforeEach`.
 */
class FakeAiGateway(private val audit: AuditTrail, private val tenants: TenantContext) : AiGateway, AiDrafts {
    data class Requested(val id: UUID, val tenant: TenantId, val request: AiRequest, val requestedBy: String, val entityType: String, val entityId: String)
    data class Provenance(val tenant: TenantId, val draft: AiDraft, val task: AiTask, val entityType: String, val entityId: String)

    val requests: MutableList<AiRequest> = CopyOnWriteArrayList()
    val requested = CopyOnWriteArrayList<Requested>()
    val provenance = CopyOnWriteArrayList<Provenance>()
    private val drafts = ConcurrentHashMap<UUID, AiDraft>()

    @Volatile var answer: (AiRequest) -> AiDraft = ::defaultDraft

    @Volatile var failProvenance = false

    /** The drafts handed out, by identity: like the real gateway, [recordProvenance] refuses a copy. */
    private val issued: MutableSet<AiDraft> = Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))

    fun reset() {
        issued.clear()
        requests.clear()
        requested.clear()
        provenance.clear()
        drafts.clear()
        answer = ::defaultDraft
        failProvenance = false
    }

    fun requestFor(entityId: UUID): Requested = requested.single { it.entityId == entityId.toString() }

    fun complete(requestId: UUID, draft: AiDraft) {
        issued += draft
        drafts[requestId] = draft
    }

    override fun draft(request: AiRequest): AiDraft {
        requests += request
        return answer(request).also { issued += it }
    }

    override fun requestDraft(request: AiRequest, requestedBy: String, entityType: String, entityId: String): UUID =
        UUID.randomUUID().also { requested += Requested(it, tenants.current(), request, requestedBy, entityType, entityId) }

    override fun find(requestId: UUID, requestedBy: String): AiDraftRequest? {
        val asked = requested.find { it.id == requestId && it.requestedBy == requestedBy && it.tenant == tenants.current() } ?: return null
        val draft = drafts[requestId] ?: return null
        return AiDraftRequest(requestId, asked.request.task, requestedBy, asked.entityType, asked.entityId, AiDraftStatus.COMPLETED, 0, draft, null, Instant.now())
    }

    override fun recordProvenance(draft: AiDraft, task: AiTask, entityType: String, entityId: String) {
        require(issued.any { it === draft }) { "provenance is recorded only for a draft the gateway handed out" }
        check(!failProvenance) { "provenance cannot be recorded" }
        provenance += Provenance(tenants.current(), draft, task, entityType, entityId)
        audit.record("ai.draft", entityType, entityId, mapOf("task" to task.wireName), draft.provenance())
    }

    override fun ask(request: AiQuestionRequest): AiDraft =
        throw UnsupportedOperationException("the assessment plugin does not ask questions")
}

/** One item per gap of the evaluation, ranked in reverse catalogue order: the opposite of the deterministic order. */
fun defaultDraft(request: AiRequest): AiDraft {
    val gaps = request.evaluation.gaps
    return AiDraft(
        text = "Ordem sugerida",
        model = "fake/eu-model-1",
        promptVersion = "roadmap.v3",
        sources = listOf("Ref 1"),
        generatedAt = Instant.parse("2026-12-05T10:00:00Z"),
        items = gaps.mapIndexed { index, gap ->
            AiDraftItem(gap.controlId, gaps.size - index, "Porque sim [Ref 1]", listOf("Ref 1"))
        },
    )
}

fun AiDraft.withRationale(rationale: String): AiDraft =
    copy(items = items.map { it.copy(rationale = rationale) })

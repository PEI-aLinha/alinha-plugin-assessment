package pt.alinha.assessment.internal

import pt.alinha.core.aigateway.AiDraft
import pt.alinha.core.aigateway.AiDraftItem
import pt.alinha.core.aigateway.AiGateway
import pt.alinha.core.aigateway.AiQuestionRequest
import pt.alinha.core.aigateway.AiRequest
import pt.alinha.core.aigateway.AiTask
import pt.alinha.core.audit.AuditTrail
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The AI Gateway without the AI Service: [answer] builds the draft (or throws what the gateway would), [requests] keeps
 * what the plugin sent, and the provenance goes to the real Audit Trail as the core's gateway does. [reset] in
 * `@BeforeEach`.
 */
class FakeAiGateway(private val audit: AuditTrail) : AiGateway {
    val requests: MutableList<AiRequest> = CopyOnWriteArrayList()

    @Volatile var answer: (AiRequest) -> AiDraft = ::defaultDraft

    @Volatile var failProvenance = false

    /** The drafts [draft] returned, by identity: like the real gateway, [recordProvenance] refuses a copy. */
    private val issued: MutableSet<AiDraft> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())

    fun reset() {
        issued.clear()
        requests.clear()
        answer = ::defaultDraft
        failProvenance = false
    }

    override fun draft(request: AiRequest): AiDraft {
        requests += request
        return answer(request).also { issued += it }
    }

    override fun recordProvenance(draft: AiDraft, task: AiTask, entityType: String, entityId: String) {
        require(issued.any { it === draft }) { "provenance is recorded only for a draft draft() returned" }
        check(!failProvenance) { "provenance cannot be recorded" }
        audit.record("ai.draft", entityType, entityId, mapOf("task" to task.wireName), draft.provenance())
    }

    override fun requestDraft(request: AiRequest, requestedBy: String, entityType: String, entityId: String): UUID =
        throw UnsupportedOperationException("the assessment plugin does not queue drafts")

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

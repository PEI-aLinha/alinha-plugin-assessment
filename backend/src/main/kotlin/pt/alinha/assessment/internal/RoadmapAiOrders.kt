package pt.alinha.assessment.internal

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionalEventListener
import pt.alinha.assessment.internal.domain.AiOrderStatus
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.RoadmapActionRepository
import pt.alinha.assessment.internal.persistence.RoadmapEntity
import pt.alinha.assessment.internal.persistence.RoadmapRepository
import pt.alinha.core.aigateway.AiDraftFailed
import pt.alinha.core.aigateway.AiDraftReady
import pt.alinha.core.aigateway.AiDrafts
import pt.alinha.core.aigateway.AiGateway
import pt.alinha.core.aigateway.AiTask
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.tenant.TenantContext
import java.util.UUID

/** `requestedBy` of this plugin's AI requests: the plugin id, never taken from a request. */
const val AI_REQUESTED_BY = "assessment"

/** `entityType` of the roadmap's AI order requests; the entity id is the roadmap id. */
const val AI_ENTITY_TYPE = "roadmap"

/** Longest rationale stored (the column's limit); a longer one is cut, never dropped. */
private const val RATIONALE_MAX = 4000

/** `aiFailure` of a draft whose ranks are not a permutation of 1..n over the roadmap's planned actions. */
const val AI_INVALID_DRAFT = "INVALID_DRAFT"

/**
 * Stores the outcome of a roadmap's AI order request (RF22). The tenant is the event's ([RoadmapAiOrderListener] runs
 * this inside `runAs(event)`), and the entities filter by it.
 *
 * A draft is applied only to the roadmap it was asked for, while that roadmap is still its framework's current one and
 * not validated: a newer submit replaced it, or the consultant already validated (froze) the order the client sees.
 *
 * Locking: [open] takes the assessment row lock (`AssessmentRepository.findForUpdateById`) before the roadmap's, the
 * same lock and the same order as `AssessmentService.validate`. A draft and a validation therefore serialize: either
 * the draft is applied first and the consultant validates it, or the validation commits first and the draft sees the
 * VALIDATED status and is ignored. A draft can never change the order after the consultant approved it.
 */
@Service
class RoadmapAiOrders(
    private val roadmaps: RoadmapRepository,
    private val assessments: AssessmentRepository,
    private val actions: RoadmapActionRepository,
    private val current: CurrentRoadmaps,
    private val drafts: AiDrafts,
    private val ai: AiGateway,
    private val audit: AuditTrail,
) {
    /** Stores each planned action's AI rank and rationale, the provenance (RNF14) and the audit entry, together. */
    @Transactional
    fun ready(requestId: UUID, roadmapId: UUID) {
        val roadmap = open(requestId, roadmapId) ?: return
        val draft = drafts.find(requestId, AI_REQUESTED_BY)?.draft
        if (draft == null) {
            log.warn("AI order {} of roadmap {} announced ready but not found", requestId, roadmapId)
            return
        }
        val byControl = actions.findAllByRoadmapIdAndProposedFalseOrderByPosition(roadmapId).associateBy { it.controlId }
        if (!isPermutation(draft.items.map { it.actionId to it.rank }, byControl.keys)) {
            log.warn("AI order {} of roadmap {} rejected: its ranks are not a permutation of the actions", requestId, roadmapId)
            markFailed(roadmap, requestId, AI_INVALID_DRAFT)
            return
        }
        draft.items.forEach { item ->
            val action = byControl.getValue(item.actionId)
            action.aiRank = item.rank
            action.aiRationale = item.rationale.take(RATIONALE_MAX)
        }
        roadmap.aiStatus = AiOrderStatus.READY
        roadmap.aiFailure = null
        roadmap.aiModel = draft.model
        roadmap.aiPromptVersion = draft.promptVersion
        roadmap.aiGeneratedAt = draft.generatedAt
        ai.recordProvenance(draft, AiTask.ROADMAP, AI_ENTITY_TYPE, roadmapId.toString())
        audit.record("roadmap.ai-order.ready", AI_ENTITY_TYPE, roadmapId.toString(), mapOf("requestId" to requestId.toString()))
    }

    /** The order will not come: the consultant keeps the catalogue's order, with the "AI unavailable" notice. */
    @Transactional
    fun failed(requestId: UUID, roadmapId: UUID, failure: String) {
        val roadmap = open(requestId, roadmapId) ?: return
        markFailed(roadmap, requestId, failure)
    }

    private fun markFailed(roadmap: RoadmapEntity, requestId: UUID, failure: String) {
        roadmap.aiStatus = AiOrderStatus.FAILED
        roadmap.aiFailure = failure
        audit.record(
            "roadmap.ai-order.fail", AI_ENTITY_TYPE, roadmap.id.toString(),
            mapOf("requestId" to requestId.toString(), "failure" to failure),
        )
    }

    /**
     * The roadmap, row locked, when [requestId] is still its pending request and its order still open; else null.
     * Locks the assessment row first, then the roadmap's (see the class KDoc), and reads the status under that lock.
     */
    private fun open(requestId: UUID, roadmapId: UUID): RoadmapEntity? {
        val assessmentId = roadmaps.findAssessmentIdById(roadmapId) ?: return null
        val assessment = assessments.findForUpdateById(assessmentId) ?: return null
        val roadmap = roadmaps.findForUpdateById(roadmapId) ?: return null
        if (roadmap.aiRequestId != requestId || roadmap.aiStatus != AiOrderStatus.PENDING) return null
        if (current.all().none { it.roadmap.id == roadmapId }) {
            log.info("AI order {} ignored: roadmap {} was replaced", requestId, roadmapId)
            return null
        }
        if (assessment.status == AssessmentStatus.VALIDATED) {
            log.info("AI order {} ignored: roadmap {} is already validated", requestId, roadmapId)
            return null
        }
        return roadmap
    }

    private companion object {
        val log = LoggerFactory.getLogger(RoadmapAiOrders::class.java)

        /** Each planned action exactly once, ranked 1..n with no gaps or repeats, and nothing else. */
        fun isPermutation(ranked: List<Pair<String?, Int?>>, actionIds: Set<String?>): Boolean =
            ranked.size == actionIds.size &&
                ranked.map { it.first }.toSet() == actionIds &&
                ranked.map { it.second ?: 0 }.sorted() == (1..actionIds.size).toList()
    }
}

/**
 * Listens for this plugin's roadmap drafts (docs/tenancy.md rule 4): after the publisher's commit, on another thread,
 * then `runAs(event)`, and only then [RoadmapAiOrders]' transaction. `fallbackExecution`: the retrier may publish
 * outside a transaction.
 */
@Component
class RoadmapAiOrderListener(private val tenants: TenantContext, private val orders: RoadmapAiOrders) {

    @Async
    @TransactionalEventListener(fallbackExecution = true)
    fun on(event: AiDraftReady) {
        if (!ours(event.requestedBy, event.entityType, event.task)) return
        val roadmapId = roadmapId(event.entityId) ?: return
        tenants.runAs(event) { orders.ready(event.requestId, roadmapId) }
    }

    @Async
    @TransactionalEventListener(fallbackExecution = true)
    fun on(event: AiDraftFailed) {
        if (!ours(event.requestedBy, event.entityType, event.task)) return
        val roadmapId = roadmapId(event.entityId) ?: return
        tenants.runAs(event) { orders.failed(event.requestId, roadmapId, event.failure.name) }
    }

    private fun ours(requestedBy: String, entityType: String, task: AiTask) =
        requestedBy == AI_REQUESTED_BY && entityType == AI_ENTITY_TYPE && task == AiTask.ROADMAP

    private fun roadmapId(entityId: String): UUID? = runCatching { UUID.fromString(entityId) }.getOrNull()
}

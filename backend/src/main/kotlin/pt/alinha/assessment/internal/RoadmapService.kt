package pt.alinha.assessment.internal

import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.domain.AiOrderStatus
import pt.alinha.assessment.internal.domain.RoadmapRules
import pt.alinha.assessment.internal.persistence.RoadmapActionEntity
import pt.alinha.assessment.internal.persistence.RoadmapEntity
import pt.alinha.core.aigateway.AiGateway
import pt.alinha.core.aigateway.AiRequest
import pt.alinha.core.aigateway.AiTask
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.compliance.Catalogue
import pt.alinha.core.compliance.Evaluation
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

/**
 * The remediation roadmap of an assessment (assessment#6). The tenant comes from the entities (TenantOwnedEntity).
 *
 * An assessment evaluated before roadmaps existed has results and no roadmap, and submit never runs again for it:
 * a reader (the consultant's review, assessment#8, and the client's view, assessment#9) shows that as "no roadmap
 * planned yet", never as a missing assessment.
 */
@Service
class RoadmapService(
    private val entities: EntityManager,
    private val audit: AuditTrail,
    private val json: JsonMapper,
    private val ai: AiGateway,
) {
    /**
     * Plans and stores the roadmap for [evaluation], audited (RNF04). Runs inside the submit's transaction, so the
     * roadmap exists exactly when the results do. `persist`, not a repository `save`: the ids are ours, so `save`
     * would `merge` and read each row before inserting it, with the assessment row locked.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun plan(assessmentId: UUID, catalogue: Catalogue, evaluation: Evaluation, at: Instant): RoadmapEntity {
        val roadmap = RoadmapEntity(UUID.randomUUID(), assessmentId, RoadmapRules.VERSION, at)
        val planned = RoadmapRules.plan(catalogue, evaluation, at)
        if (planned.isNotEmpty()) requestAiOrder(roadmap, catalogue, evaluation)
        entities.persist(roadmap)
        planned.forEachIndexed { position, action ->
            entities.persist(
                RoadmapActionEntity(
                    id = UUID.randomUUID(),
                    roadmapId = roadmap.id,
                    position = position,
                    controlId = action.controlId,
                    title = action.title,
                    priority = action.priority,
                    owner = action.owner,
                    dueOn = action.dueOn,
                    legalReferences = json.writeValueAsString(action.legalReferences),
                    evidence = json.writeValueAsString(action.evidence),
                ),
            )
        }
        // No action count: it is the number of controls not compliant, and the Designated Officer reads the audit
        // history (audit:read) before the consultant validates the results (assessment#8).
        audit.record(
            "roadmap.generate", "roadmap", roadmap.id.toString(),
            mapOf("assessmentId" to assessmentId.toString(), "rulesVersion" to RoadmapRules.VERSION),
        )
        return roadmap
    }

    /**
     * Queues the AI's proposed order of the planned actions (RF22) in this transaction, so it is asked for only if the
     * roadmap commits. The gateway builds `context.actions` from the evaluation's gaps, one per planned action (id =
     * control id), and redacts the context (RNF13). The answer arrives as AiDraftReady/AiDraftFailed
     * ([RoadmapAiOrderListener]); until then the consultant sees the catalogue's order. Nothing is asked for an empty
     * roadmap: there is nothing to order.
     */
    private fun requestAiOrder(roadmap: RoadmapEntity, catalogue: Catalogue, evaluation: Evaluation) {
        roadmap.aiRequestId = ai.requestDraft(
            AiRequest(AiTask.ROADMAP, catalogue, evaluation),
            requestedBy = AI_REQUESTED_BY, entityType = AI_ENTITY_TYPE, entityId = roadmap.id.toString(),
        )
        roadmap.aiStatus = AiOrderStatus.PENDING
    }

    /**
     * The roadmap planned for [assessmentId], or null when it was evaluated before roadmaps existed. HQL, so Hibernate
     * adds the tenant restriction (`@TenantId`) as it does to derived queries. Runs in the caller's transaction (the
     * validation's, with the assessment row locked).
     */
    fun plannedFor(assessmentId: UUID): RoadmapEntity? =
        entities.createQuery("select r from RoadmapEntity r where r.assessmentId = :id", RoadmapEntity::class.java)
            .setParameter("id", assessmentId)
            .resultList.firstOrNull()
}

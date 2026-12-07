package pt.alinha.assessment.internal

import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.domain.RoadmapRules
import pt.alinha.assessment.internal.persistence.RoadmapActionEntity
import pt.alinha.assessment.internal.persistence.RoadmapEntity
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
) {
    /**
     * Plans and stores the roadmap for [evaluation], audited (RNF04). Runs inside the submit's transaction, so the
     * roadmap exists exactly when the results do. `persist`, not a repository `save`: the ids are ours, so `save`
     * would `merge` and read each row before inserting it, with the assessment row locked.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun plan(assessmentId: UUID, catalogue: Catalogue, evaluation: Evaluation, at: Instant): RoadmapEntity {
        val roadmap = RoadmapEntity(UUID.randomUUID(), assessmentId, RoadmapRules.VERSION, at)
        entities.persist(roadmap)
        val planned = RoadmapRules.plan(catalogue, evaluation, at)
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
     * The roadmap planned for [assessmentId], or null when it was evaluated before roadmaps existed. HQL, so Hibernate
     * adds the tenant restriction (`@TenantId`) as it does to derived queries. Runs in the caller's transaction (the
     * validation's, with the assessment row locked).
     */
    fun plannedFor(assessmentId: UUID): RoadmapEntity? =
        entities.createQuery("select r from RoadmapEntity r where r.assessmentId = :id", RoadmapEntity::class.java)
            .setParameter("id", assessmentId)
            .resultList.firstOrNull()
}

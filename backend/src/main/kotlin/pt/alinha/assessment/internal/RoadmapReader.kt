package pt.alinha.assessment.internal

import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import pt.alinha.assessment.internal.domain.ActionOwner
import pt.alinha.assessment.internal.domain.ActionPriority
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.domain.RankableAction
import pt.alinha.assessment.internal.domain.RoadmapRanking
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.RoadmapActionEntity
import pt.alinha.assessment.internal.persistence.RoadmapActionRepository
import pt.alinha.assessment.internal.persistence.RoadmapEntity
import pt.alinha.assessment.internal.persistence.RoadmapRepository
import pt.alinha.assessment.AssessmentPlugin
import pt.alinha.core.access.Permissions
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.compliance.RoadmapActionRef
import pt.alinha.core.compliance.RoadmapActions
import pt.alinha.riskassets.api.LinkedRisk
import pt.alinha.riskassets.api.RiskAssetsApi
import pt.alinha.riskassets.api.RiskLevel
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

const val PROPOSAL_TITLE_MIN = 5
const val PROPOSAL_TITLE_MAX = 1000

/**
 * The current roadmap of the organization, ranked by its risks (risk-assets#6), and the actions a consultant proposes
 * on top of it. Also answers the core's [RoadmapActions] for plugins that link to actions. The tenant comes from the
 * entities (TenantOwnedEntity), so every query is the current organization's.
 */
@Service
class RoadmapReader(
    private val roadmaps: RoadmapRepository,
    private val actions: RoadmapActionRepository,
    private val assessments: AssessmentRepository,
    /** Inserts with `persist`, as [RoadmapService.plan]: the ids are ours, so a repository `save` would read first. */
    private val entities: EntityManager,
    private val audit: AuditTrail,
    private val json: JsonMapper,
    private val permissions: Permissions,
    /** Optional: without Risk & Assets, or when it fails, the roadmap keeps its planned order. */
    private val risks: ObjectProvider<RiskAssetsApi>,
    transactions: PlatformTransactionManager,
) : RoadmapActions {

    /** Every roadmap read of [current] in one read-only snapshot (REPEATABLE READ), so a concurrent write is all or nothing. */
    private val snapshot = TransactionTemplate(transactions).apply {
        isReadOnly = true
        isolationLevel = TransactionDefinition.ISOLATION_REPEATABLE_READ
    }

    private val writing = TransactionTemplate(transactions)

    /**
     * The roadmap's own rows are read in one snapshot; the risk register is read after it, in its own transaction. If
     * the register fails, only its transaction rolls back and the roadmap keeps its planned order, with
     * `rankingApplied = false`; inside the snapshot the failure would mark it rollback-only and the read would fail (500).
     */
    fun current(): RoadmapView {
        val stored = snapshot.execute { stored() } ?: throw RoadmapNotFoundException()
        return stored.ranked(riskSignals())
    }

    /**
     * Adds [title] at the end of the current roadmap, low priority and without deadline or legal basis yet, audited
     * with ids only (RNF04). The write commits first; the answer is then the action as [current] ranks it, so its
     * `baseRank` and `rank` are the ones a `GET` returns (a risk already linked to it may have moved it up).
     */
    fun propose(title: String?): RoadmapActionView {
        val text = validTitle(title) ?: throw InvalidProposalException()
        val id = writing.execute {
            val roadmap = roadmaps.findTopByOrderByGeneratedAtDescIdDesc() ?: throw RoadmapNotFoundException(onWrite = true)
            addAction(roadmap, text).id
        }
        return current().actions.first { it.id == id }
    }

    /**
     * [RoadmapActions.addProposed]: the same as [propose], in the caller's transaction, so Risk & Assets saves a risk
     * and the action it proposes together (alinha#239). The caller has validated [title]. Requires `roadmap:edit` here
     * too, so a caller that forgets to check cannot write to the roadmap under another permission.
     */
    @Transactional
    override fun addProposed(title: String): RoadmapActionRef? {
        val (resource, action) = AssessmentPlugin.ROADMAP_EDIT.split(':')
        permissions.require(resource, action)
        // Checked again here: the contract does not trust its caller to have validated the title.
        val text = requireNotNull(validTitle(title)) {
            "A proposed action needs $PROPOSAL_TITLE_MIN to $PROPOSAL_TITLE_MAX characters"
        }
        val roadmap = roadmaps.findTopByOrderByGeneratedAtDescIdDesc() ?: return null
        return RoadmapActionRef(addAction(roadmap, text).id, roadmap.id, null)
    }

    /** [title] trimmed, or null when it is missing, blank or out of bounds. */
    private fun validTitle(title: String?): String? =
        title?.trim()?.takeIf { it.length in PROPOSAL_TITLE_MIN..PROPOSAL_TITLE_MAX }

    private fun addAction(roadmap: RoadmapEntity, text: String): RoadmapActionEntity {
        val position = (actions.findFirstByRoadmapIdOrderByPositionDesc(roadmap.id)?.position ?: -1) + 1
        val action = RoadmapActionEntity(
            id = UUID.randomUUID(),
            roadmapId = roadmap.id,
            position = position,
            controlId = null,
            title = text,
            priority = ActionPriority.LOW,
            owner = ActionOwner.RESPONSIBLE,
            dueOn = null,
            legalReferences = "[]",
            evidence = "[]",
            proposed = true,
        )
        entities.persist(action)
        audit.record(
            "roadmap.action.propose", "roadmap", roadmap.id.toString(), mapOf("actionId" to action.id.toString()),
        )
        return action
    }

    /**
     * The latest roadmap's assessment is validated (assessment#8); the client sees risks only then (alinha#240). Only
     * the latest counts: every submission plans a new draft roadmap, so a new assessment cycle hides the register from
     * the client again, risks validated before included, until the consultant validates the new roadmap.
     */
    @Transactional(readOnly = true)
    override fun isValidated(): Boolean {
        val roadmap = roadmaps.findFirstByOrderByGeneratedAtDescIdDesc() ?: return false
        return assessments.findOneById(roadmap.assessmentId)?.status == AssessmentStatus.VALIDATED
    }

    @Transactional(readOnly = true)
    override fun find(ids: Collection<UUID>): List<RoadmapActionRef> {
        if (ids.isEmpty()) return emptyList()
        val roadmap = roadmaps.findFirstByOrderByGeneratedAtDescIdDesc() ?: return emptyList()
        return actions.findAllByIdIn(ids)
            .filter { it.proposed || it.roadmapId == roadmap.id }
            .map { RoadmapActionRef(it.id, it.roadmapId, it.controlId) }
    }

    /**
     * The actions of the current roadmap [roadmapId] in base order: the planned ones, then every proposal, oldest
     * first. A proposal outlives the roadmap it was made on and keeps its id, so the risks linked to it stay linked
     * when a new submit plans the next roadmap.
     */
    private fun actionsOf(roadmapId: UUID): List<RoadmapActionEntity> =
        actions.findAllByRoadmapIdAndProposedFalseOrderByPosition(roadmapId) + proposals()

    /** Proposals by the date of the roadmap they were made on; one whose roadmap is not found goes last, never a 500. */
    private fun proposals(): List<RoadmapActionEntity> {
        val proposed = actions.findAllByProposedTrue()
        val plannedAt = roadmaps.findAllByIdIn(proposed.map { it.roadmapId }.toSet()).associate { it.id to it.generatedAt }
        return proposed.sortedWith(compareBy({ plannedAt[it.roadmapId] ?: Instant.MAX }, { it.roadmapId }, { it.position }))
    }

    /** The current roadmap and its actions in base order, or null when the organization has none yet. */
    private fun stored(): StoredRoadmap? =
        roadmaps.findFirstByOrderByGeneratedAtDescIdDesc()?.let { StoredRoadmap(it, actionsOf(it.id)) }

    private data class StoredRoadmap(val roadmap: RoadmapEntity, val actions: List<RoadmapActionEntity>)

    private fun StoredRoadmap.ranked(signals: RiskSignals): RoadmapView {
        val base = actions.mapIndexed { index, action -> RankableAction(action.id, action.controlId, index) }
        val ranked = RoadmapRanking.rank(base, signals.byAction, signals.byControl)
        val byId = actions.associateBy { it.id }
        return RoadmapView(
            id = roadmap.id,
            assessmentId = roadmap.assessmentId,
            generatedAt = roadmap.generatedAt,
            rankingVersion = signals.rankingVersion,
            rankingApplied = signals.rankingVersion == RoadmapRanking.VERSION,
            actions = ranked.map { byId.getValue(it.id).toView(it.baseRank, it.rank, it.linkedRisks) },
        )
    }

    private fun riskSignals(): RiskSignals {
        val api = risks.getIfAvailable() ?: return NO_RISK_SIGNALS
        return try {
            RiskSignals(api.risksByAction(), api.levelsByControl(), RoadmapRanking.VERSION)
        } catch (e: Exception) {
            // Not swallowed: logged with its cause, and the answer says rankingApplied = false.
            log.warn("Risk register unavailable, the roadmap keeps its planned order", e)
            NO_RISK_SIGNALS
        }
    }

    /** What the register says, and the rule that therefore ranks the roadmap. */
    private data class RiskSignals(
        val byAction: Map<UUID, List<LinkedRisk>>,
        val byControl: Map<String, RiskLevel>,
        val rankingVersion: String,
    )

    private fun RoadmapActionEntity.toView(baseRank: Int, rank: Int, linked: List<LinkedRisk>) = RoadmapActionView(
        id = id,
        controlId = controlId,
        title = title,
        priority = priority.name.lowercase(),
        owner = owner.name.lowercase(),
        dueOn = dueOn,
        legalReferences = json.readValue(legalReferences, STRINGS),
        evidence = json.readValue(evidence, STRINGS),
        baseRank = baseRank,
        rank = rank,
        proposed = proposed,
        linkedRisks = linked.map { LinkedRiskView(it.riskId, it.level.name.lowercase(), it.title, it.plainLanguage) },
    )

    private companion object {
        val log = LoggerFactory.getLogger(RoadmapReader::class.java)
        val STRINGS = object : TypeReference<List<String>>() {}
        val NO_RISK_SIGNALS = RiskSignals(emptyMap(), emptyMap(), RoadmapRanking.NOT_APPLIED)
    }
}

/** `Roadmap` in the contract. */
data class RoadmapView(
    val id: UUID,
    val assessmentId: UUID,
    val generatedAt: java.time.Instant,
    val rankingVersion: String,
    /** False when the risk register could not be read (or is absent), so the actions keep their planned order. */
    val rankingApplied: Boolean,
    val actions: List<RoadmapActionView>,
)

/** `RoadmapAction` in the contract. */
data class RoadmapActionView(
    val id: UUID,
    val controlId: String?,
    val title: String,
    val priority: String,
    val owner: String,
    val dueOn: java.time.LocalDate?,
    val legalReferences: List<String>,
    val evidence: List<String>,
    val baseRank: Int,
    val rank: Int,
    val proposed: Boolean,
    val linkedRisks: List<LinkedRiskView>,
)

/** `LinkedRisk` in the contract. */
data class LinkedRiskView(val riskId: UUID, val level: String, val title: String, val plainLanguage: String?)

/** `RoadmapActionProposal` in the contract. */
data class RoadmapActionProposal(val title: String? = null)

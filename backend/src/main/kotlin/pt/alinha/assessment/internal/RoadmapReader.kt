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
import pt.alinha.assessment.internal.domain.AiOrderStatus
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.domain.RankableAction
import pt.alinha.assessment.internal.domain.RoadmapRanking
import pt.alinha.assessment.internal.persistence.RoadmapActionEntity
import pt.alinha.assessment.internal.persistence.RoadmapActionRepository
import pt.alinha.assessment.internal.persistence.RoadmapEntity
import pt.alinha.assessment.internal.persistence.RoadmapRepository
import pt.alinha.assessment.AssessmentPlugin
import pt.alinha.core.access.Permissions
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.compliance.CatalogueRegistry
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
 * The current roadmap of each framework of the organization ([CurrentRoadmaps]: one roadmap per assessment, the newest
 * per framework), ranked by its risks (risk-assets#6), and the actions a consultant proposes on top of it. Also
 * answers the core's [RoadmapActions] for plugins that link to actions. The tenant comes from the entities
 * (TenantOwnedEntity), so every query is the current organization's.
 */
@Service
class RoadmapReader(
    private val roadmaps: RoadmapRepository,
    private val current: CurrentRoadmaps,
    private val actions: RoadmapActionRepository,
    private val catalogues: CatalogueRegistry,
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
    /**
     * The current roadmap of [framework]; without one, the default ([CurrentRoadmaps.of]). 404 when that framework
     * has no roadmap (also for an unknown framework id).
     */
    fun current(framework: String? = null): RoadmapView {
        val stored = snapshot.execute { stored(framework) } ?: throw RoadmapNotFoundException()
        if (!stored.validated && !isReviewer()) throw RoadmapUnderReviewException()
        return stored.ranked(riskSignals())
    }

    /**
     * The current roadmap of [framework] (the default without one) as [current] ranks it, for a caller whose
     * permissions are given rather than read from the request (the assistant's context). Null when there is none, or
     * when it is not validated and [reviewer] is false: nothing reaches the client before the consultant approves it.
     */
    fun visibleTo(reviewer: Boolean, framework: String? = null): RoadmapView? {
        val stored = snapshot.execute { stored(framework) } ?: return null
        if (!stored.validated && !reviewer) return null
        return stored.ranked(riskSignals())
    }

    /** Whether the roadmap of [framework] (the default without one) exists and is validated; null when there is none. */
    fun validated(framework: String? = null): Boolean? = snapshot.execute { current.of(framework)?.let {
        it.assessment.status == AssessmentStatus.VALIDATED
    } }

    /**
     * The current roadmap of every framework that has one, default framework first (`GET /roadmaps`). The client's
     * people get only the validated ones: nothing reaches them before the consultant approves it (RNF12, RF22).
     */
    fun summaries(): List<RoadmapSummaryView> {
        val all = snapshot.execute { current.all().map { it.toSummary() } }.orEmpty()
        return if (isReviewer()) all else all.filter { it.validated }
    }

    /** Whoever edits the roadmap (the consultant) reads it before validation; anyone else only after. */
    private fun isReviewer(): Boolean {
        val (resource, action) = AssessmentPlugin.ROADMAP_EDIT.split(':')
        return permissions.has(resource, action)
    }

    /**
     * Adds [title] at the end of the current roadmap of [framework] (the default without one), low priority and
     * without deadline or legal basis yet, audited with ids only (RNF04). The write commits first; the answer is then
     * the action as [current] ranks it, so its `baseRank` and `rank` are the ones a `GET` returns (a risk already
     * linked to it may have moved it up).
     */
    fun propose(title: String?, framework: String? = null): RoadmapActionView {
        val text = validTitle(title) ?: throw InvalidProposalException()
        val (id, ofFramework) = checkNotNull(
            writing.execute {
                val target = lockedCurrent(framework) ?: throw RoadmapNotFoundException(onWrite = true)
                addAction(target.roadmap, text).id to target.framework
            },
        )
        return current(ofFramework).actions.first { it.id == id }
    }

    /** [RoadmapActions.addProposed] on the default roadmap. */
    @Transactional
    override fun addProposed(title: String): RoadmapActionRef? = addProposed(title, null)

    /**
     * [RoadmapActions.addProposed]: the same as [propose], in the caller's transaction, so Risk & Assets saves a risk
     * and the action it proposes together (alinha#239). The caller has validated [title]. Requires `roadmap:edit` here
     * too, so a caller that forgets to check cannot write to the roadmap under another permission. Null when
     * [framework] (or, without one, the organization) has no roadmap.
     */
    @Transactional
    override fun addProposed(title: String, framework: String?): RoadmapActionRef? {
        val (resource, action) = AssessmentPlugin.ROADMAP_EDIT.split(':')
        permissions.require(resource, action)
        // Checked again here: the contract does not trust its caller to have validated the title.
        val text = requireNotNull(validTitle(title)) {
            "A proposed action needs $PROPOSAL_TITLE_MIN to $PROPOSAL_TITLE_MAX characters"
        }
        val target = lockedCurrent(framework) ?: return null
        return RoadmapActionRef(addAction(target.roadmap, text).id, target.roadmap.id, null)
    }

    /**
     * The current roadmap of [framework], its row locked until the transaction ends, so two proposals never take the
     * same position. Null when there is none.
     */
    private fun lockedCurrent(framework: String?): LockedRoadmap? {
        val target = current.of(framework) ?: return null
        val roadmap = roadmaps.findForUpdateById(target.roadmap.id) ?: return null
        return LockedRoadmap(target.framework, roadmap)
    }

    private data class LockedRoadmap(val framework: String, val roadmap: RoadmapEntity)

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
     * The assessment of the default roadmap ([CurrentRoadmaps.of] without a framework, the one `GET /roadmap` shows and
     * risks propose to) is validated (assessment#8); the client sees risks only then (alinha#240). That is the
     * NIS2/QNRCS roadmap when there is one, else the newest of any framework. Another framework never gates it: a
     * SOC-CMM submit does not hide a validated NIS2/QNRCS register, and a validated SOC-CMM roadmap does not open it
     * while the NIS2/QNRCS one is a draft (ADR 0007). Within that framework only the current roadmap counts: every
     * submission plans a new draft roadmap, so a new NIS2/QNRCS cycle hides the register from the client again, risks
     * validated before included, until the consultant validates the new roadmap.
     */
    @Transactional(readOnly = true)
    override fun isValidated(): Boolean = current.of(null)?.assessment?.status == AssessmentStatus.VALIDATED

    @Transactional(readOnly = true)
    override fun find(ids: Collection<UUID>): List<RoadmapActionRef> {
        if (ids.isEmpty()) return emptyList()
        val currentIds = current.all().mapTo(mutableSetOf()) { it.roadmap.id }
        if (currentIds.isEmpty()) return emptyList()
        return actions.findAllByIdIn(ids)
            .filter { it.proposed || it.roadmapId in currentIds }
            .map { RoadmapActionRef(it.id, it.roadmapId, it.controlId) }
    }

    /**
     * The actions of the current roadmap [of] its framework in base order: the planned ones, then every proposal made
     * on a roadmap of the same framework, oldest first. A proposal outlives the roadmap it was made on and keeps its
     * id, so the risks linked to it stay linked when a new submit of that framework plans the next roadmap; another
     * framework's proposals stay on that framework's roadmap.
     */
    private fun actionsOf(of: CurrentRoadmap): List<RoadmapActionEntity> =
        aiOrdered(of.roadmap, actions.findAllByRoadmapIdAndProposedFalseOrderByPosition(of.roadmap.id)) +
            proposals(of.ofFramework)

    /**
     * The planned actions in the AI's proposed order once it is READY (RF22), an action the AI left out after the
     * others in planned order; else the planned (catalogue) order. Validation freezes it: a draft that arrives later
     * is ignored ([RoadmapAiOrders]).
     */
    private fun aiOrdered(roadmap: RoadmapEntity, planned: List<RoadmapActionEntity>): List<RoadmapActionEntity> =
        if (roadmap.aiStatus != AiOrderStatus.READY) planned
        else planned.sortedWith(compareBy(nullsLast()) { it.aiRank })

    /** Proposals made on [roadmaps], by the date of the roadmap they were made on. */
    private fun proposals(roadmaps: List<RoadmapEntity>): List<RoadmapActionEntity> {
        val plannedAt = roadmaps.associate { it.id to it.generatedAt }
        return actions.findAllByProposedTrueAndRoadmapIdIn(plannedAt.keys)
            .sortedWith(compareBy({ plannedAt[it.roadmapId] ?: Instant.MAX }, { it.roadmapId }, { it.position }))
    }

    /** The current roadmap of [framework] and its actions in base order, or null when there is none yet. */
    private fun stored(framework: String?): StoredRoadmap? =
        current.of(framework)?.let {
            StoredRoadmap(it.framework, it.roadmap, actionsOf(it), it.assessment.status == AssessmentStatus.VALIDATED)
        }

    private data class StoredRoadmap(
        val framework: String,
        val roadmap: RoadmapEntity,
        val actions: List<RoadmapActionEntity>,
        val validated: Boolean,
    )

    private fun CurrentRoadmap.toSummary() = RoadmapSummaryView(
        framework = framework,
        frameworkTitle = catalogues.get(framework, assessment.catalogueVersion)?.title ?: framework,
        roadmapId = roadmap.id,
        assessmentId = assessment.id,
        validated = assessment.status == AssessmentStatus.VALIDATED,
        generatedAt = roadmap.generatedAt,
    )

    private fun StoredRoadmap.ranked(signals: RiskSignals): RoadmapView {
        val base = actions.mapIndexed { index, action -> RankableAction(action.id, action.controlId, index) }
        val ranked = RoadmapRanking.rank(base, signals.byAction, signals.byControl)
        val byId = actions.associateBy { it.id }
        return RoadmapView(
            id = roadmap.id,
            assessmentId = roadmap.assessmentId,
            framework = framework,
            generatedAt = roadmap.generatedAt,
            rankingVersion = signals.rankingVersion,
            rankingApplied = signals.rankingVersion == RoadmapRanking.VERSION,
            validated = validated,
            aiOrder = roadmap.aiOrderView(),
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
        aiRank = aiRank,
        aiRationale = aiRationale,
    )

    private fun RoadmapEntity.aiOrderView() = AiOrderView(
        status = aiStatus?.name?.lowercase() ?: AI_ORDER_UNAVAILABLE,
        model = aiModel,
        promptVersion = aiPromptVersion,
        generatedAt = aiGeneratedAt,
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
    /** The catalogue id of the roadmap's assessment (one current roadmap per framework). */
    val framework: String,
    val generatedAt: java.time.Instant,
    val rankingVersion: String,
    /** False when the risk register could not be read (or is absent), so the actions keep their planned order. */
    val rankingApplied: Boolean,
    val actions: List<RoadmapActionView>,
    /** The roadmap's assessment is validated: its order is the one the consultant approved (RF22). */
    val validated: Boolean = false,
    /** The AI's proposed order (RF22). When `ready`, `baseRank` is the AI's order instead of the catalogue's. */
    val aiOrder: AiOrderView = AiOrderView(AI_ORDER_UNAVAILABLE),
)

/** No AI order: planned before RF22, or an empty roadmap. */
const val AI_ORDER_UNAVAILABLE = "unavailable"

/** `AiOrder` in the contract: the AI's proposed order of a roadmap and its provenance (RNF14). */
data class AiOrderView(
    /** pending | ready | failed | unavailable. */
    val status: String,
    val model: String? = null,
    val promptVersion: String? = null,
    val generatedAt: Instant? = null,
) {
    /** Mandatory label (AI Act): the order and rationales are AI-generated. */
    val aiGenerated: Boolean = true
}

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
    /** The AI's proposed position (1 first) once `aiOrder.status` is `ready`; null for a proposal. */
    val aiRank: Int? = null,
    /** Why the AI put it there; AI-generated (label it). */
    val aiRationale: String? = null,
)

/** `LinkedRisk` in the contract. */
data class LinkedRiskView(val riskId: UUID, val level: String, val title: String, val plainLanguage: String?)

/** `RoadmapSummary` in the contract: the current roadmap of one framework. */
data class RoadmapSummaryView(
    val framework: String,
    /** The catalogue's title, for a tab or selector; the framework id when the catalogue is not loaded. */
    val frameworkTitle: String,
    val roadmapId: UUID,
    val assessmentId: UUID,
    /** The roadmap's assessment is validated (assessment#8). */
    val validated: Boolean,
    val generatedAt: Instant,
)

/** `RoadmapActionProposal` in the contract. [framework]: whose current roadmap gets the action; null is the default. */
data class RoadmapActionProposal(val title: String? = null, val framework: String? = null)

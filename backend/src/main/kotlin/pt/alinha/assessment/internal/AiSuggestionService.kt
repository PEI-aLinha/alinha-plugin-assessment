package pt.alinha.assessment.internal

import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import pt.alinha.assessment.internal.domain.AiOrder
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.persistence.AiSuggestionEntity
import pt.alinha.assessment.internal.persistence.AiSuggestionItemEntity
import pt.alinha.assessment.internal.persistence.AiSuggestionItemRepository
import pt.alinha.assessment.internal.persistence.AiSuggestionRepository
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.ResultRepository
import pt.alinha.assessment.internal.persistence.RoadmapActionEntity
import pt.alinha.assessment.internal.persistence.RoadmapActionRepository
import pt.alinha.assessment.internal.persistence.StoredEvidence
import pt.alinha.assessment.internal.persistence.SuggestionDecision
import pt.alinha.core.aigateway.AiDraft
import pt.alinha.core.aigateway.AiDraftRejectedException
import pt.alinha.core.aigateway.AiServiceUnavailableException
import pt.alinha.core.aigateway.AiGateway
import pt.alinha.core.aigateway.AiRequest
import pt.alinha.core.aigateway.AiTask
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.compliance.Catalogue
import pt.alinha.core.compliance.CatalogueRegistry
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.compliance.Evaluation
import pt.alinha.core.compliance.Nis2Classification
import tools.jackson.core.JacksonException
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

private const val MAX_RATIONALE = 4000

/**
 * The AI ranks the first 200 actions of the rules' order (the core's `MAX_DRAFT_ACTIONS`); the rest keep it. The core
 * sends them to the AI Service in parallel requests of at most 25 actions each (alinha#322 capped this at 25 when it
 * was a single request), so the whole draft fits one read timeout.
 * Within a group the order is the AI's; across groups it is the catalogue's level order, and a rationale's "first"
 * means first in its group.
 */
private const val AI_RANKED_ACTIONS = 200

/**
 * The AI's suggested order of a roadmap (FR21, FR22). The Compliance Engine's order stays the source of truth (RNF05):
 * the AI only ranks the actions and says why, the consultant accepts or rejects each one, and only accepted items move
 * an action. Only the AI Gateway talks to the AI Service (RNF11), and it is called outside any transaction.
 */
@Service
class AiSuggestionService(
    private val assessments: AssessmentRepository,
    private val results: ResultRepository,
    private val actions: RoadmapActionRepository,
    private val suggestions: AiSuggestionRepository,
    private val items: AiSuggestionItemRepository,
    private val roadmaps: RoadmapService,
    private val catalogues: CatalogueRegistry,
    private val gateway: AiGateway,
    private val tenantContext: AiTenantContext,
    private val currentEvidence: CurrentEvidence,
    private val audit: AuditTrail,
    private val entities: EntityManager,
    private val json: JsonMapper,
    transactionManager: PlatformTransactionManager,
) {
    private val reading = TransactionTemplate(transactionManager).apply { isReadOnly = true }
    private val writing = TransactionTemplate(transactionManager)

    /** What the read step found: an answer already (stored, or "unavailable"), or what the AI needs. */
    private sealed interface Prepared {
        data class Done(val view: AiSuggestionsView) : Prepared

        data class Ask(
            val roadmapId: UUID,
            val actions: List<RoadmapActionEntity>,
            val catalogue: Catalogue,
            val evaluation: Evaluation,
            val classification: Nis2Classification,
            val evidence: List<StoredEvidence>,
        ) : Prepared
    }

    /**
     * Asks the AI for the order, once per roadmap: a stored suggestion is returned as it is, with no AI call and no
     * audit entry, until the consultant discards it ([discard]). Not transactional: the AI call must not hold a
     * connection, so the read and the write are two short transactions of their own. An AI that fails, or a request
     * the gateway refuses to send, is `unavailable`, never an error.
     */
    fun request(assessmentId: UUID): AiSuggestionsView {
        val ask = when (val prepared = reading.execute { prepare(assessmentId) }!!) {
            is Prepared.Done -> return prepared.view
            is Prepared.Ask -> prepared
        }
        // Codes, ids and levels about the organization only: no free text and no personal data (RNF13).
        val clientData = tenantContext.build(ask.classification, rankedControls(ask.actions), ask.evidence)
        val draft = try {
            gateway.draft(AiRequest(AiTask.ROADMAP, ask.catalogue, ask.evaluation, clientData))
        } catch (e: AiServiceUnavailableException) {
            log.warn("AI suggestions unavailable (code={})", e.code)
            return unavailable(ask.actions)
        } catch (e: AiDraftRejectedException) {
            log.warn("AI suggestions rejected (reason={})", e.reason)
            return unavailable(ask.actions)
        } catch (e: IllegalArgumentException) {
            // shortcut: the gateway refuses to send a request it cannot (no gaps, over the gateway's limit of 200 actions per draft) with
            // an IllegalArgumentException: the same outcome for the consultant as an AI that did not answer, and its
            // limits stay the core's. Any other IllegalArgumentException from the gateway also ends here, so the stack
            // trace is logged to keep a real bug visible.
            log.warn("AI suggestions not requested: {}", e.message, e)
            return unavailable(ask.actions)
        }
        if (!matches(draft, ask.actions)) {
            log.warn("AI suggestions do not match the roadmap, thrown away")
            return unavailable(ask.actions)
        }
        return writing.execute { store(assessmentId, ask, draft) }!!
    }

    /**
     * What the consultant ([reviewer]) or the client sees. The consultant sees every item in any state. The client
     * sees nothing before the roadmap is validated (checked before anything is read) and only accepted items after.
     * "Validated" is the assessment's `VALIDATED` status: `validateAssessment` sets it and publishes `RoadmapValidated`
     * in the same transaction, so the two are the same moment. Never "unavailable": that is only the answer to a
     * request.
     */
    fun read(assessmentId: UUID, reviewer: Boolean): AiSuggestionsView = reading.execute {
        val assessment = assessments.findOneById(assessmentId) ?: throw AssessmentNotFoundException()
        if (!reviewer && assessment.status != AssessmentStatus.VALIDATED) throw ResultsUnderReviewException()
        val roadmap = roadmaps.plannedFor(assessmentId) ?: return@execute none(emptyList())
        val suggestion = suggestions.findOneByRoadmapIdAndDiscardedAtIsNull(roadmap.id) ?: return@execute none(actions.findAllByRoadmapIdOrderByPosition(roadmap.id))
        val view = viewOf(suggestion)
        if (reviewer) return@execute view
        val accepted = view.items.filter { it.decision == "accepted" }
        if (accepted.isEmpty()) none(actions.findAllByRoadmapIdOrderByPosition(roadmap.id)) else view.copy(
            items = accepted,
            sources = accepted.flatMap { it.sources }.distinct(),
        )
    }

    /**
     * The consultant's decision on one item, until the roadmap is validated. The assessment row is locked first, so a
     * decision and the validation run one at a time. The same decision again changes and audits nothing. Returns the
     * consultant's view.
     */
    fun decide(assessmentId: UUID, itemId: UUID, decision: SuggestionDecision, decidedBy: String): AiSuggestionsView =
        writing.execute {
            val assessment = assessments.findForUpdateById(assessmentId) ?: throw AssessmentNotFoundException()
            if (assessment.status != AssessmentStatus.EVALUATED) throw AiSuggestionsClosedException(assessment.status)
            val roadmap = roadmaps.plannedFor(assessmentId) ?: throw AiSuggestionNotFoundException()
            val suggestion = suggestions.findOneByRoadmapIdAndDiscardedAtIsNull(roadmap.id) ?: throw AiSuggestionNotFoundException()
            val item = items.findOneByIdAndSuggestionId(itemId, suggestion.id) ?: throw AiSuggestionNotFoundException()
            if (item.decision != decision) {
                item.decision = decision
                item.decidedBy = decidedBy
                item.decidedAt = Instant.now()
                audit.record(
                    "roadmap.ai_suggestion.${decision.name.lowercase()}", "ai_suggestion_item", item.id.toString(),
                    mapOf("suggestionId" to suggestion.id.toString(), "actionId" to item.actionId.toString(), "fields" to listOf("decision")),
                )
                entities.flush()
            }
            viewOf(suggestion)
        }

    /**
     * Discards the live suggestion so the consultant can ask for a new one (FR22), only while the assessment is
     * `evaluated` and none of its items is accepted: accepted decisions are never thrown away. The suggestion is kept,
     * marked with who discarded it and when, and audited. Returns the consultant's view: `none`, the deterministic order.
     */
    fun discard(assessmentId: UUID, discardedBy: String): AiSuggestionsView =
        writing.execute {
            val assessment = assessments.findForUpdateById(assessmentId) ?: throw AssessmentNotFoundException()
            if (assessment.status != AssessmentStatus.EVALUATED) throw AiSuggestionsClosedException(assessment.status)
            val roadmap = roadmaps.plannedFor(assessmentId) ?: throw AiSuggestionNotFoundException()
            val suggestion = suggestions.findOneByRoadmapIdAndDiscardedAtIsNull(roadmap.id)
                ?: throw AiSuggestionNotFoundException()
            if (items.findAllBySuggestionId(suggestion.id).any { it.decision == SuggestionDecision.ACCEPTED }) {
                throw AiSuggestionHasAcceptedItemsException()
            }
            suggestion.discardedAt = Instant.now()
            suggestion.discardedBy = discardedBy
            audit.record(
                "roadmap.ai_suggestion.discard", "ai_suggestion", suggestion.id.toString(),
                mapOf("roadmapId" to roadmap.id.toString(), "assessmentId" to assessmentId.toString(), "fields" to listOf("discardedAt")),
            )
            entities.flush()
            none(actions.findAllByRoadmapIdOrderByPosition(roadmap.id))
        }!!

    private fun prepare(assessmentId: UUID): Prepared {
        val assessment = assessments.findOneById(assessmentId) ?: throw AssessmentNotFoundException()
        if (assessment.status != AssessmentStatus.EVALUATED) throw AiSuggestionsClosedException(assessment.status)
        val roadmap = roadmaps.plannedFor(assessmentId) ?: throw RoadmapNotPlannedException()
        suggestions.findOneByRoadmapIdAndDiscardedAtIsNull(roadmap.id)?.let { return Prepared.Done(viewOf(it)) }
        val stored = actions.findAllByRoadmapIdOrderByPosition(roadmap.id)
        if (stored.none { it.controlId != null }) return Prepared.Done(unavailable(stored))
        val evaluation = storedEvaluation(assessmentId) ?: return Prepared.Done(unavailable(stored))
        val catalogue = catalogues.get(assessment.framework, assessment.catalogueVersion)
            ?: error("Catalogue ${assessment.framework} v${assessment.catalogueVersion} is missing")
        return Prepared.Ask(
            roadmap.id, stored, catalogue, limitedToRanked(evaluation, stored),
            assessment.nis2Classification, currentEvidence.of(rankedControls(stored)),
        )
    }

    /** The controls of the actions the AI ranks: the first [AI_RANKED_ACTIONS] that have a control. */
    private fun rankedControls(actions: List<RoadmapActionEntity>): Set<String> =
        actions.mapNotNull { it.controlId }.take(AI_RANKED_ACTIONS).toSet()

    /** The evaluation without the gaps the AI does not rank; unchanged when all of them fit. */
    private fun limitedToRanked(evaluation: Evaluation, actions: List<RoadmapActionEntity>): Evaluation {
        if (actions.count { it.controlId != null } <= AI_RANKED_ACTIONS) return evaluation
        val ranked = rankedControls(actions)
        return evaluation.copy(
            controls = evaluation.controls.filter { it.status == ControlStatus.COMPLIANT || it.controlId in ranked },
            gaps = evaluation.gaps.filter { it.controlId in ranked },
        )
    }

    /** The evaluation saved with the result, or null when it was not kept or can no longer be read. */
    private fun storedEvaluation(assessmentId: UUID): Evaluation? {
        val stored = results.findOneByAssessmentId(assessmentId)?.evaluation ?: return null
        return try {
            json.readValue(stored, Evaluation::class.java)
        } catch (e: JacksonException) {
            log.error("The stored evaluation of assessment {} cannot be read", assessmentId, e)
            null
        }
    }

    /**
     * The draft ranks exactly the actions the AI was asked to rank ([rankedControls]): each control once (`actionId` is the control id), ranks
     * 1..n, and a non-blank rationale of at most 4000 characters. Anything else is not trusted, whatever the gateway checked.
     */
    private fun matches(draft: AiDraft, actions: List<RoadmapActionEntity>): Boolean {
        val controls = rankedControls(actions)
        val ids = draft.items.map { it.actionId }
        return ids.size == controls.size && ids.toSet() == controls &&
            draft.items.map { it.rank }.sortedBy { it ?: 0 } == (1..controls.size).toList() &&
            draft.items.all { it.rationale.isNotBlank() && it.rationale.length <= MAX_RATIONALE }
    }

    /** The deterministic order stays: no suggestion is stored and nothing is audited. */
    private fun unavailable(stored: List<RoadmapActionEntity>) = AiSuggestionsView(
        status = "unavailable", aiGenerated = false, model = null, promptVersion = null, sources = emptyList(),
        generatedAt = null, items = emptyList(), order = stored.map { it.id },
    )

    /** No suggestion to show: the deterministic order stays. */
    private fun none(stored: List<RoadmapActionEntity>) = AiSuggestionsView(
        status = "none", aiGenerated = false, model = null, promptVersion = null, sources = emptyList(),
        generatedAt = null, items = emptyList(), order = stored.map { it.id },
    )

    /**
     * One transaction: the row lock, the re-check, the suggestion, its audit entry and the draft's provenance (RNF04).
     * Everything read before the AI call is read again under the lock: the assessment may have been validated (409), a
     * suggestion stored by another request (returned as it is), or the roadmap changed (the draft no longer matches its
     * actions: `unavailable`, nothing stored).
     */
    private fun store(assessmentId: UUID, ask: Prepared.Ask, draft: AiDraft): AiSuggestionsView {
        val assessment = assessments.findForUpdateById(assessmentId) ?: throw AssessmentNotFoundException()
        if (assessment.status != AssessmentStatus.EVALUATED) throw AiSuggestionsClosedException(assessment.status)
        suggestions.findOneByRoadmapIdAndDiscardedAtIsNull(ask.roadmapId)?.let { return viewOf(it) }
        val current = actions.findAllByRoadmapIdOrderByPosition(ask.roadmapId)
        if (roadmaps.plannedFor(assessmentId)?.id != ask.roadmapId || !matches(draft, current)) {
            log.warn("The roadmap changed while the AI answered, its suggestions are thrown away")
            return unavailable(current)
        }

        val byControl = current.filter { it.controlId != null }.associateBy { it.controlId!! }
        val suggestion = AiSuggestionEntity(
            id = UUID.randomUUID(),
            roadmapId = ask.roadmapId,
            model = draft.model,
            promptVersion = draft.promptVersion,
            sources = json.writeValueAsString(draft.sources),
            generatedAt = draft.generatedAt,
            aiGenerated = draft.aiGenerated,
            createdAt = Instant.now(),
        )
        entities.persist(suggestion)
        draft.items.forEach {
            entities.persist(
                AiSuggestionItemEntity(
                    id = UUID.randomUUID(),
                    suggestionId = suggestion.id,
                    actionId = byControl.getValue(it.actionId).id,
                    suggestedRank = it.rank!!,
                    rationale = it.rationale,
                    sources = json.writeValueAsString(it.sources),
                ),
            )
        }
        audit.record(
            "roadmap.ai_suggestion.create", "ai_suggestion", suggestion.id.toString(),
            mapOf("roadmapId" to ask.roadmapId.toString(), "assessmentId" to assessmentId.toString(), "items" to draft.items.size),
        )
        gateway.recordProvenance(draft, AiTask.ROADMAP, "ai_suggestion", suggestion.id.toString())
        entities.flush()
        return viewOf(suggestion)
    }

    /** The suggestion with its items, and the final order: the deterministic one with only accepted items moved. */
    private fun viewOf(suggestion: AiSuggestionEntity): AiSuggestionsView {
        val stored = actions.findAllByRoadmapIdOrderByPosition(suggestion.roadmapId)
        val byId = stored.associateBy { it.id }
        // 1-based place in the deterministic order (the contract), not the 0-based roadmap_action.position.
        val places = stored.withIndex().associate { (index, action) -> action.id to index + 1 }
        val itemViews = items.findAllBySuggestionId(suggestion.id).sortedBy { it.suggestedRank }.map {
            val action = byId.getValue(it.actionId)
            AiSuggestionItemView(
                id = it.id,
                actionId = action.id,
                controlId = action.controlId!!,
                title = action.title,
                position = places.getValue(action.id),
                suggestedRank = it.suggestedRank,
                rationale = it.rationale,
                sources = json.readValue(it.sources, STRINGS),
                decision = it.decision.name.lowercase(),
            )
        }
        val accepted = items.findAllBySuggestionId(suggestion.id)
            .filter { it.decision == SuggestionDecision.ACCEPTED }.associate { it.actionId to it.suggestedRank }
        return AiSuggestionsView(
            status = "ready",
            aiGenerated = suggestion.aiGenerated,
            model = suggestion.model,
            promptVersion = suggestion.promptVersion,
            sources = json.readValue(suggestion.sources, STRINGS),
            generatedAt = suggestion.generatedAt,
            items = itemViews,
            order = AiOrder.apply(stored.map { it.id }, accepted),
        )
    }

    private companion object {
        val log = LoggerFactory.getLogger(AiSuggestionService::class.java)
        val STRINGS = object : TypeReference<List<String>>() {}
    }
}

package pt.alinha.assessment.internal.domain

import pt.alinha.riskassets.api.LinkedRisk
import pt.alinha.riskassets.api.RiskLevel
import java.util.UUID

/** What [RoadmapRanking] needs of an action: its id, its control and its place in the planned (base) order. */
data class RankableAction(val id: UUID, val controlId: String?, val position: Int)

/** One action once ranked. Ranks start at 1. */
data class RankedAction(
    val id: UUID,
    val baseRank: Int,
    val rank: Int,
    /** Risks linked to the action, highest level first. */
    val linkedRisks: List<LinkedRisk>,
)

/**
 * Raises roadmap actions by the risks of the risk register (US36, risk-assets#6). Deterministic, never an LLM
 * (RNF05), and computed on every read, so a link removed in the register puts the action back at once.
 *
 * Each action weighs the highest level among the risks linked to it, or linked to an action of the same control in an
 * older roadmap ([levelsByControl]). Higher weight first; equal weights keep the planned order. An action with no
 * risk keeps its place relative to the others with no risk.
 *
 * [levelsByControl] is deliberately not split by framework: control ids are canonical (the same id in several
 * catalogues is the same measure, `CatalogueRegistry.frameworksWithControl`), so a risk on that measure raises it on
 * every roadmap that has it. Different measures have different ids.
 */
object RoadmapRanking {
    const val VERSION = "roadmap-ranking/1"

    /** The version a roadmap reports when the risk register could not be read, so it kept its planned order. */
    const val NOT_APPLIED = "planned-order/1"

    fun rank(
        actions: List<RankableAction>,
        risksByAction: Map<UUID, List<LinkedRisk>>,
        levelsByControl: Map<String, RiskLevel>,
    ): List<RankedAction> {
        val base = actions.sortedWith(compareBy(RankableAction::position, RankableAction::id))
        val baseRank = base.withIndex().associate { (index, action) -> action.id to index + 1 }
        return base
            .sortedByDescending { weight(risksByAction[it.id].orEmpty(), it.controlId?.let(levelsByControl::get)) }
            .mapIndexed { index, action ->
                RankedAction(action.id, baseRank.getValue(action.id), index + 1, risksByAction[action.id].orEmpty())
            }
    }

    /** 0 with no risk, then the highest level's weight. */
    private fun weight(linked: List<LinkedRisk>, controlLevel: RiskLevel?): Int =
        (linked.map { it.level } + listOfNotNull(controlLevel)).maxOfOrNull(::levelWeight) ?: 0

    /** Explicit, so reordering or adding a [RiskLevel] never changes the ranking silently (alinha#239). */
    private fun levelWeight(level: RiskLevel): Int = when (level) {
        RiskLevel.LOW -> 1
        RiskLevel.MEDIUM -> 2
        RiskLevel.HIGH -> 3
    }
}

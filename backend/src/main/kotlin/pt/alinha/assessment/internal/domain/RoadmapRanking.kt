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
 */
object RoadmapRanking {
    const val VERSION = "roadmap-ranking/1"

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

    /** 0 with no risk, then 1 (low) to 3 (high). */
    private fun weight(linked: List<LinkedRisk>, controlLevel: RiskLevel?): Int =
        (linked.map { it.level } + listOfNotNull(controlLevel)).maxOrNull()?.let { it.ordinal + 1 } ?: 0
}

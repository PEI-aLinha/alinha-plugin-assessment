package pt.alinha.assessment.internal.domain

import java.util.UUID

/**
 * The final roadmap order once the consultant has accepted some AI suggestions (FR22).
 *
 * Only accepted actions move. Each accepted action takes one of the places it already holds in the deterministic order,
 * and those places are refilled by the accepted actions sorted by their suggested rank. Actions that were not accepted
 * stay where they are. So an accepted action never leaves its slot, and an AI order can never displace a rejected or
 * pending action. Equal ranks keep their deterministic order (stable sort). Ids in [acceptedRanks] that are not in
 * [deterministic] are ignored.
 *
 * Deterministic and pure: no LLM is involved, so the result is reproducible from the same inputs (RNF05).
 */
object AiOrder {
    fun apply(deterministic: List<UUID>, acceptedRanks: Map<UUID, Int>): List<UUID> {
        val accepted = deterministic.filter { it in acceptedRanks }.sortedBy { acceptedRanks.getValue(it) }
        var next = 0
        return deterministic.map { if (it in acceptedRanks) accepted[next++] else it }
    }
}

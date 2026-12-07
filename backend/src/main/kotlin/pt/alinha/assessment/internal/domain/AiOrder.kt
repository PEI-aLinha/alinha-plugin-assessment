package pt.alinha.assessment.internal.domain

import java.util.UUID

object AiOrder {
    fun apply(deterministic: List<UUID>, acceptedRanks: Map<UUID, Int>): List<UUID> {
        val accepted = deterministic.filter { it in acceptedRanks }.sortedBy { acceptedRanks.getValue(it) }
        var next = 0
        return deterministic.map { if (it in acceptedRanks) accepted[next++] else it }
    }
}

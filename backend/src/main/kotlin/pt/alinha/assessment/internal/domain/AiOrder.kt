package pt.alinha.assessment.internal.domain

import java.util.UUID

object AiOrder {
    fun apply(deterministic: List<UUID>, acceptedRanks: Map<UUID, Int>): List<UUID> = deterministic
}

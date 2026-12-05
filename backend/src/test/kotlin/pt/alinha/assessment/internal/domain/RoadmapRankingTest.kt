package pt.alinha.assessment.internal.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import pt.alinha.riskassets.api.LinkedRisk
import pt.alinha.riskassets.api.RiskLevel
import java.util.UUID

class RoadmapRankingTest {
    private val a = RankableAction(UUID.fromString("00000000-0000-0000-0000-00000000000a"), "CTRL-A", 0)
    private val b = RankableAction(UUID.fromString("00000000-0000-0000-0000-00000000000b"), "CTRL-B", 1)
    private val c = RankableAction(UUID.fromString("00000000-0000-0000-0000-00000000000c"), null, 2)

    private fun risk(level: RiskLevel) = LinkedRisk(UUID.randomUUID(), level, "Risco", null)

    private fun order(byAction: Map<UUID, List<LinkedRisk>> = emptyMap(), byControl: Map<String, RiskLevel> = emptyMap()) =
        RoadmapRanking.rank(listOf(c, a, b), byAction, byControl).map { it.id }

    @Test
    fun `without risks the planned order stays`() {
        val ranked = RoadmapRanking.rank(listOf(c, a, b), emptyMap(), emptyMap())
        assertThat(ranked.map { it.id }).containsExactly(a.id, b.id, c.id)
        assertThat(ranked.map { it.baseRank to it.rank }).containsExactly(1 to 1, 2 to 2, 3 to 3)
    }

    @Test
    fun `an action linked to a high risk goes first and keeps its base rank`() {
        val ranked = RoadmapRanking.rank(listOf(a, b, c), mapOf(c.id to listOf(risk(RiskLevel.HIGH))), emptyMap())
        assertThat(ranked.map { it.id }).containsExactly(c.id, a.id, b.id)
        assertThat(ranked.first().baseRank).isEqualTo(3)
        assertThat(ranked.first().linkedRisks).hasSize(1)
    }

    @Test
    fun `a higher risk outweighs a lower one, equal risks keep the planned order`() {
        assertThat(order(mapOf(b.id to listOf(risk(RiskLevel.LOW)), c.id to listOf(risk(RiskLevel.MEDIUM)))))
            .containsExactly(c.id, b.id, a.id)
        assertThat(order(mapOf(b.id to listOf(risk(RiskLevel.HIGH)), a.id to listOf(risk(RiskLevel.HIGH)))))
            .containsExactly(a.id, b.id, c.id)
    }

    @Test
    fun `the highest of several risks counts`() {
        assertThat(order(mapOf(c.id to listOf(risk(RiskLevel.LOW), risk(RiskLevel.HIGH)), a.id to listOf(risk(RiskLevel.MEDIUM)))))
            .containsExactly(c.id, a.id, b.id)
    }

    @Test
    fun `a risk on the control of an older roadmap's action also raises the action`() {
        assertThat(order(byControl = mapOf("CTRL-B" to RiskLevel.HIGH))).containsExactly(b.id, a.id, c.id)
    }

    @Test
    fun `the same input always gives the same order`() {
        val links = mapOf(b.id to listOf(risk(RiskLevel.MEDIUM)), c.id to listOf(risk(RiskLevel.MEDIUM)))
        assertThat((1..5).map { order(links) }.toSet()).hasSize(1)
    }
}

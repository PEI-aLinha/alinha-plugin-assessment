package pt.alinha.assessment.internal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import pt.alinha.assessment.api.RoadmapDeadlines
import pt.alinha.assessment.internal.domain.ActionOwner
import pt.alinha.assessment.internal.domain.ActionPriority
import pt.alinha.assessment.internal.persistence.RoadmapActionEntity
import java.time.LocalDate
import java.util.UUID

private val TODAY: LocalDate = LocalDate.of(2026, 12, 12)

class RoadmapDeadlinesRuleTest {
    private fun action(planned: LocalDate?, chosen: LocalDate? = null, assignee: String? = null, id: UUID = UUID.randomUUID()) =
        RoadmapActionEntity(id, UUID.randomUUID(), 1, "C", "t", ActionPriority.HIGH, ActionOwner.entries.first(), planned, "[]", "[]")
            .also {
                it.clientDueOn = chosen
                it.assigneeId = assignee
            }

    @Test
    fun `no open action with a date means no deadlines`() {
        assertThat(deadlinesOf(emptyList(), TODAY)).isEqualTo(RoadmapDeadlines.NONE)
        assertThat(deadlinesOf(listOf(action(null)), TODAY)).isEqualTo(RoadmapDeadlines.NONE)
    }

    @Test
    fun `the date the organization chose replaces the planned one`() {
        val moved = action(planned = TODAY.minusDays(5), chosen = TODAY.plusDays(5), assignee = "sub-a")

        assertThat(deadlinesOf(listOf(moved), TODAY))
            .isEqualTo(RoadmapDeadlines(overdueActions = 0, nextDueOn = TODAY.plusDays(5), assigneeId = "sub-a"))
    }

    @Test
    fun `today is not late, yesterday is`() {
        val list = listOf(action(TODAY), action(TODAY.minusDays(1)))

        assertThat(deadlinesOf(list, TODAY).overdueActions).isEqualTo(1)
    }

    @Test
    fun `the earliest date gives the owner, and an unowned one has none`() {
        val list = listOf(action(TODAY.minusDays(10)), action(TODAY.minusDays(2), assignee = "sub-b"), action(TODAY.plusDays(3), assignee = "sub-c"))

        assertThat(deadlinesOf(list, TODAY))
            .isEqualTo(RoadmapDeadlines(overdueActions = 2, nextDueOn = TODAY.minusDays(10), assigneeId = null))
    }

    @Test
    fun `two actions of the same date are settled by id, whatever order they come in`() {
        val low = action(TODAY, assignee = "sub-low", id = UUID.fromString("00000000-0000-4000-8000-000000000001"))
        val high = action(TODAY, assignee = "sub-high", id = UUID.fromString("00000000-0000-4000-8000-000000000002"))

        assertThat(deadlinesOf(listOf(high, low), TODAY).assigneeId).isEqualTo("sub-low")
        assertThat(deadlinesOf(listOf(low, high), TODAY).assigneeId).isEqualTo("sub-low")
    }
}

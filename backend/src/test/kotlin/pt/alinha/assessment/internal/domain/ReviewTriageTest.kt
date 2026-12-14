package pt.alinha.assessment.internal.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import pt.alinha.core.compliance.Answer
import pt.alinha.core.compliance.ControlStatus
import java.time.LocalDate

class ReviewTriageTest {
    private val today = LocalDate.of(2027, 1, 15)

    private fun question(id: String, answer: Answer?, conflict: Boolean = false) =
        TriageQuestion(id, "C-$id", "Pergunta $id?", answer, conflict)

    private fun action(
        id: String,
        priority: ActionPriority = ActionPriority.MEDIUM,
        dueOn: LocalDate? = today.plusDays(30),
        rank: Int = 0,
        status: ActionStatus = ActionStatus.TODO,
        controlStatus: ControlStatus? = ControlStatus.GAP,
    ) = TriageAction(id, "C-$id", "Ação $id", priority, dueOn, status, rank, controlStatus)

    @Test
    fun `an unanswered question and a yes contradicted by a provider block, an unknown answer is to look at`() {
        val triage = ReviewTriage.assessment(
            listOf(
                question("1", null), question("2", Answer.YES, conflict = true), question("3", Answer.UNKNOWN),
                question("4", Answer.YES), question("5", Answer.NO),
            ),
        )

        assertThat(triage.counts).isEqualTo(TriageCounts(blocking = 2, attention = 1, ok = 2))
        assertThat(triage.blocking.map { it.code to it.subjectId }).containsExactly("unanswered" to "1", "conflict" to "2")
        assertThat(triage.attention.map { it.code }).containsExactly("unknown")
    }

    @Test
    fun `only a yes can conflict, so a no that a provider contradicts is not a finding`() {
        val triage = ReviewTriage.assessment(listOf(question("1", Answer.NO, conflict = false)))

        assertThat(triage.counts).isEqualTo(TriageCounts(0, 0, 1))
    }

    @Test
    fun `findings are capped per list but the counts are complete`() {
        val triage = ReviewTriage.assessment((1..40).map { question("$it", null) } + (1..30).map { question("u$it", Answer.UNKNOWN) })

        assertThat(triage.blocking).hasSize(ReviewTriage.MAX_FINDINGS)
        assertThat(triage.attention).hasSize(ReviewTriage.MAX_FINDINGS)
        assertThat(triage.counts).isEqualTo(TriageCounts(40, 30, 0))
    }

    @Test
    fun `an empty review has nothing to say`() {
        assertThat(ReviewTriage.assessment(emptyList()).counts).isEqualTo(TriageCounts(0, 0, 0))
        assertThat(ReviewTriage.roadmap(emptyList(), today).blocking).isEmpty()
    }

    @Test
    fun `an overdue action blocks, one with no date, one already compliant and a high priority ranked low are to look at`() {
        val triage = ReviewTriage.roadmap(
            listOf(
                action("low-first", ActionPriority.LOW, rank = 0),
                action("high-late", ActionPriority.HIGH, rank = 1),
                action("late", dueOn = today.minusDays(1), rank = 2),
                action("open", dueOn = null, rank = 3),
                action("fine", rank = 4, controlStatus = ControlStatus.COMPLIANT),
                action("ok", rank = 5),
            ),
            today,
        )

        assertThat(triage.blocking.map { it.code to it.subjectId }).containsExactly("overdue" to "late")
        assertThat(triage.attention.map { it.code to it.subjectId })
            .containsExactlyInAnyOrder("ranked-low" to "high-late", "no-due-date" to "open", "already-compliant" to "fine")
        assertThat(triage.counts).isEqualTo(TriageCounts(blocking = 1, attention = 3, ok = 2))
    }

    @Test
    fun `an action with two findings counts once, at its worst, and a finished action is never listed`() {
        val triage = ReviewTriage.roadmap(
            listOf(
                action("both", dueOn = today.minusDays(3), controlStatus = ControlStatus.COMPLIANT),
                action("done", dueOn = today.minusDays(30), status = ActionStatus.DONE, rank = 1),
            ),
            today,
        )

        assertThat(triage.counts).isEqualTo(TriageCounts(blocking = 1, attention = 0, ok = 1))
        assertThat(triage.blocking.map { it.code }).containsExactly("overdue")
        assertThat(triage.attention.map { it.code }).containsExactly("already-compliant")
    }

    @Test
    fun `a high priority action first is not ranked low`() {
        val triage = ReviewTriage.roadmap(listOf(action("h", ActionPriority.HIGH, rank = 0), action("l", ActionPriority.LOW, rank = 1)), today)

        assertThat(triage.counts).isEqualTo(TriageCounts(0, 0, 2))
    }
}

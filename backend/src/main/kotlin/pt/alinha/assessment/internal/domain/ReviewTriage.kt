package pt.alinha.assessment.internal.domain

import pt.alinha.core.compliance.Answer
import pt.alinha.core.compliance.ControlStatus
import java.time.LocalDate

/** What the consultant should look at before deciding. There is no verdict: whether to validate or return is theirs (RNF12). */
data class TriageFinding(
    /** Why it is listed: `unanswered`, `unknown`, `conflict`, `no-due-date`, `overdue`, `ranked-low`, `already-compliant`. */
    val code: String,
    /** The question or action id. */
    val subjectId: String,
    val controlId: String?,
    /** The question's text or the action's title, as stored. */
    val title: String,
)

data class TriageCounts(val blocking: Int, val attention: Int, val ok: Int)

/** [counts] are of the items looked at (questions or actions); the lists hold at most [ReviewTriage.MAX_FINDINGS] findings each. */
data class Triage(val counts: TriageCounts, val blocking: List<TriageFinding>, val attention: List<TriageFinding>)

/**
 * One question of the assessment under review, with what the providers say about it. Every question of the
 * questionnaire is required at the assessment's level (it only holds the controls up to it), so an unanswered one blocks.
 */
data class TriageQuestion(
    val id: String,
    val controlId: String,
    val text: String,
    val answer: Answer?,
    /** The answer is "yes" and a provider's standing result says otherwise (`verificationOf().conflict`). */
    val conflict: Boolean,
)

/** One action of the roadmap under review. [rank] is the position the roadmap shows it in (lower is first). */
data class TriageAction(
    val id: String,
    val controlId: String?,
    val title: String,
    val priority: ActionPriority,
    val dueOn: LocalDate?,
    val status: ActionStatus,
    val rank: Int,
    /** The control's status today (live state, else the stored result); null for a proposal or an unknown control. */
    val controlStatus: ControlStatus?,
)

/**
 * A deterministic first look at what a consultant reviews, to put the items worth attention first. Read-only and rule
 * based: no model, no verdict and no "ready" flag, and it never proposes validating or returning (RNF05, RNF12).
 */
object ReviewTriage {
    const val MAX_FINDINGS = 25

    private enum class Severity { BLOCKING, ATTENTION }

    private data class Found(val severity: Severity, val finding: TriageFinding)

    fun assessment(questions: List<TriageQuestion>): Triage = summarise(
        questions.map { q ->
            val finding = { code: String -> TriageFinding(code, q.id, q.controlId, q.text) }
            listOfNotNull(
                when {
                    q.answer == null -> Found(Severity.BLOCKING, finding("unanswered"))
                    q.conflict -> Found(Severity.BLOCKING, finding("conflict"))
                    q.answer == Answer.UNKNOWN -> Found(Severity.ATTENTION, finding("unknown"))
                    else -> null
                },
            )
        },
    )

    fun roadmap(actions: List<TriageAction>, today: LocalDate): Triage = summarise(
        actions.map { a ->
            if (a.status == ActionStatus.DONE) return@map emptyList()
            val finding = { code: String -> TriageFinding(code, a.id, a.controlId, a.title) }
            listOfNotNull(
                Found(Severity.BLOCKING, finding("overdue")).takeIf { a.dueOn != null && a.dueOn.isBefore(today) },
                Found(Severity.ATTENTION, finding("no-due-date")).takeIf { a.dueOn == null },
                Found(Severity.ATTENTION, finding("ranked-low")).takeIf { isRankedBelowLessUrgent(a, actions) },
                Found(Severity.ATTENTION, finding("already-compliant")).takeIf { a.controlStatus == ControlStatus.COMPLIANT },
            )
        },
    )

    /** A high-priority action (the engine's order) with a less urgent one before it. */
    private fun isRankedBelowLessUrgent(action: TriageAction, all: List<TriageAction>): Boolean =
        action.priority == ActionPriority.HIGH &&
            all.any { it.status != ActionStatus.DONE && it.rank < action.rank && it.priority.days > action.priority.days }

    /** An item counts once, at its worst severity; an item with no finding is ok. */
    private fun summarise(perItem: List<List<Found>>): Triage {
        val all = perItem.flatten()
        val blocking = all.filter { it.severity == Severity.BLOCKING }.map { it.finding }
        val attention = all.filter { it.severity == Severity.ATTENTION }.map { it.finding }
        val blockingItems = perItem.count { found -> found.any { it.severity == Severity.BLOCKING } }
        val attentionItems = perItem.count { found -> found.isNotEmpty() && found.none { it.severity == Severity.BLOCKING } }
        return Triage(
            TriageCounts(blockingItems, attentionItems, perItem.count { it.isEmpty() }),
            blocking.take(MAX_FINDINGS),
            attention.take(MAX_FINDINGS),
        )
    }
}

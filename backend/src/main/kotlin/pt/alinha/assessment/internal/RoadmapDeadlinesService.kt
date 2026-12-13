package pt.alinha.assessment.internal

import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import pt.alinha.assessment.api.AssessmentApi
import pt.alinha.assessment.api.RoadmapActionSummary
import pt.alinha.assessment.api.RoadmapDeadlines
import pt.alinha.assessment.internal.domain.ActionStatus
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.persistence.RoadmapActionEntity
import pt.alinha.assessment.internal.persistence.RoadmapActionRepository
import java.time.LocalDate
import java.time.ZoneId

private val LISBON_ZONE: ZoneId = ZoneId.of("Europe/Lisbon")

/**
 * [AssessmentApi] over the current roadmaps ([CurrentRoadmaps]) and their actions, JPA only: the deadlines of the
 * validated ones and the actions per control. Each read runs in its own read-only transaction, so a caller that is
 * already in one (the portfolio reads each client in a read-only transaction) is not marked rollback-only if this
 * fails: it can carry on without the figures.
 */
@Service
class RoadmapDeadlinesService(
    private val current: CurrentRoadmaps,
    private val actions: RoadmapActionRepository,
    transactions: PlatformTransactionManager,
) : AssessmentApi {
    private val reading = TransactionTemplate(transactions).apply {
        isReadOnly = true
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    override fun roadmapDeadlines(): RoadmapDeadlines = roadmapDeadlines(LocalDate.now(LISBON_ZONE))

    internal fun roadmapDeadlines(today: LocalDate): RoadmapDeadlines {
        val open = checkNotNull(
            reading.execute {
                current.all()
                    .filter { it.assessment.status == AssessmentStatus.VALIDATED }
                    .flatMap { actions.findAllByRoadmapIdOrderByPosition(it.roadmap.id) }
                    .filter { it.status != ActionStatus.DONE }
            },
        )
        return deadlinesOf(open, today)
    }

    override fun roadmapActions(framework: String): List<RoadmapActionSummary> =
        checkNotNull(
            reading.execute {
                current.of(framework)
                    ?.let { actions.findAllByRoadmapIdOrderByPosition(it.roadmap.id) }
                    .orEmpty()
                    .mapNotNull { action ->
                        action.controlId?.let {
                            RoadmapActionSummary(action.id, it, action.title, action.status.wire, action.dueDate())
                        }
                    }
            },
        )
}

/** The date that holds: the organization's choice over the planned one. */
private fun RoadmapActionEntity.dueDate(): LocalDate? = clientDueOn ?: dueOn

/**
 * Pure, so the rule is tested without a database. [open] are the actions not done. The most urgent action is the one
 * with the earliest date; ties go to the lowest id, so the answer never changes between two reads of the same data.
 */
internal fun deadlinesOf(open: List<RoadmapActionEntity>, today: LocalDate): RoadmapDeadlines {
    val dated = open.filter { it.dueDate() != null }
    val urgent = dated.minWithOrNull(compareBy<RoadmapActionEntity>({ it.dueDate() }, { it.id.toString() }))
        ?: return RoadmapDeadlines.NONE
    return RoadmapDeadlines(
        overdueActions = dated.count { it.dueDate()!!.isBefore(today) },
        nextDueOn = urgent.dueDate(),
        assigneeId = urgent.assigneeId,
    )
}

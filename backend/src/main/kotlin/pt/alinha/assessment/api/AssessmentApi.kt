package pt.alinha.assessment.api

import java.time.LocalDate
import java.util.UUID

/**
 * This plugin's «api» contract: the ONLY synchronous way for other plugins
 * to ask it for data. Everything under pt.alinha.assessment.internal is private.
 *
 * Every method reads the current tenant ([pt.alinha.core.tenant.TenantContext]; use `runAs` outside a request), so no
 * caller can read another organization's data (RNF03). No method checks a permission: it is for server code only, and
 * a caller that returns any of it to a user must require its own permission first.
 */
interface AssessmentApi {

    /**
     * The deadlines of the organization's validated roadmaps (the current roadmap of each framework): what the
     * consultant's work queue needs to say who has a late action and since when. Nothing before the consultant
     * validated the roadmap reaches the caller, as for the client (RNF12, RF22).
     */
    fun roadmapDeadlines(): RoadmapDeadlines

    /**
     * The actions of the organization's current roadmap of [framework] (the newest roadmap of that framework's assessments),
     * validated or still in draft: the caller is the consultant's traceability view and must require its own
     * permission. In roadmap order. Proposed actions, which belong to no control, are left out. Empty when the
     * framework has no roadmap.
     *
     * The default body (empty) exists only for compatibility with implementations and test fakes written before this
     * method; this plugin's implementation overrides it.
     */
    fun roadmapActions(framework: String): List<RoadmapActionSummary> = emptyList()
}

/**
 * One roadmap action of a control. [status] is the contract's wire value (`todo`, `in-progress`, `done`); [dueDate] is
 * the date the organization chose, else the planned one.
 */
data class RoadmapActionSummary(
    val id: UUID,
    val controlId: String,
    val title: String,
    val status: String,
    val dueDate: LocalDate?,
)

/**
 * [overdueActions]: actions not done whose date (the one the organization chose, else the planned one) is before today
 * (Europe/Lisbon). [nextDueOn]: the earliest date among the actions not done that have one, late ones included, and
 * [assigneeId] (a token `sub`) the person holding that most urgent action; null when it has none, and both null when
 * no open action has a date. Ids and dates only.
 */
data class RoadmapDeadlines(
    val overdueActions: Int,
    val nextDueOn: LocalDate?,
    val assigneeId: String?,
) {
    companion object {
        val NONE = RoadmapDeadlines(overdueActions = 0, nextDueOn = null, assigneeId = null)
    }
}

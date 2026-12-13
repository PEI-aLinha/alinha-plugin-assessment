package pt.alinha.assessment.internal.web

import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import pt.alinha.assessment.internal.ActionProgressRequest
import pt.alinha.assessment.internal.AssigneeView
import pt.alinha.assessment.internal.RoadmapActionProposal
import pt.alinha.assessment.internal.RoadmapProgressService
import pt.alinha.assessment.internal.RoadmapActionView
import pt.alinha.assessment.internal.RoadmapReader
import pt.alinha.assessment.internal.RoadmapSummaryView
import pt.alinha.assessment.internal.RoadmapView
import pt.alinha.core.access.RequiresPermission
import java.util.UUID

/** Body of `PUT /roadmap/actions/{id}/assignment`; no [dueDate] keeps the date already chosen. */
data class ActionAssignmentRequest(val assigneeId: String? = null, val dueDate: java.time.LocalDate? = null)

/** Body of `PUT /roadmap/actions/{id}/status`. */
data class ActionStatusRequest(val status: String? = null)

/** Body of the reminder's answer. */
data class ReminderSent(val result: String = "sent")

/**
 * The current remediation roadmap of each framework, ranked by the risk register (risk-assets#6). Without
 * `framework`, the default one: NIS2/QNRCS when the organization has it, else its newest roadmap.
 */
@RestController
@RequestMapping("/api/assessment")
class RoadmapController(private val roadmap: RoadmapReader, private val progress: RoadmapProgressService) {

    @RequiresPermission("roadmap", "read")
    @GetMapping("/roadmap")
    fun current(@RequestParam(required = false) framework: String?): RoadmapView = roadmap.current(framework)

    /** Which frameworks have a roadmap, so a page can offer one tab per framework. */
    @RequiresPermission("roadmap", "read")
    @GetMapping("/roadmaps")
    fun all(): List<RoadmapSummaryView> = roadmap.summaries()

    @RequiresPermission("roadmap", "edit")
    @PostMapping("/roadmap/actions")
    @ResponseStatus(HttpStatus.CREATED)
    fun propose(@RequestBody body: RoadmapActionProposal): RoadmapActionView =
        roadmap.propose(body.title, body.framework)

    /** Who an action can be given to: the organization's Designated Officer and analysts. */
    @RequiresPermission("roadmap", "assign")
    @GetMapping("/roadmap/assignees")
    fun assignees(): List<AssigneeView> = progress.assignees()

    /** The consultant gives an action of the validated plan to a person of the client (item 15). */
    @RequiresPermission("roadmap", "assign")
    @PutMapping("/roadmap/actions/{actionId}/assignment")
    fun assign(@PathVariable("actionId") actionId: UUID, @RequestBody body: ActionAssignmentRequest): RoadmapActionView =
        progress.assign(actionId, body.assigneeId, body.dueDate)

    /** The consultant reminds the person who has the action; at most once a day. */
    @RequiresPermission("roadmap", "assign")
    @PostMapping("/roadmap/actions/{actionId}/remind")
    fun remind(@PathVariable("actionId") actionId: UUID): ReminderSent {
        progress.remind(actionId)
        return ReminderSent()
    }

    /** The client follows up an action of a validated plan: its state, who does it and until when. */
    @RequiresPermission("roadmap", "progress")
    @PutMapping("/roadmap/actions/{actionId}/progress")
    fun progress(@PathVariable("actionId") actionId: UUID, @RequestBody body: ActionProgressRequest): RoadmapActionView =
        progress.update(actionId, body)

    /** Only the state of an action; who does it and until when stay (what the assistant's card sends). */
    @RequiresPermission("roadmap", "progress")
    @PutMapping("/roadmap/actions/{actionId}/status")
    fun status(@PathVariable("actionId") actionId: UUID, @RequestBody body: ActionStatusRequest): RoadmapActionView =
        progress.setStatus(actionId, body.status)
}

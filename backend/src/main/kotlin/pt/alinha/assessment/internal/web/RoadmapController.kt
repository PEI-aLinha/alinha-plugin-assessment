package pt.alinha.assessment.internal.web

import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import pt.alinha.assessment.internal.RoadmapActionProposal
import pt.alinha.assessment.internal.RoadmapActionView
import pt.alinha.assessment.internal.RoadmapReader
import pt.alinha.assessment.internal.RoadmapSummaryView
import pt.alinha.assessment.internal.RoadmapView
import pt.alinha.core.access.RequiresPermission

/**
 * The current remediation roadmap of each framework, ranked by the risk register (risk-assets#6). Without
 * `framework`, the default one: NIS2/QNRCS when the organization has it, else its newest roadmap.
 */
@RestController
@RequestMapping("/api/assessment")
class RoadmapController(private val roadmap: RoadmapReader) {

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
}

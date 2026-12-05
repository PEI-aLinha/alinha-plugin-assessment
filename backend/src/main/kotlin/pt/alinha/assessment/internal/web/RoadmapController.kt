package pt.alinha.assessment.internal.web

import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import pt.alinha.assessment.internal.RoadmapActionProposal
import pt.alinha.assessment.internal.RoadmapActionView
import pt.alinha.assessment.internal.RoadmapReader
import pt.alinha.assessment.internal.RoadmapView
import pt.alinha.core.access.RequiresPermission

/** The current remediation roadmap, ranked by the risk register (risk-assets#6). */
@RestController
@RequestMapping("/api/assessment/roadmap")
class RoadmapController(private val roadmap: RoadmapReader) {

    @RequiresPermission("roadmap", "read")
    @GetMapping
    fun current(): RoadmapView = roadmap.current()

    @RequiresPermission("roadmap", "edit")
    @PostMapping("/actions")
    @ResponseStatus(HttpStatus.CREATED)
    fun propose(@RequestBody body: RoadmapActionProposal): RoadmapActionView = roadmap.propose(body.title)
}

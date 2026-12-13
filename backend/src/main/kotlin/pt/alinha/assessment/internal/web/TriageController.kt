package pt.alinha.assessment.internal.web

import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import pt.alinha.assessment.internal.AssessmentTriageView
import pt.alinha.assessment.internal.ReviewTriageService
import pt.alinha.assessment.internal.RoadmapNotFoundException
import pt.alinha.assessment.internal.RoadmapTriageView
import pt.alinha.core.access.RequiresPermission
import java.util.UUID

/**
 * The consultant's read-only first look at what they review (RNF12): findings, never a verdict. The decision to validate
 * or return stays with the endpoints that do it.
 */
@RestController
@RequestMapping("/api/assessment")
class TriageController(private val triage: ReviewTriageService) {
    @RequiresPermission("assessment", "review")
    @GetMapping("/assessments/{assessmentId}/triage")
    fun assessment(@PathVariable("assessmentId") assessmentId: UUID): AssessmentTriageView = triage.assessment(assessmentId)

    @RequiresPermission("roadmap", "edit")
    @GetMapping("/roadmap/triage")
    fun roadmap(@RequestParam(required = false) framework: String?): RoadmapTriageView = triage.roadmap(framework) ?: throw RoadmapNotFoundException()
}

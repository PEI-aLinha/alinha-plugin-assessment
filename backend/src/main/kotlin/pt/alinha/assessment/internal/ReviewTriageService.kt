package pt.alinha.assessment.internal

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.domain.ActionPriority
import pt.alinha.assessment.internal.domain.ActionStatus
import pt.alinha.assessment.internal.domain.ReviewTriage
import pt.alinha.assessment.internal.domain.Triage
import pt.alinha.assessment.internal.domain.TriageAction
import pt.alinha.assessment.internal.domain.TriageQuestion
import pt.alinha.assessment.internal.persistence.AnswerRepository
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.ControlStateRepository
import pt.alinha.assessment.internal.persistence.ResultRepository
import pt.alinha.assessment.internal.persistence.StoredControl
import pt.alinha.core.compliance.ControlStatus
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

private val LISBON: ZoneId = ZoneId.of("Europe/Lisbon")

/** `AssessmentTriage` in the contract: what is worth the consultant's attention in an assessment under review. */
data class AssessmentTriageView(val assessmentId: UUID, val triage: Triage)

/** `RoadmapTriage` in the contract. */
data class RoadmapTriageView(val roadmapId: UUID, val assessmentId: UUID, val framework: String, val triage: Triage)

/**
 * The consultant's deterministic first look at an assessment or a roadmap ([ReviewTriage]). It reads what the review
 * pages read and writes nothing, so it is not audited; the tenant comes from the repositories (TenantOwnedEntity).
 * Whether to validate or return stays the consultant's decision (RNF12).
 */
@Service
class ReviewTriageService(
    private val assessments: AssessmentService,
    private val assessmentRows: AssessmentRepository,
    private val answers: AnswerRepository,
    private val currentEvidence: CurrentEvidence,
    private val roadmaps: RoadmapReader,
    private val controlStates: ControlStateRepository,
    private val results: ResultRepository,
    private val json: JsonMapper,
) {
    @Transactional(readOnly = true)
    fun assessment(id: UUID): AssessmentTriageView {
        val assessment = assessmentRows.findOneById(id) ?: throw AssessmentNotFoundException()
        val questionnaire = assessments.questionnaire(assessment)
        val saved = answers.findAllByAssessmentId(id).associate { it.questionId to it.value }
        val evidence = currentEvidence.rows(questionnaire.controls.map { it.id }).groupBy { it.controlId }
        val questions = questionnaire.controls.flatMap { control ->
            control.questions.map { question ->
                val answer = saved[question.id]
                TriageQuestion(
                    id = question.id,
                    controlId = control.id,
                    text = question.text,
                    answer = answer,
                    conflict = verificationOf(evidence[control.id], answer)?.conflict == true,
                )
            }
        }
        return AssessmentTriageView(id, ReviewTriage.assessment(questions))
    }

    /** The current roadmap of [framework] (the default without one), for whoever edits it: before validation too. Null when there is none. */
    @Transactional(readOnly = true)
    fun roadmap(framework: String?): RoadmapTriageView? {
        val roadmap = roadmaps.visibleTo(reviewer = true, framework = framework) ?: return null
        val statuses = controlStatuses(roadmap.assessmentId)
        val actions = roadmap.actions.map {
            TriageAction(
                id = it.id.toString(),
                controlId = it.controlId,
                title = it.title,
                priority = ActionPriority.valueOf(it.priority.uppercase()),
                dueOn = it.dueOn,
                status = ActionStatus.of(it.status) ?: ActionStatus.TODO,
                rank = it.rank,
                controlStatus = it.controlId?.let(statuses::get),
            )
        }
        val today = LocalDate.now(LISBON)
        return RoadmapTriageView(roadmap.id, roadmap.assessmentId, roadmap.framework, ReviewTriage.roadmap(actions, today))
    }

    /** Today's state of each control: the live state where there is one, else what the engine stored on submit. */
    private fun controlStatuses(assessmentId: UUID): Map<String, ControlStatus> {
        val stored = results.findOneByAssessmentId(assessmentId)
            ?.let { json.readValue(it.controls, Array<StoredControl>::class.java).associate { c -> c.controlId to ControlStatus.valueOf(c.status) } }
            .orEmpty()
        val live = controlStates.findAllByAssessmentId(assessmentId).associate { it.controlId to it.status }
        return stored + live
    }
}

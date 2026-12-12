package pt.alinha.assessment.internal

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.persistence.AnswerRepository
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.ProviderEvidenceRepository
import pt.alinha.core.compliance.Answer
import pt.alinha.organization.api.TaskApi
import pt.alinha.organization.api.TaskStatus
import java.util.UUID

/**
 * How a question delegated to a member is a task of the organization plugin (TaskApi): type [TYPE], reference
 * `<assessmentId>/<questionId>` (e.g. `0b9f…-…/GV.OC-01-Q1`). Delegation itself (assessment#4) must create the tasks
 * with exactly this type and reference, or the assignee cannot open the question.
 */
internal object QuestionTask {
    const val TYPE = "assessment-question"

    fun reference(assessmentId: UUID, questionId: String) = "$assessmentId/$questionId"
}

/**
 * The analyst's way into an assessment (assessment#37): only the questions delegated to them, each one checked
 * against an open task assigned to the caller in the current organization. The assessment itself is read and
 * written through the same repositories and rules as [AssessmentService], so tenant filtering, the draft-only rule
 * and the audit trail (RNF04) are the same.
 *
 * The delegation is checked when the request arrives and again once the answer holds the assessment's row lock, so an
 * answer that waited behind another one is refused if its task was closed or reassigned meanwhile. The task lives in
 * the organization plugin and is not locked, so a change committed after that second check, while the answer's own
 * transaction finishes, is not seen; the audit trail shows such an answer.
 *
 * Accepted for now: the task is looked up among all the organization's question tasks, since TaskApi has no lookup
 * by reference or assignee (a cross-repo follow-up in the organization plugin).
 */
@Service
class AssignedQuestionService(
    private val assessments: AssessmentService,
    private val assessmentRepository: AssessmentRepository,
    private val answers: AnswerRepository,
    private val tasks: TaskApi,
    private val evidence: ProviderEvidenceRepository,
) {

    /**
     * The question delegated to [assignee] (the token's `sub`), with its control, saved answer and what the providers
     * say about the control (as#10): the analyst answering it sees a contradiction as the Designated Officer does.
     */
    @Transactional(readOnly = true)
    fun question(assessmentId: UUID, questionId: String, assignee: String): AssignedQuestion {
        requireDelegated(assessmentId, questionId, assignee)
        val assessment = assessmentRepository.findOneById(assessmentId) ?: throw AssessmentNotFoundException()
        val questionnaire = assessments.questionnaire(assessment)
        val question = questionnaire.question(questionId) ?: throw QuestionNotInAssessmentException(questionId)
        val control = questionnaire.controls.first { control -> control.questions.any { it.id == questionId } }
        return AssignedQuestion(
            assessmentId = assessment.id,
            framework = assessment.framework,
            catalogueTitle = questionnaire.catalogue.title,
            status = assessment.status.apiValue(),
            control = AssignedControl(control.id, control.title, control.technical),
            question = question.toView(
                answers.findOneByAssessmentIdAndQuestionId(assessmentId, questionId),
                evidence.findAllByControlIdIn(listOf(control.id)),
            ),
        )
    }

    /**
     * Saves the answer to a question delegated to [assignee], exactly like [AssessmentService.saveAnswer], including
     * the [seenVersion] check. The response therefore carries the assessment's progress (counts only).
     */
    @Transactional
    fun answer(assessmentId: UUID, questionId: String, answer: Answer, seenVersion: Int?, assignee: String): SavedAnswer {
        requireDelegated(assessmentId, questionId, assignee)
        return assessments.saveAnswer(assessmentId, questionId, answer, seenVersion, answeredBy = assignee) {
            requireDelegated(assessmentId, questionId, assignee)
        }
    }

    /**
     * The questions with an open task assigned to [assignee] in the current organization, as (assessment id, question
     * id): the same test as [requireDelegated], for the assistant's list (ADR 0023). A task whose reference is not
     * `<assessmentId>/<questionId>` is skipped.
     */
    @Transactional(readOnly = true)
    fun delegatedTo(assignee: String): List<Pair<UUID, String>> =
        tasks.tasks(QuestionTask.TYPE)
            .filter { it.assigneeId == assignee && it.status == TaskStatus.OPEN }
            .mapNotNull { parseReference(it.reference) }
            .distinct()

    private fun parseReference(reference: String): Pair<UUID, String>? {
        val assessmentId = runCatching { UUID.fromString(reference.substringBefore('/')) }.getOrNull() ?: return null
        val questionId = reference.substringAfter('/', "").takeIf { it.isNotEmpty() } ?: return null
        return assessmentId to questionId
    }

    private fun requireDelegated(assessmentId: UUID, questionId: String, assignee: String) {
        val reference = QuestionTask.reference(assessmentId, questionId)
        val delegated = tasks.tasks(QuestionTask.TYPE).any {
            it.reference == reference && it.assigneeId == assignee && it.status == TaskStatus.OPEN
        }
        if (!delegated) throw QuestionNotAssignedException(questionId)
    }
}

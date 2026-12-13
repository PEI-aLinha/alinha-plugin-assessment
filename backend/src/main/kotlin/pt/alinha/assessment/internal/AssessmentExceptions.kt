package pt.alinha.assessment.internal

import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.core.compliance.Answer
import java.util.UUID
import java.time.Instant

/** The applicability rules say this framework does not apply to the organization. */
class FrameworkNotInScopeException(
    val framework: String,
) : RuntimeException("Framework $framework does not apply to this organization")

/** The organization has not answered the scope questions (organization plugin) yet: nothing to cut the questions to. */
class ScopeNotAnsweredException : RuntimeException("The organization has not answered the scope questions yet")

/** The framework id does not follow the catalogue folder pattern (e.g. `nis2-qnrcs`). */
class InvalidFrameworkException(
    val framework: String,
) : RuntimeException("Framework id is not valid: $framework")

/** No catalogue has been published for this framework yet. */
class CatalogueNotFoundException(
    val framework: String,
) : RuntimeException("No catalogue for framework $framework")

/** The organization already has an assessment of this framework that is not validated. */
class AssessmentAlreadyOpenException(
    val existingId: UUID,
) : RuntimeException("Assessment $existingId of this framework is still open")

/** No such assessment in the current organization (also for another organization's id). */
class AssessmentNotFoundException : RuntimeException("Assessment not found")

/** The question exists in some catalogue but not in this assessment (above its level, or another framework). */
class QuestionNotInAssessmentException(
    val questionId: String,
) : RuntimeException("Question $questionId is not part of this assessment")

/**
 * The caller has no open `assessment-question` task for this question (assessment#37). Also for a question of another
 * organization or one that does not exist, so an analyst learns nothing about the rest of the assessment.
 */
class QuestionNotAssignedException(
    val questionId: String,
) : RuntimeException("Question $questionId is not delegated to the caller")

/**
 * A question can be delegated only to an analyst of the current organization (as#4): not the Designated Officer, a
 * consultant, someone of another organization or an unknown `sub`.
 */
class AssigneeNotAnalystException : RuntimeException("The assignee is not an analyst of this organization")

/** A valid answer value that this question does not offer (e.g. `unknown` on a yes/no question). */
class AnswerNotOfferedException(
    val questionId: String,
    val answer: Answer,
) : RuntimeException("Question $questionId does not offer $answer")

/**
 * The answer changed since the version the client saw (another tab or person saved it first, as#38). Carries the
 * answer the server has, so the client can show it.
 */
class AnswerChangedException(
    val questionId: String,
    val answer: Answer,
    val answeredAt: Instant,
    val version: Int,
) : RuntimeException("Answer to $questionId changed: now at version $version")

/** Answers change only while the assessment is a draft. */
class AssessmentNotEditableException(
    val status: AssessmentStatus,
) : RuntimeException("Assessment is $status: answers can no longer change")

/** Submit needs an answer to every question of the assessment ([unanswered] in catalogue order). */
class AssessmentIncompleteException(
    val unanswered: List<String>,
) : RuntimeException("${unanswered.size} question(s) without an answer")

/** The assessment has not been evaluated yet, so it has no results. */
class ResultsNotAvailableException : RuntimeException("Assessment has no results yet")

/** A `page` or `pageSize` query parameter outside the contract's range (page >= 0, pageSize 1..100). */
class InvalidPageException(
    val field: String,
) : RuntimeException("Query parameter $field is out of range")

/** Only an `evaluated` assessment can be validated, and only once (assessment#8). */
class AssessmentNotValidatableException(
    val status: AssessmentStatus,
) : RuntimeException("Assessment is $status: only an evaluated assessment can be validated")

/** Evaluated before roadmaps existed (assessment#6): there is no roadmap to validate. */
class RoadmapNotPlannedException : RuntimeException("Assessment has no roadmap")

/** The client's people read the results only after the consultant validates them (assessment#8). */
class ResultsUnderReviewException : RuntimeException("Results are under review by the consultant")

/** The organization has no roadmap yet: no assessment was submitted. [onWrite]: the request wanted to add to it. */
class RoadmapNotFoundException(val onWrite: Boolean = false) : RuntimeException("No roadmap yet")

/** A proposed action's title is missing or not 5..1000 characters. */
class InvalidProposalException : RuntimeException("Invalid proposed action")

/** The consultant's note to the client is longer than [VALIDATION_NOTE_MAX] characters. */
class InvalidValidationNoteException : RuntimeException("Invalid validation note")

/**
 * AI suggestions are asked for only while the assessment is evaluated: after validation they can no longer change, and
 * before it there are no results to rank.
 */
class AiSuggestionsClosedException(val status: AssessmentStatus) :
    RuntimeException("Assessment is $status: AI suggestions cannot be requested")

/** The item is not part of the suggestion of this assessment's roadmap (also for another assessment's item). */
class AiSuggestionNotFoundException : RuntimeException("AI suggestion item not found")

/** The suggestion has accepted items: the consultant's decisions are kept, so it can no longer be discarded. */
class AiSuggestionHasAcceptedItemsException : RuntimeException("AI suggestion has accepted items")

/** The consultant's decision is neither `accepted` nor `rejected`. */
class InvalidSuggestionDecisionException(
    val value: String?,
) : RuntimeException("Not a valid AI suggestion decision")

/** The client's people asked for a roadmap the consultant has not validated yet (RF22, RNF12). */
class RoadmapUnderReviewException : RuntimeException("Roadmap is under review by the consultant")

/** No such action in the current plan of the organization (also for another organization's id). */
class RoadmapActionNotFoundException : RuntimeException("Roadmap action not found")

/** A follow-up of an action with a value that is not accepted: [field] is `status` or `assigneeId`. */
class InvalidActionProgressException(val field: String) : RuntimeException("Invalid $field")

/** Only an evaluated assessment can be returned to the client. */
class AssessmentNotReturnableException(val status: AssessmentStatus) :
    RuntimeException("Assessment is $status: only an evaluated assessment can be returned")

/** The comment names a control or question that is not in the assessment's questionnaire. */
class CommentTargetNotFoundException : RuntimeException("Comment target not found in the assessment")

/** [field] of a review comment is empty or too long. */
class InvalidReviewCommentException(val field: String) : RuntimeException("Invalid $field")

/** A reminder was asked for an action nobody has. */
class NobodyToRemindException : RuntimeException("The action has no assignee to remind")

/** The action's assignee was reminded less than a day ago. */
class ReminderTooSoonException : RuntimeException("The assignee was reminded recently")

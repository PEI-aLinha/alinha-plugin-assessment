package pt.alinha.assessment.internal

import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.domain.SuggestedAnswers
import pt.alinha.assessment.internal.persistence.AnswerEntity
import pt.alinha.assessment.internal.persistence.ProviderEvidenceEntity
import pt.alinha.core.compliance.Answer
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.compliance.Level
import pt.alinha.core.compliance.Nis2Classification
import pt.alinha.core.compliance.Question
import java.time.Instant
import java.util.UUID

// Response bodies. Field names follow the OpenAPI schemas in contracts/openapi/alinha.yaml (assessment tag).

/** The contract's `Level`: only what the screen shows, not the rest of the catalogue's level (e.g. evidence bars). */
data class LevelView(val id: String, val label: String) {
    constructor(level: Level) : this(level.id, level.label)
}

data class ProgressView(val answered: Int, val total: Int)

data class QuestionView(
    val id: String,
    val text: String,
    val explanation: String,
    val example: String,
    val options: List<Answer>,
    val answer: Answer?,
    val answeredAt: Instant?,
    /** Who saved [answer] (a `sub`, named through `/api/users/names`); null when unanswered or saved before as#4. */
    val answeredBy: String?,
    /** The version of [answer] to send back when saving it; 0 while unanswered (as#38). */
    val version: Int,
    /** What the providers say about this question's control (as#10); null without evidence. */
    val verification: VerificationView? = null,
    /** A suggested answer from a provider's results (item 18); the person confirms or ignores it. Null when none. */
    val suggestion: AnswerSuggestionView? = null,
)

/** `answer` is the suggested one, `provider` where it comes from, `basis` is `passed` or `failed`. */
data class AnswerSuggestionView(val answer: Answer, val provider: String, val basis: String, val basedOn: Instant)

/** The control a delegated question belongs to: what the analyst needs to place the question, nothing else. */
data class AssignedControl(val id: String, val title: String, val technical: Boolean)

/**
 * One question delegated to the caller (assessment#37), with the assessment it belongs to. Never the other questions,
 * their answers or the progress: an analyst sees only the work given to them.
 */
data class AssignedQuestion(
    val assessmentId: UUID,
    val framework: String,
    val catalogueTitle: String,
    val status: String,
    val control: AssignedControl,
    val question: QuestionView,
)

data class ControlView(
    val id: String,
    val title: String,
    /** Deprecated in the contract: the level id. [scaleLevel] has the label too (ADR 0007). */
    val level: String,
    val scaleLevel: LevelView,
    val technical: Boolean,
    val questions: List<QuestionView>,
)

data class AssessmentDetail(
    val id: UUID,
    val framework: String,
    val catalogueVersion: Int,
    val catalogueTitle: String,
    val status: String,
    val nis2Classification: String,
    val nis2ClassificationOfficial: Boolean,
    /** Deprecated in the contract: the level id. [maxScaleLevel] has the label too (ADR 0007). */
    val maxLevel: String,
    val maxScaleLevel: LevelView,
    val rulesVersion: String,
    val progress: ProgressView,
    val createdAt: Instant,
    val updatedAt: Instant,
    val controls: List<ControlView>,
)

data class AssessmentSummary(
    val id: UUID,
    val framework: String,
    val catalogueVersion: Int,
    val status: String,
    val progress: ProgressView,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class AssessmentPage(val items: List<AssessmentSummary>, val page: Int, val pageSize: Int, val total: Long)

data class ControlResult(
    val controlId: String,
    val title: String,
    val level: String,
    val status: ControlStatus,
    /** Why it is not compliant (`answered-no`, `evidence-failed`, ...); null when compliant or not kept. */
    val reason: String?,
    /** The providers whose failed checks made it a gap; empty for any other reason. */
    val evidenceProviders: List<String>,
)

/** A control that today differs from the stored result, because of the providers' evidence. */
data class LiveControlState(
    val controlId: String,
    val title: String,
    val status: ControlStatus,
    val reason: String?,
    val evidenceProviders: List<String>,
    val changedAt: Instant,
)

/** The current state: only what differs from the stored result; empty when nothing does. */
data class LiveStateView(val controls: List<LiveControlState>)

data class AssessmentResults(
    val assessmentId: UUID,
    val evaluatedAt: Instant,
    val engineVersion: String,
    val currentLevel: String?,
    val targetLevel: String,
    val coverage: Double,
    val controls: List<ControlResult>,
    val liveState: LiveStateView,
)

data class SavedAnswer(
    val questionId: String,
    val answer: Answer,
    val answeredAt: Instant,
    val version: Int,
    val progress: ProgressView,
)

/** A catalogue question with the answer saved for it, if any. */
internal fun Question.toView(
    saved: AnswerEntity?,
    evidence: List<ProviderEvidenceEntity>? = null,
    /** Only while answers can change: a submitted assessment has nothing left to pre-fill. */
    suggest: Boolean = false,
) = QuestionView(
    id = id,
    text = text,
    explanation = explanation,
    example = example,
    options = answers,
    answer = saved?.value,
    answeredAt = saved?.answeredAt,
    answeredBy = saved?.answeredBy,
    version = saved?.version ?: 0,
    verification = verificationOf(evidence, saved?.value),
    suggestion = if (suggest) SuggestedAnswers.suggest(id, evidence, saved?.value)?.let {
        AnswerSuggestionView(it.answer, it.provider, if (it.passed) "passed" else "failed", it.basedOn)
    } else null,
)

/** `draft`, `submitted`, ... as in the contract's AssessmentStatus. */
internal fun AssessmentStatus.apiValue(): String = name.lowercase()

/** `essential`, `not-covered`, ... as in the contract's nis2Classification. */
internal fun Nis2Classification.apiValue(): String = name.lowercase().replace('_', '-')

/**
 * The AI's suggested order of a roadmap (FR21, FR22), as the contract's AiSuggestions. [status] is `ready`,
 * `unavailable` (the AI could not help: [items] is empty and [order] is the deterministic one) or `none`. The
 * provenance fields are null unless it is `ready`. [order] is the final order: the deterministic one, with only the
 * accepted items moved.
 */
data class AiSuggestionsView(
    val status: String,
    val aiGenerated: Boolean,
    val model: String?,
    val promptVersion: String?,
    val sources: List<String>,
    val generatedAt: Instant?,
    val items: List<AiSuggestionItemView>,
    val order: List<UUID>,
)

data class AiSuggestionItemView(
    val id: UUID,
    val actionId: UUID,
    val controlId: String,
    val title: String,
    val position: Int,
    val suggestedRank: Int,
    val rationale: String,
    val sources: List<String>,
    val decision: String,
) {
    /** Mandatory AI Act label, `const: true` in the contract: a body property, so no caller can set it to false. */
    val aiGenerated: Boolean get() = true
}

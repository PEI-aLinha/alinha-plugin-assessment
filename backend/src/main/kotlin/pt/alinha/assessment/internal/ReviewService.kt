package pt.alinha.assessment.internal

import jakarta.persistence.EntityManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.events.AssessmentReturned
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.CommentKind
import pt.alinha.assessment.internal.persistence.CommentSide
import pt.alinha.assessment.internal.persistence.ReviewCommentEntity
import pt.alinha.assessment.internal.persistence.ReviewCommentRepository
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.tenant.CorrelationContext
import pt.alinha.core.tenant.TenantContext
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val ENTITY_TYPE = "assessment"
private const val MAX_COMMENT = 1000

/** One message of the review thread, as the API shows it. `sub`s are named through `/api/users/names`. */
data class ReviewCommentView(
    val id: UUID,
    val kind: String,
    val side: String,
    val authorId: String,
    val controlId: String?,
    val questionId: String?,
    val body: String,
    val createdAt: Instant,
)

/** Who writes a comment: the token's `sub` and the side their role is on. */
data class CommentAuthor(val id: String, val side: CommentSide)

/**
 * The consultant's review conversation with the client (item 15): returning an evaluated assessment with a reason, and
 * short comments on a control or one of its questions. Every write is audited in its transaction with ids only (the
 * text is free text, kept in `review_comment`). The Compliance Engine is not involved: nothing here changes a status
 * of a control.
 */
@Service
class ReviewService(
    private val assessments: AssessmentService,
    private val assessmentRows: AssessmentRepository,
    private val comments: ReviewCommentRepository,
    private val audit: AuditTrail,
    private val tenants: TenantContext,
    private val correlation: CorrelationContext,
    private val events: ApplicationEventPublisher,
    private val entities: EntityManager,
) {
    /**
     * Evaluated -> draft. The results and the roadmap are not validated and the client never saw them: they are
     * discarded (with the AI draft order and any action the consultant proposed), and the next submission plans them
     * again. The row lock makes a concurrent submit or validation wait and then fail on the status.
     */
    @Transactional
    fun giveBack(id: UUID, returnedBy: String, comment: String): ReviewCommentView {
        val body = validBody(comment)
        val assessment = assessmentRows.findForUpdateById(id) ?: throw AssessmentNotFoundException()
        if (!assessment.status.canBeReturned) throw AssessmentNotReturnableException(assessment.status)

        val now = now()
        val discarded = discardUnvalidatedPlan(id)
        assessment.reopen(now)
        val saved = comments.save(
            ReviewCommentEntity(
                UUID.randomUUID(), id, null, null, CommentKind.RETURNED, CommentSide.CONSULTANT, returnedBy, body, now,
            ),
        )
        audit.record(
            "assessment.returned", ENTITY_TYPE, id.toString(),
            mapOf("commentId" to saved.id.toString(), "discardedActions" to discarded),
        )
        events.publishEvent(AssessmentReturned(tenants.current(), correlation.current(), id, returnedBy, now))
        return saved.toView()
    }

    /** A comment on the assessment, a control of it, or one of the control's questions. */
    @Transactional
    fun comment(id: UUID, author: CommentAuthor, controlId: String?, questionId: String?, text: String): ReviewCommentView {
        val body = validBody(text)
        val assessment = assessmentRows.findOneById(id) ?: throw AssessmentNotFoundException()
        checkTarget(assessments.questionnaire(assessment), controlId, questionId)
        val saved = comments.save(
            ReviewCommentEntity(
                UUID.randomUUID(), id, controlId, questionId, CommentKind.COMMENT, author.side, author.id, body, now(),
            ),
        )
        audit.record(
            "assessment.comment.added", ENTITY_TYPE, id.toString(),
            mapOf("commentId" to saved.id.toString(), "controlId" to controlId, "questionId" to questionId),
        )
        return saved.toView()
    }

    /** The whole thread, oldest first, for both sides. */
    @Transactional(readOnly = true)
    fun thread(id: UUID): List<ReviewCommentView> {
        assessmentRows.findOneById(id) ?: throw AssessmentNotFoundException()
        return comments.findAllByAssessmentIdOrderByCreatedAtAscIdAsc(id).map { it.toView() }
    }

    private fun checkTarget(
        questionnaire: pt.alinha.assessment.internal.domain.Questionnaire, controlId: String?, questionId: String?,
    ) {
        if (controlId == null) {
            if (questionId != null) throw CommentTargetNotFoundException()
            return
        }
        val control = questionnaire.controls.firstOrNull { it.id == controlId } ?: throw CommentTargetNotFoundException()
        if (questionId != null && control.questions.none { it.id == questionId }) throw CommentTargetNotFoundException()
    }

    private fun validBody(text: String): String {
        val body = text.trim()
        if (body.isEmpty() || body.length > MAX_COMMENT) throw InvalidReviewCommentException("comment")
        return body
    }

    /**
     * Deletes what the submit computed, in the order the foreign keys need. HQL bulk deletes carry Hibernate's tenant
     * restriction (`@TenantId`), unlike native SQL. Returns how many actions went.
     */
    private fun discardUnvalidatedPlan(id: UUID): Int {
        fun run(hql: String): Int = entities.createQuery(hql).setParameter("a", id).executeUpdate()
        val roadmaps = "select r.id from RoadmapEntity r where r.assessmentId = :a"
        val suggestions = "select s.id from AiSuggestionEntity s where s.roadmapId in ($roadmaps)"
        run("delete from AiSuggestionItemEntity i where i.suggestionId in ($suggestions)")
        run("delete from AiSuggestionEntity s where s.roadmapId in ($roadmaps)")
        val actions = run("delete from RoadmapActionEntity a where a.roadmapId in ($roadmaps)")
        run("delete from RoadmapEntity r where r.assessmentId = :a")
        run("delete from ControlStateEntity c where c.assessmentId = :a")
        run("delete from ResultEntity r where r.assessmentId = :a")
        return actions
    }

    private fun now(): Instant = Instant.now().truncatedTo(ChronoUnit.MICROS)

    private fun ReviewCommentEntity.toView() = ReviewCommentView(
        id, kind.name.lowercase(), side.name.lowercase(), authorId, controlId, questionId, body, createdAt,
    )
}

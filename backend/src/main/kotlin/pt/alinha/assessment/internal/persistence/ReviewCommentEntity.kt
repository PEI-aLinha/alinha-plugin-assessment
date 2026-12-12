package pt.alinha.assessment.internal.persistence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.repository.Repository
import pt.alinha.core.tenant.TenantOwnedEntity
import java.time.Instant
import java.util.UUID

enum class CommentKind { COMMENT, RETURNED }

/** Which side of the platform wrote a comment. */
enum class CommentSide { CONSULTANT, CLIENT }

/** One message of an assessment's review thread. Never edited or removed. */
@Entity
@Table(schema = "assessment", name = "review_comment")
class ReviewCommentEntity(
    @Id val id: UUID,
    @Column(name = "assessment_id", updatable = false) val assessmentId: UUID,
    @Column(name = "control_id", updatable = false) val controlId: String?,
    @Column(name = "question_id", updatable = false) val questionId: String?,
    @Enumerated(EnumType.STRING) @Column(updatable = false) val kind: CommentKind,
    @Enumerated(EnumType.STRING) @Column(updatable = false) val side: CommentSide,
    @Column(name = "author_id", updatable = false) val authorId: String,
    @Column(updatable = false) val body: String,
    @Column(name = "created_at", updatable = false) val createdAt: Instant,
) : TenantOwnedEntity()

/** Derived queries only, so the tenant restriction always applies. */
interface ReviewCommentRepository : Repository<ReviewCommentEntity, UUID> {
    fun save(entity: ReviewCommentEntity): ReviewCommentEntity

    fun findAllByAssessmentIdOrderByCreatedAtAscIdAsc(assessmentId: UUID): List<ReviewCommentEntity>
}

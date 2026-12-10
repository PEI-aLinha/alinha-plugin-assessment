package pt.alinha.assessment.internal.persistence

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.assessment.internal.AssessmentDatabase
import pt.alinha.assessment.internal.AssessmentTestApplication
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.domain.IllegalStatusTransitionException
import pt.alinha.core.compliance.Answer
import pt.alinha.core.compliance.Nis2Classification
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@SpringBootTest(classes = [AssessmentTestApplication::class])
class AssessmentPersistenceTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var assessments: AssessmentRepository
    @Autowired private lateinit var answers: AnswerRepository
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var tx: TransactionTemplate
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var suggestions: AiSuggestionRepository
    @Autowired private lateinit var suggestionItems: AiSuggestionItemRepository

    // PostgreSQL keeps microseconds; a nanosecond Instant would not compare equal after a round trip.
    private val now = Instant.now().truncatedTo(ChronoUnit.MICROS)

    private fun newTenant() = TenantId(UUID.randomUUID())

    /**
     * Runs [block] as [tenant], in its own transaction, like a request of that organization would. The test's mock
     * request is bound to this thread and runAs refuses to run inside a request, so it is unbound meanwhile.
     */
    private fun <T : Any> asTenant(tenant: TenantId, block: () -> T): T {
        val request = RequestContextHolder.getRequestAttributes()
        RequestContextHolder.resetRequestAttributes()
        try {
            return tenants.runAs(tenant) { tx.execute { block() }!! }
        } finally {
            RequestContextHolder.setRequestAttributes(request)
        }
    }

    private fun assessment(framework: String = "nis2-qnrcs") = AssessmentEntity(
        id = UUID.randomUUID(),
        framework = framework,
        catalogueVersion = 1,
        maxLevel = "substantial",
        nis2Classification = Nis2Classification.IMPORTANT,
        rulesVersion = "r1",
        scopeInput = """{"size": {"employees": 120}}""",
        createdAt = now,
    )

    private fun answer(assessmentId: UUID, value: Answer = Answer.YES) =
        AnswerEntity(UUID.randomUUID(), assessmentId, "CTRL-A-Q1", value, now, "officer")

    @Test
    fun `an assessment and its answers are stored under the current tenant`() {
        val t = newTenant()
        val a = assessment()
        asTenant(t) {
            assessments.save(a)
            answers.save(answer(a.id))
        }

        val row = jdbc.queryForMap(
            "select tenant_id, status, scope_input->'size'->>'employees' as employees from assessment.assessment where id = ?",
            a.id,
        )
        assertThat(row["tenant_id"]).isEqualTo(t.value)
        assertThat(row["status"]).isEqualTo("DRAFT")
        assertThat(row["employees"]).isEqualTo("120")

        val answerRow = jdbc.queryForMap("select tenant_id, value from assessment.answer where assessment_id = ?", a.id)
        assertThat(answerRow["tenant_id"]).isEqualTo(t.value)
        assertThat(answerRow["value"]).isEqualTo("YES")
    }

    @Test
    fun `another tenant does not see it`() {
        val a = assessment()
        asTenant(newTenant()) {
            assessments.save(a)
            answers.save(answer(a.id))
        }

        asTenant(newTenant()) {
            assertThat(assessments.findOneById(a.id)).isNull()
            assertThat(answers.findAllByAssessmentId(a.id)).isEmpty()
        }
    }

    @Test
    fun `a legacy assessment without a ceiling keeps every level`() {
        val t = newTenant()
        val a = AssessmentEntity(
            id = UUID.randomUUID(),
            framework = "soc-cmm",
            catalogueVersion = 1,
            maxLevel = null,
            nis2Classification = Nis2Classification.IMPORTANT,
            rulesVersion = "r1",
            scopeInput = """{"size": {"employees": 120}}""",
            createdAt = now,
        )
        asTenant(t) { assessments.save(a) }

        val row = jdbc.queryForMap("select max_level from assessment.assessment where id = ?", a.id)
        assertThat(row["max_level"]).isNull()
        asTenant(t) { assertThat(assessments.findOneById(a.id)?.maxLevel).isNull() }
    }

    @Test
    fun `a second open assessment for the same framework is refused`() {
        val t = newTenant()
        asTenant(t) { assessments.saveAndFlush(assessment()) }

        assertThatThrownBy { asTenant(t) { assessments.saveAndFlush(assessment()) } }
            .isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun `a validated assessment can be followed by a new one`() {
        val t = newTenant()
        asTenant(t) {
            val first = assessments.saveAndFlush(assessment())
            first.moveTo(AssessmentStatus.SUBMITTED, now)
            first.moveTo(AssessmentStatus.EVALUATED, now)
            first.moveTo(AssessmentStatus.VALIDATED, now)
            assessments.saveAndFlush(first)
        }

        asTenant(t) { assessments.saveAndFlush(assessment()) }

        val count = jdbc.queryForObject(
            "select count(*) from assessment.assessment where tenant_id = ?", Long::class.java, t.value,
        )
        assertThat(count).isEqualTo(2)
    }

    @Test
    fun `an assessment cannot skip a state`() {
        val a = assessment()
        assertThatThrownBy { a.moveTo(AssessmentStatus.VALIDATED, now) }
            .isInstanceOf(IllegalStatusTransitionException::class.java)
        assertThat(a.status).isEqualTo(AssessmentStatus.DRAFT)
    }

    @Test
    fun `change returns the previous value only when it changes`() {
        val ans = answer(UUID.randomUUID())
        val later = now.plusSeconds(60)

        assertThat(ans.change(Answer.YES, later, "analyst")).isNull()
        assertThat(ans.answeredAt).isEqualTo(now)
        assertThat(ans.answeredBy).isEqualTo("officer")

        assertThat(ans.change(Answer.NO, later, "analyst")).isEqualTo(Answer.YES)
        assertThat(ans.value).isEqualTo(Answer.NO)
        assertThat(ans.answeredAt).isEqualTo(later)
        assertThat(ans.answeredBy).isEqualTo("analyst")
    }

    /** A roadmap with one action, inserted directly, for the AI suggestion tables to point at. */
    private class RoadmapFixture(val tenant: TenantId, val roadmapId: UUID, val actionId: UUID)

    private fun roadmapWithAction(): RoadmapFixture {
        val t = newTenant()
        val a = assessment()
        asTenant(t) { assessments.save(a) }
        val roadmapId = UUID.randomUUID()
        val actionId = UUID.randomUUID()
        jdbc.update(
            "insert into assessment.roadmap (id, tenant_id, assessment_id, rules_version, generated_at) values (?, ?, ?, 'r1', ?)",
            roadmapId, t.value, a.id, java.sql.Timestamp.from(now),
        )
        jdbc.update(
            """insert into assessment.roadmap_action (id, tenant_id, roadmap_id, position, control_id, title, priority, owner,
                due_on, legal_references, evidence) values (?, ?, ?, 0, 'CTRL-A', 'Do it', 'HIGH', 'RESPONSIBLE',
                current_date, '[]'::jsonb, '[]'::jsonb)""",
            actionId, t.value, roadmapId,
        )
        return RoadmapFixture(t, roadmapId, actionId)
    }

    private fun insertSuggestion(f: RoadmapFixture, aiGenerated: Boolean = true): UUID {
        val id = UUID.randomUUID()
        jdbc.update(
            """insert into assessment.ai_suggestion (id, tenant_id, roadmap_id, model, prompt_version, sources, generated_at,
                ai_generated, created_at) values (?, ?, ?, 'model-x', 'p1', '[]'::jsonb, ?, ?, ?)""",
            id, f.tenant.value, f.roadmapId, java.sql.Timestamp.from(now), aiGenerated, java.sql.Timestamp.from(now),
        )
        return id
    }

    @Test
    fun `an AI suggestion must be labelled AI-generated`() {
        val f = roadmapWithAction()
        assertThatThrownBy { insertSuggestion(f, aiGenerated = false) }
            .isInstanceOf(DataIntegrityViolationException::class.java)
    }

    private fun insertItem(
        f: RoadmapFixture,
        suggestionId: UUID = insertSuggestion(f),
        decision: String = "PENDING",
        decidedBy: String? = null,
        decidedAt: Instant? = null,
    ) {
        jdbc.update(
            """insert into assessment.ai_suggestion_item (id, tenant_id, suggestion_id, action_id, suggested_rank, rationale,
                sources, decision, decided_by, decided_at) values (?, ?, ?, ?, 1, 'Because', '[]'::jsonb, ?, ?, ?)""",
            UUID.randomUUID(), f.tenant.value, suggestionId, f.actionId, decision, decidedBy,
            decidedAt?.let { java.sql.Timestamp.from(it) },
        )
    }

    @Test
    fun `a decided item needs who and when, a pending one has neither`() {
        val f = roadmapWithAction()
        val s = insertSuggestion(f)
        assertThatThrownBy { insertItem(f, s, decision = "ACCEPTED", decidedBy = null, decidedAt = null) }
            .isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { insertItem(f, s, decision = "ACCEPTED", decidedBy = "ana", decidedAt = null) }
            .isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { insertItem(f, s, decision = "REJECTED", decidedBy = null, decidedAt = now) }
            .isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { insertItem(f, s, decision = "PENDING", decidedBy = "ana", decidedAt = now) }
            .isInstanceOf(DataIntegrityViolationException::class.java)
        insertItem(f, s, decision = "ACCEPTED", decidedBy = "ana", decidedAt = now)
    }

    @Test
    fun `a suggestion and its items are saved and read back, and only the decision changes`() {
        val f = roadmapWithAction()
        val sid = UUID.randomUUID()
        val iid = UUID.randomUUID()
        asTenant(f.tenant) {
            suggestions.saveAndFlush(AiSuggestionEntity(sid, f.roadmapId, "model-x", "p1", """["CTRL-A"]""", now, true, now))
            suggestionItems.saveAndFlush(AiSuggestionItemEntity(iid, sid, f.actionId, 1, "Because", """["CTRL-A"]"""))
        }

        asTenant(f.tenant) {
            val s = suggestions.findOneByRoadmapIdAndDiscardedAtIsNull(f.roadmapId)!!
            assertThat(s.id).isEqualTo(sid)
            assertThat(s.aiGenerated).isTrue()
            assertThat(s.generatedAt).isEqualTo(now)
            val item = suggestionItems.findOneByIdAndSuggestionId(iid, sid)!!
            assertThat(item.decision).isEqualTo(SuggestionDecision.PENDING)
            item.decision = SuggestionDecision.ACCEPTED
            item.decidedBy = "ana"
            item.decidedAt = now
            suggestionItems.saveAndFlush(item)
        }

        asTenant(f.tenant) {
            val items = suggestionItems.findAllBySuggestionId(sid)
            assertThat(items).hasSize(1)
            assertThat(items[0].decision).isEqualTo(SuggestionDecision.ACCEPTED)
            assertThat(items[0].decidedBy).isEqualTo("ana")
        }
        asTenant(newTenant()) { assertThat(suggestions.findOneByRoadmapIdAndDiscardedAtIsNull(f.roadmapId)).isNull() }
    }
}

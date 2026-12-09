package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.core.aigateway.AiDraft
import pt.alinha.core.aigateway.AiDraftFailed
import pt.alinha.core.aigateway.AiDraftFailure
import pt.alinha.core.aigateway.AiDraftItem
import pt.alinha.core.aigateway.AiDraftReady
import pt.alinha.core.aigateway.AiTask
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"
private const val ROADMAP = "/api/assessment/roadmap"
private const val ROADMAPS = "/api/assessment/roadmaps"
private const val SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/** Gaps on CTRL-A and CTRL-B: the catalogue plans CTRL-A first. */
private val ANSWERS = listOf("CTRL-A-Q1" to "no", "CTRL-B-Q1" to "partial", "CTRL-D-Q1" to "yes")
private val GENERATED_AT: Instant = Instant.parse("2026-12-07T10:00:00Z")

/**
 * RF22 (US02/US16): the AI proposes the roadmap's order, the consultant validates it, and the client sees it only then.
 * The AI's answer arrives as the core's AiDraftReady/AiDraftFailed, published here as the retrier would.
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class RoadmapAiOrderTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var ai: FakeAiGateway
    @Autowired private lateinit var events: ApplicationEventPublisher

    private lateinit var tenant: UUID
    private lateinit var responsible: String

    @BeforeEach
    fun newOrganization() {
        tenant = UUID.randomUUID()
        responsible = "Bearer responsible.${UUID.randomUUID()}.$tenant"
        scopes.declare(tenant, SCOPE)
    }

    private fun submitted(): UUID {
        val id: String = JsonPath.read(
            mvc.post(ASSESSMENTS) {
                header("Authorization", responsible)
                contentType = MediaType.APPLICATION_JSON
                content = """{"framework": "nis2-qnrcs"}"""
            }.andExpect { status { isCreated() } }.andReturn().response.contentAsString,
            "$.id",
        )
        ANSWERS.forEach { (question, answer) ->
            mvc.put("$ASSESSMENTS/$id/answers/$question") {
                header("Authorization", responsible)
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "$answer"}"""
            }.andExpect { status { isOk() } }
        }
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", responsible) }.andExpect { status { isOk() } }
        return roadmapOf(id)
    }

    private fun roadmapOf(assessmentId: String): UUID = jdbc.queryForObject(
        "select id from assessment.roadmap where assessment_id = ?::uuid", UUID::class.java, assessmentId,
    )!!

    private fun assessmentOf(roadmap: UUID): String = jdbc.queryForObject(
        "select assessment_id::text from assessment.roadmap where id = ?", String::class.java, roadmap,
    )!!

    private fun validate(roadmap: UUID) {
        val consultant = "Bearer consultant.${UUID.randomUUID()}.$tenant"
        mvc.post("$ASSESSMENTS/${assessmentOf(roadmap)}/validate") {
            header("Authorization", consultant)
            header("X-Alinha-Tenant", tenant)
        }.andExpect { status { isOk() } }
    }

    private fun read(path: String, token: String): ResultActionsDsl = mvc.get(path) {
        header("Authorization", token)
        if (token.contains("consultant.")) header("X-Alinha-Tenant", tenant)
    }

    private fun asConsultant(path: String = ROADMAP) = read(path, "Bearer consultant.${UUID.randomUUID()}.$tenant")

    private fun body(result: ResultActionsDsl): String = result.andExpect { status { isOk() } }.andReturn().response.contentAsString

    private fun draft(vararg ranked: Pair<String, String>) = AiDraft(
        text = "", model = "test-model", promptVersion = "roadmap.v3", sources = emptyList(), generatedAt = GENERATED_AT,
        items = ranked.mapIndexed { index, (control, why) -> AiDraftItem(control, index + 1, why, emptyList()) },
    )

    /** The AI answers [roadmap]'s request with [draft], as the core's retrier does. */
    private fun aiAnswers(roadmap: UUID, draft: AiDraft, requestId: UUID = ai.requestFor(roadmap).id) {
        ai.complete(requestId, draft)
        RequestContextHolder.resetRequestAttributes() // as on the retrier's thread: no HTTP request
        events.publishEvent(
            AiDraftReady(TenantId(tenant), UUID.randomUUID(), Instant.now(), requestId, AiTask.ROADMAP, AI_REQUESTED_BY, AI_ENTITY_TYPE, roadmap.toString()),
        )
    }

    private fun aiFails(roadmap: UUID) = RequestContextHolder.resetRequestAttributes().let {
        events.publishEvent(AiDraftFailed(
            TenantId(tenant), UUID.randomUUID(), Instant.now(), ai.requestFor(roadmap).id, AiTask.ROADMAP,
            AI_REQUESTED_BY, AI_ENTITY_TYPE, roadmap.toString(), AiDraftFailure.UNAVAILABLE,
        ))
    }

    private fun aiRanks(roadmap: UUID): Map<String, Int?> = jdbc.queryForList(
        "select control_id, ai_rank from assessment.roadmap_action where roadmap_id = ?", roadmap,
    ).associate { it["control_id"] as String to it["ai_rank"] as Int? }

    private fun audited(roadmap: UUID, action: String): Int = jdbc.queryForObject(
        "select count(*) from audit.audit_event where entity_id = ? and action = ?", Int::class.java, roadmap.toString(), action,
    )!!

    private val bThenA = arrayOf("CTRL-B" to "Fecha a entrada mais provável.", "CTRL-A" to "Depende da anterior.")

    @Test
    fun `planning the roadmap asks the AI for its order, in this tenant, for this roadmap`() {
        val roadmap = submitted()

        val asked = ai.requestFor(roadmap)
        assertThat(asked.tenant).isEqualTo(TenantId(tenant))
        assertThat(asked.request.task).isEqualTo(AiTask.ROADMAP)
        assertThat(asked.requestedBy).isEqualTo("assessment")
        assertThat(asked.entityType).isEqualTo("roadmap")
        assertThat(asked.request.evaluation.controls.map { it.controlId }).contains("CTRL-A", "CTRL-B")
        asConsultant().andExpect {
            jsonPath("$.aiOrder.status") { value("pending") }
            jsonPath("$.aiOrder.aiGenerated") { value(true) }
            // Until the AI answers, the catalogue's order.
            jsonPath("$.actions[0].controlId") { value("CTRL-A") }
            jsonPath("$.actions[1].controlId") { value("CTRL-B") }
            jsonPath("$.actions[0].aiRank") { doesNotExist() }
        }
    }

    @Test
    fun `a ready draft stores each action's rank and rationale with its provenance, and becomes the default order`() {
        val roadmap = submitted()

        aiAnswers(roadmap, draft(*bThenA))

        assertThat(aiRanks(roadmap)).isEqualTo(mapOf("CTRL-A" to 2, "CTRL-B" to 1))
        val recorded = ai.provenance.single { it.entityId == roadmap.toString() }
        assertThat(recorded.task).isEqualTo(AiTask.ROADMAP)
        assertThat(recorded.entityType).isEqualTo("roadmap")
        assertThat(recorded.tenant).isEqualTo(TenantId(tenant))
        assertThat(audited(roadmap, "roadmap.ai-order.ready")).isEqualTo(1)
        asConsultant().andExpect {
            jsonPath("$.aiOrder.status") { value("ready") }
            jsonPath("$.aiOrder.model") { value("test-model") }
            jsonPath("$.aiOrder.promptVersion") { value("roadmap.v3") }
            jsonPath("$.aiOrder.generatedAt") { value(GENERATED_AT.toString()) }
            jsonPath("$.actions[0].controlId") { value("CTRL-B") }
            jsonPath("$.actions[1].controlId") { value("CTRL-A") }
            jsonPath("$.actions[0].aiRank") { value(1) }
            jsonPath("$.actions[0].baseRank") { value(1) }
            jsonPath("$.actions[0].aiRationale") { value("Fecha a entrada mais provável.") }
        }
    }

    @Test
    fun `the same draft announced twice is stored once`() {
        val roadmap = submitted()
        aiAnswers(roadmap, draft(*bThenA))
        aiAnswers(roadmap, draft(*bThenA))

        assertThat(audited(roadmap, "roadmap.ai-order.ready")).isEqualTo(1)
        assertThat(ai.provenance.count { it.entityId == roadmap.toString() }).isEqualTo(1)
    }

    @Test
    fun `a failed draft keeps the catalogue order and says so`() {
        val roadmap = submitted()

        aiFails(roadmap)

        assertThat(audited(roadmap, "roadmap.ai-order.fail")).isEqualTo(1)
        asConsultant().andExpect {
            jsonPath("$.aiOrder.status") { value("failed") }
            jsonPath("$.actions[0].controlId") { value("CTRL-A") }
            jsonPath("$.actions[1].controlId") { value("CTRL-B") }
        }
    }

    @Test
    fun `a draft for a roadmap a newer submit replaced is ignored`() {
        val old = submitted()
        jdbc.update("update assessment.assessment set status = 'VALIDATED' where tenant_id = ?", tenant)
        val newer = submitted()
        assertThat(newer).isNotEqualTo(old)
        jdbc.update("update assessment.roadmap set ai_status = 'PENDING' where id = ?", old)

        aiAnswers(old, draft(*bThenA))

        assertThat(aiRanks(old).values).containsOnlyNulls()
        assertThat(audited(old, "roadmap.ai-order.ready")).isZero()
        assertThat(ai.provenance.none { it.entityId == old.toString() }).isTrue()
    }

    @Test
    fun `a draft for another request of the roadmap is ignored`() {
        val roadmap = submitted()

        aiAnswers(roadmap, draft(*bThenA), requestId = UUID.randomUUID())

        assertThat(aiRanks(roadmap).values).containsOnlyNulls()
    }

    @Test
    fun `validation freezes the order, a draft arriving afterwards is ignored`() {
        val roadmap = submitted()
        validate(roadmap)

        aiAnswers(roadmap, draft(*bThenA))

        assertThat(aiRanks(roadmap).values).containsOnlyNulls()
        asConsultant().andExpect {
            jsonPath("$.actions[0].controlId") { value("CTRL-A") }
            jsonPath("$.actions[1].controlId") { value("CTRL-B") }
        }
    }

    @Test
    fun `the client sees nothing before validation, then the validated AI order with its rationale`() {
        val roadmap = submitted()
        aiAnswers(roadmap, draft(*bThenA))

        read(ROADMAP, responsible).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ROADMAP_UNDER_REVIEW") }
            jsonPath("$.actions") { doesNotExist() }
        }
        assertThat(JsonPath.read<List<Any>>(body(read(ROADMAPS, responsible)), "$")).isEmpty()

        validate(roadmap)

        read(ROADMAP, responsible).andExpect {
            status { isOk() }
            jsonPath("$.validated") { value(true) }
            jsonPath("$.aiOrder.status") { value("ready") }
            jsonPath("$.actions[0].controlId") { value("CTRL-B") }
            jsonPath("$.actions[1].controlId") { value("CTRL-A") }
            jsonPath("$.actions[0].aiRationale") { value("Fecha a entrada mais provável.") }
        }
        assertThat(JsonPath.read<List<Any>>(body(read(ROADMAPS, responsible)), "$")).hasSize(1)
    }

    @Test
    fun `an analyst never reads the roadmap`() {
        submitted()
        read(ROADMAP, "Bearer analyst.${UUID.randomUUID()}.$tenant").andExpect { status { isForbidden() } }
    }

    @Test
    fun `a roadmap planned before RF22 reads as unavailable`() {
        val roadmap = submitted()
        jdbc.update("update assessment.roadmap set ai_status = null, ai_request_id = null where id = ?", roadmap)

        asConsultant().andExpect { jsonPath("$.aiOrder.status") { value("unavailable") } }
    }

    private fun ranked(vararg items: Pair<String, Int>) = AiDraft(
        text = "", model = "test-model", promptVersion = "roadmap.v3", sources = emptyList(), generatedAt = GENERATED_AT,
        items = items.map { (control, rank) -> AiDraftItem(control, rank, "Porque sim.", emptyList()) },
    )

    private fun assertRejected(roadmap: UUID) {
        assertThat(aiRanks(roadmap).values).containsOnlyNulls()
        assertThat(audited(roadmap, "roadmap.ai-order.fail")).isEqualTo(1)
        assertThat(audited(roadmap, "roadmap.ai-order.ready")).isZero()
        assertThat(ai.provenance.none { it.entityId == roadmap.toString() }).isTrue()
        asConsultant().andExpect {
            jsonPath("$.aiOrder.status") { value("failed") }
            jsonPath("$.actions[0].controlId") { value("CTRL-A") }
            jsonPath("$.actions[1].controlId") { value("CTRL-B") }
        }
    }

    @Test
    fun `a draft with duplicate ranks is rejected and the catalogue order kept`() {
        val roadmap = submitted()
        aiAnswers(roadmap, ranked("CTRL-A" to 1, "CTRL-B" to 1))
        assertRejected(roadmap)
    }

    @Test
    fun `a draft with a zero or negative rank is rejected`() {
        val roadmap = submitted()
        aiAnswers(roadmap, ranked("CTRL-A" to 0, "CTRL-B" to -1))
        assertRejected(roadmap)
    }

    @Test
    fun `a draft with a gap in its ranks is rejected`() {
        val roadmap = submitted()
        aiAnswers(roadmap, ranked("CTRL-A" to 1, "CTRL-B" to 3))
        assertRejected(roadmap)
    }

    @Test
    fun `a draft missing one of the roadmap's actions is rejected`() {
        val roadmap = submitted()
        aiAnswers(roadmap, ranked("CTRL-B" to 1))
        assertRejected(roadmap)
    }

    @Test
    fun `a draft naming an action the roadmap does not have is rejected`() {
        val roadmap = submitted()
        aiAnswers(roadmap, ranked("CTRL-A" to 1, "CTRL-B" to 2, "CTRL-X" to 3))
        assertRejected(roadmap)
    }

    @Test
    fun `a draft naming the same action twice is rejected`() {
        val roadmap = submitted()
        aiAnswers(roadmap, ranked("CTRL-A" to 1, "CTRL-A" to 2))
        assertRejected(roadmap)
    }

    @Test
    fun `a draft arriving after validation leaves the validated order and status unchanged`() {
        val roadmap = submitted()
        validate(roadmap)

        aiAnswers(roadmap, draft(*bThenA))

        assertThat(aiRanks(roadmap).values).containsOnlyNulls()
        assertThat(audited(roadmap, "roadmap.ai-order.ready")).isZero()
        assertThat(jdbc.queryForObject("select ai_status from assessment.roadmap where id = ?", String::class.java, roadmap))
            .isEqualTo("PENDING")
    }
}

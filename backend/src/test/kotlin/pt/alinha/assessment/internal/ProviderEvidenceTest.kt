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
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.EvidenceCollected
import pt.alinha.pluginapi.EvidenceOutcome
import pt.alinha.pluginapi.EvidenceStrength
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"
private const val PROVIDER = "code-repository"
private const val WAIT_MILLIS = 10_000L
private const val POLL_MILLIS = 50L

/** Important entity: nis2-qnrcs v2 cut to substantial, so CTRL-A, CTRL-B and CTRL-D (3 questions); not CTRL-C. */
private const val IMPORTANT_SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/**
 * assessment#10: a provider's `EvidenceCollected` shows its controls' questions as technically verified, or as
 * contradicted, beside the self-reported answer. It never sets an answer.
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class ProviderEvidenceTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var tx: TransactionTemplate
    @Autowired private lateinit var publisher: ApplicationEventPublisher

    private lateinit var tenant: UUID
    private lateinit var id: String
    private val officer get() = "responsible.${UUID.randomUUID()}.$tenant"
    private val run = Instant.now().truncatedTo(ChronoUnit.MICROS)

    @BeforeEach
    fun assessment() {
        tenant = UUID.randomUUID()
        id = start(tenant)
    }

    private fun start(of: UUID): String {
        scopes.declare(of, IMPORTANT_SCOPE)
        val body = mvc.post(ASSESSMENTS) {
            header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$of")
            contentType = MediaType.APPLICATION_JSON
            content = """{"framework": "nis2-qnrcs"}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        return JsonPath.read(body, "$.id")
    }

    private fun event(
        vararg controls: String,
        outcome: EvidenceOutcome = EvidenceOutcome.SATISFIED,
        at: Instant = run,
        evidenceId: UUID = UUID.randomUUID(),
        of: UUID = tenant,
    ) = EvidenceCollected(
        TenantId(of), UUID.randomUUID(), at, PROVIDER, evidenceId, controls.toSet(), outcome,
        EvidenceStrength.TECHNICALLY_VERIFIED,
    )

    /** As a provider does: inside its own transaction, as the event's tenant; the listener runs after the commit. */
    private fun publish(vararg events: EvidenceCollected) {
        RequestContextHolder.resetRequestAttributes()
        events.groupBy { it.tenantId }.forEach { (of, list) ->
            tenants.runAs(of) { tx.executeWithoutResult { list.forEach(publisher::publishEvent) } }
        }
    }

    private fun rows(of: UUID = tenant): Long =
        jdbc.queryForObject("select count(*) from assessment.evidence where tenant_id = ?", Long::class.java, of)!!

    private fun eventually(check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + WAIT_MILLIS
        while (!check()) {
            check(System.currentTimeMillis() < deadline) { "the listener did not finish in time" }
            Thread.sleep(POLL_MILLIS)
        }
    }

    private fun detail(): String =
        mvc.get("$ASSESSMENTS/$id") { header("Authorization", "Bearer $officer") }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString

    private fun verification(questionId: String): Map<String, Any?>? =
        JsonPath.read<List<Map<String, Any?>?>>(detail(), "$.controls[*].questions[?(@.id == '$questionId')].verification")
            .single()

    private fun answer(questionId: String, value: String) {
        mvc.put("$ASSESSMENTS/$id/answers/$questionId") {
            header("Authorization", "Bearer $officer")
            contentType = MediaType.APPLICATION_JSON
            content = """{"answer": "$value"}"""
        }.andExpect { status { isOk() } }
    }

    @Test
    fun `SATISFIED evidence marks the control's questions as technically verified, and answers nothing`() {
        publish(event("CTRL-A"))
        eventually { rows() == 1L }

        val verified = verification("CTRL-A-Q1")!!
        assertThat(verified["status"]).isEqualTo("verified")
        assertThat(verified["conflict"]).isEqualTo(false)
        assertThat(JsonPath.read<String>(detail(), "$.controls[0].questions[0].verification.evidence[0].provider"))
            .isEqualTo(PROVIDER)
        assertThat(JsonPath.read<Any?>(detail(), "$.controls[0].questions[0].answer")).isNull()
        assertThat(JsonPath.read<Int>(detail(), "$.progress.answered")).isZero()
        assertThat(verification("CTRL-B-Q1")).isNull()
    }

    @Test
    fun `NOT_SATISFIED evidence against a self-reported yes is a conflict, and the answer stays`() {
        answer("CTRL-B-Q1", "yes")
        publish(event("CTRL-B", outcome = EvidenceOutcome.NOT_SATISFIED))
        eventually { rows() == 1L }

        val contradicted = verification("CTRL-B-Q1")!!
        assertThat(contradicted["status"]).isEqualTo("not-satisfied")
        assertThat(contradicted["conflict"]).isEqualTo(true)
        assertThat(JsonPath.read<List<String>>(detail(), "$.controls[*].questions[?(@.id == 'CTRL-B-Q1')].answer"))
            .containsExactly("yes")
    }

    @Test
    fun `NOT_SATISFIED evidence with no or no answer is not a conflict`() {
        answer("CTRL-A-Q1", "no")
        publish(event("CTRL-A", "CTRL-B", outcome = EvidenceOutcome.NOT_SATISFIED))
        eventually { rows() == 2L }

        assertThat(verification("CTRL-A-Q1")!!["conflict"]).isEqualTo(false)
        assertThat(verification("CTRL-B-Q1")!!["conflict"]).isEqualTo(false)
        assertThat(verification("CTRL-B-Q1")!!["status"]).isEqualTo("not-satisfied")
    }

    @Test
    fun `evidence for a control that is not in this assessment is not shown`() {
        // CTRL-C is above this organization's level; ZZ-9 is in no catalogue.
        publish(event("CTRL-C", "ZZ-9"))
        eventually { rows() == 2L }

        assertThat(JsonPath.read<List<Any?>>(detail(), "$.controls[*].questions[*].verification").filterNotNull()).isEmpty()
        assertThat(JsonPath.read<List<String>>(detail(), "$.controls[*].id")).doesNotContain("CTRL-C")
    }

    @Test
    fun `evidence of another organization never reaches this one`() {
        val other = UUID.randomUUID()
        publish(event("CTRL-A", of = other))
        eventually { rows(other) == 1L }

        assertThat(rows()).isZero()
        assertThat(verification("CTRL-A-Q1")).isNull()
    }

    @Test
    fun `the same event delivered twice changes nothing the second time`() {
        val once = event("CTRL-A", "CTRL-B")
        publish(once)
        eventually { rows() == 2L }
        val before = jdbc.queryForList("select id from assessment.evidence where tenant_id = ? order by id", UUID::class.java, tenant)

        publish(once)
        Thread.sleep(POLL_MILLIS * 10)

        assertThat(jdbc.queryForList("select id from assessment.evidence where tenant_id = ? order by id", UUID::class.java, tenant))
            .isEqualTo(before)
    }

    @Test
    fun `a newer run replaces the provider's older result, and an older one arriving late is ignored`() {
        publish(event("CTRL-A", outcome = EvidenceOutcome.NOT_SATISFIED))
        eventually { rows() == 1L }

        publish(event("CTRL-A", at = run.plusSeconds(60)))
        eventually { verification("CTRL-A-Q1")?.get("status") == "verified" }
        assertThat(rows()).isEqualTo(1L)

        publish(event("CTRL-A", outcome = EvidenceOutcome.NOT_SATISFIED, at = run.minusSeconds(60)))
        Thread.sleep(POLL_MILLIS * 10)
        assertThat(rows()).isEqualTo(1L)
        assertThat(verification("CTRL-A-Q1")!!["status"]).isEqualTo("verified")
    }

    @Test
    fun `one failing result of a run is enough for the control to be not satisfied`() {
        publish(event("CTRL-A"), event("CTRL-A", outcome = EvidenceOutcome.NOT_SATISFIED))
        eventually { rows() == 2L }

        assertThat(verification("CTRL-A-Q1")!!["status"]).isEqualTo("not-satisfied")
        assertThat(JsonPath.read<List<Any>>(detail(), "$.controls[0].questions[0].verification.evidence")).hasSize(2)
    }
}

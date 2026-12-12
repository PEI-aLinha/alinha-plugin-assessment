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
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
 *
 * Most cases call [ProviderEvidenceRecorder] directly, so a "nothing changed" assertion runs after the event was
 * handled. The listener's wiring (after the commit, on another thread, as the event's tenant) has its own tests.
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
    @Autowired private lateinit var recorder: ProviderEvidenceRecorder
    @Autowired private lateinit var tasks: FakeTaskApi

    private lateinit var tenant: UUID
    private lateinit var id: String
    private val officer get() = "responsible.${UUID.randomUUID()}.$tenant"
    private val run = Instant.now().truncatedTo(ChronoUnit.MICROS)

    @BeforeEach
    fun assessment() {
        tenant = UUID.randomUUID()
        scopes.declare(tenant, IMPORTANT_SCOPE)
        val body = mvc.post(ASSESSMENTS) {
            header("Authorization", "Bearer $officer")
            contentType = MediaType.APPLICATION_JSON
            content = """{"framework": "nis2-qnrcs"}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        id = JsonPath.read(body, "$.id")
    }

    private fun event(
        vararg controls: String,
        outcome: EvidenceOutcome = EvidenceOutcome.SATISFIED,
        strength: EvidenceStrength = EvidenceStrength.TECHNICALLY_VERIFIED,
        at: Instant = run,
        of: UUID = tenant,
    ) = EvidenceCollected(TenantId(of), UUID.randomUUID(), at, PROVIDER, UUID.randomUUID(), controls.toSet(), outcome, strength)

    /** Handled before it returns, outside any request, as the listener does. */
    private fun record(vararg events: EvidenceCollected) {
        RequestContextHolder.resetRequestAttributes()
        events.forEach(recorder::record)
    }

    /** As a provider does: inside its own transaction, as the event's tenant; the listener runs after the commit. */
    private fun publish(event: EvidenceCollected) {
        RequestContextHolder.resetRequestAttributes()
        tenants.runAs(event.tenantId) { tx.executeWithoutResult { publisher.publishEvent(event) } }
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
    fun `the listener stores a provider's evidence after its commit, and the question shows as technically verified`() {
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
    fun `the analyst answering a delegated question sees what the providers say, as the officer does`() {
        val analystSub = UUID.randomUUID().toString()
        tasks.delegate(tenant, QuestionTask.TYPE, "$id/CTRL-B-Q1", analystSub)
        answer("CTRL-B-Q1", "yes")
        record(event("CTRL-B", outcome = EvidenceOutcome.NOT_SATISFIED))

        val body = mvc.get("$ASSESSMENTS/$id/assigned-questions/CTRL-B-Q1") {
            header("Authorization", "Bearer analyst.$analystSub.$tenant")
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        val seen = JsonPath.read<Map<String, Any?>>(body, "$.question.verification")
        assertThat(seen["status"]).isEqualTo("not-satisfied")
        assertThat(seen["conflict"]).isEqualTo(true)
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
    fun `NOT_SATISFIED evidence against a self-reported yes is a conflict, and the answer stays`() {
        answer("CTRL-B-Q1", "yes")
        record(event("CTRL-B", outcome = EvidenceOutcome.NOT_SATISFIED))

        val contradicted = verification("CTRL-B-Q1")!!
        assertThat(contradicted["status"]).isEqualTo("not-satisfied")
        assertThat(contradicted["conflict"]).isEqualTo(true)
        assertThat(JsonPath.read<List<String>>(detail(), "$.controls[*].questions[?(@.id == 'CTRL-B-Q1')].answer"))
            .containsExactly("yes")
    }

    @Test
    fun `NOT_SATISFIED evidence with a no answer, or no answer at all, is not a conflict`() {
        answer("CTRL-A-Q1", "no")
        record(event("CTRL-A", "CTRL-B", outcome = EvidenceOutcome.NOT_SATISFIED))

        assertThat(verification("CTRL-A-Q1")!!["conflict"]).isEqualTo(false)
        assertThat(verification("CTRL-B-Q1")!!["conflict"]).isEqualTo(false)
        assertThat(verification("CTRL-B-Q1")!!["status"]).isEqualTo("not-satisfied")
    }

    @Test
    fun `every event of a run keeps its rows when the provider's clock has nanoseconds`() {
        // The column keeps microseconds: one instant that rounds up when stored, one that would be cut down.
        listOf(".123456789Z", ".123456001Z").forEach { nanos ->
            tenant = UUID.randomUUID()
            val sameRun = Instant.parse("2026-12-09T10:15:30$nanos")
            record(event("CTRL-A", at = sameRun), event("CTRL-B", at = sameRun))

            assertThat(rows()).describedAs(nanos).isEqualTo(2L)
        }
    }

    @Test
    fun `weaker evidence that passed does not make a question technically verified`() {
        record(event("CTRL-A", strength = EvidenceStrength.SELF_REPORTED))
        record(event("CTRL-B", strength = EvidenceStrength.DOCUMENT_VERIFIED).copy(provider = "external-surface"))

        assertThat(rows()).isEqualTo(2L)
        assertThat(verification("CTRL-A-Q1")).isNull()
        assertThat(verification("CTRL-B-Q1")).isNull()
    }

    @Test
    fun `weaker evidence that failed still shows the problem`() {
        answer("CTRL-A-Q1", "yes")
        record(event("CTRL-A", outcome = EvidenceOutcome.NOT_SATISFIED, strength = EvidenceStrength.DOCUMENT_VERIFIED))

        assertThat(verification("CTRL-A-Q1")!!["status"]).isEqualTo("not-satisfied")
        assertThat(verification("CTRL-A-Q1")!!["conflict"]).isEqualTo(true)
    }

    @Test
    fun `evidence for a control that is not in this assessment is not shown`() {
        // CTRL-C is above this organization's level; ZZ-9 is in no catalogue.
        record(event("CTRL-C", "ZZ-9"))

        assertThat(rows()).isEqualTo(2L)
        assertThat(JsonPath.read<List<Any?>>(detail(), "$.controls[*].questions[*].verification").filterNotNull()).isEmpty()
        assertThat(JsonPath.read<List<String>>(detail(), "$.controls[*].id")).doesNotContain("CTRL-C")
    }

    @Test
    fun `the same event handled twice changes nothing the second time`() {
        val once = event("CTRL-A", "CTRL-B")
        record(once)
        val before = jdbc.queryForList("select id from assessment.evidence where tenant_id = ? order by id", UUID::class.java, tenant)

        record(once)

        assertThat(before).hasSize(2)
        assertThat(jdbc.queryForList("select id from assessment.evidence where tenant_id = ? order by id", UUID::class.java, tenant))
            .isEqualTo(before)
    }

    @Test
    fun `a newer run replaces the provider's older result, and an older one arriving late is ignored`() {
        record(event("CTRL-A", outcome = EvidenceOutcome.NOT_SATISFIED))
        record(event("CTRL-A", at = run.plusSeconds(60)))
        assertThat(rows()).isEqualTo(1L)
        assertThat(verification("CTRL-A-Q1")!!["status"]).isEqualTo("verified")

        record(event("CTRL-A", outcome = EvidenceOutcome.NOT_SATISFIED, at = run.minusSeconds(60)))

        assertThat(rows()).isEqualTo(1L)
        assertThat(verification("CTRL-A-Q1")!!["status"]).isEqualTo("verified")
    }

    @Test
    fun `a newer run drops old passes it does not repeat, but keeps a failure it does not answer`() {
        answer("CTRL-B-Q1", "yes")
        record(event("CTRL-A"), event("CTRL-B", outcome = EvidenceOutcome.NOT_SATISFIED))
        assertThat(verification("CTRL-B-Q1")!!["conflict"]).isEqualTo(true)

        record(event("CTRL-D", at = run.plusSeconds(60)))

        assertThat(verification("CTRL-A-Q1")).isNull()
        assertThat(verification("CTRL-B-Q1")!!["conflict"]).isEqualTo(true)
        assertThat(verification("CTRL-D-Q1")!!["status"]).isEqualTo("verified")

        record(event("CTRL-B", at = run.plusSeconds(120)))

        assertThat(verification("CTRL-B-Q1")!!["status"]).isEqualTo("verified")
        assertThat(verification("CTRL-D-Q1")).isNull()
    }

    @Test
    fun `another provider's newer run leaves this provider's results alone`() {
        record(event("CTRL-A"))
        record(event("CTRL-B", at = run.plusSeconds(60)).copy(provider = "external-surface"))

        assertThat(rows()).isEqualTo(2L)
        assertThat(verification("CTRL-A-Q1")!!["status"]).isEqualTo("verified")
    }

    @Test
    fun `one failing result of a run is enough for the control to be not satisfied`() {
        record(event("CTRL-A"), event("CTRL-A", outcome = EvidenceOutcome.NOT_SATISFIED))

        assertThat(verification("CTRL-A-Q1")!!["status"]).isEqualTo("not-satisfied")
        assertThat(JsonPath.read<List<Any>>(detail(), "$.controls[0].questions[0].verification.evidence")).hasSize(2)
    }

    @Test
    fun `events of one run handled at the same time all land, and the older run is gone`() {
        record(event("CTRL-A"), event("CTRL-B"), event("CTRL-D"))
        val newer = listOf("CTRL-A", "CTRL-B", "CTRL-D").map { event(it, outcome = EvidenceOutcome.NOT_SATISFIED, at = run.plusSeconds(60)) }

        val start = CyclicBarrier(newer.size)
        val pool = Executors.newFixedThreadPool(newer.size)
        try {
            newer.map { e -> pool.submit { start.await(); recorder.record(e) } }.forEach { it.get(WAIT_MILLIS, TimeUnit.MILLISECONDS) }
        } finally {
            pool.shutdownNow()
        }

        assertThat(jdbc.queryForList(
            "select outcome from assessment.evidence where tenant_id = ?", String::class.java, tenant,
        )).containsExactlyInAnyOrder("NOT_SATISFIED", "NOT_SATISFIED", "NOT_SATISFIED")
    }
}

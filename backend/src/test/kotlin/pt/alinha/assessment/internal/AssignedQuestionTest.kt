package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.core.tenant.TenantContext
import pt.alinha.organization.api.TaskStatus
import pt.alinha.pluginapi.TenantId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val ASSESSMENTS = "/api/assessment/assessments"
private const val TASK_TYPE = "assessment-question"
private const val LOCK_WAIT_SECONDS = 30L
private const val BLOCKED_FOR_MILLIS = 500L

/** Important entity: nis2-qnrcs v2 cut to substantial, so CTRL-A, CTRL-B and CTRL-D (3 questions). */
private const val IMPORTANT_SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/**
 * assessment#37: an analyst never opens the whole assessment. They read and answer only the questions delegated to
 * them, i.e. with an open `assessment-question` task whose reference is `<assessmentId>/<questionId>`.
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class AssignedQuestionTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var tasks: FakeTaskApi
    @Autowired private lateinit var assessmentRows: AssessmentRepository
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var transactions: PlatformTransactionManager

    private lateinit var tenant: UUID
    private lateinit var analystSub: String
    private lateinit var id: String
    private val responsible get() = "responsible.${UUID.randomUUID()}.$tenant"
    private val analyst get() = "analyst.$analystSub.$tenant"

    @BeforeEach
    fun assessmentWithOneDelegatedQuestion() {
        tenant = UUID.randomUUID()
        analystSub = UUID.randomUUID().toString()
        scopes.declare(tenant, IMPORTANT_SCOPE)
        val body = mvc.post(ASSESSMENTS) {
            header("Authorization", "Bearer $responsible")
            contentType = MediaType.APPLICATION_JSON
            content = """{"framework": "nis2-qnrcs"}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        id = JsonPath.read(body, "$.id")
        tasks.delegate(tenant, TASK_TYPE, "$id/CTRL-A-Q1", analystSub)
    }

    private fun question(questionId: String, token: String = analyst): ResultActionsDsl =
        mvc.get("$ASSESSMENTS/$id/assigned-questions/$questionId") { header("Authorization", "Bearer $token") }

    private fun answer(questionId: String, value: String, token: String = analyst, version: Int? = null): ResultActionsDsl =
        mvc.put("$ASSESSMENTS/$id/assigned-questions/$questionId/answer") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = if (version == null) """{"answer": "$value"}""" else """{"answer": "$value", "version": $version}"""
        }

    private fun answerRows(): Long =
        jdbc.queryForObject("select count(*) from assessment.answer where tenant_id = ?", Long::class.java, tenant)!!

    private fun auditActions(): List<String> = jdbc.queryForList(
        "select action from audit.audit_event where entity_id = ? order by occurred_at, id", String::class.java, id,
    ).requireNoNulls()

    @Test
    fun `an analyst cannot list or open the whole assessment, nor answer through it`() {
        mvc.get(ASSESSMENTS) { header("Authorization", "Bearer $analyst") }.andExpect { status { isForbidden() } }
        mvc.get("$ASSESSMENTS/$id") { header("Authorization", "Bearer $analyst") }.andExpect { status { isForbidden() } }
        mvc.put("$ASSESSMENTS/$id/answers/CTRL-A-Q1") {
            header("Authorization", "Bearer $analyst")
            contentType = MediaType.APPLICATION_JSON
            content = """{"answer": "yes"}"""
        }.andExpect { status { isForbidden() } }
        assertThat(answerRows()).isZero()
    }

    @Test
    fun `an analyst reads the question delegated to them, with its control and saved answer`() {
        question("CTRL-A-Q1").andExpect {
            status { isOk() }
            jsonPath("$.assessmentId") { value(id) }
            jsonPath("$.framework") { value("nis2-qnrcs") }
            jsonPath("$.status") { value("draft") }
            jsonPath("$.control.id") { value("CTRL-A") }
            jsonPath("$.control.technical") { exists() }
            jsonPath("$.question.id") { value("CTRL-A-Q1") }
            jsonPath("$.question.options") { isArray() }
            jsonPath("$.question.answer") { value(null as Any?) }
            // Nothing of the rest of the assessment.
            jsonPath("$.controls") { doesNotExist() }
            jsonPath("$.progress") { doesNotExist() }
        }
    }

    @Test
    fun `an analyst answers the question delegated to them, audited like any answer`() {
        answer("CTRL-A-Q1", "partial").andExpect {
            status { isOk() }
            jsonPath("$.questionId") { value("CTRL-A-Q1") }
            jsonPath("$.answer") { value("partial") }
        }

        question("CTRL-A-Q1").andExpect { jsonPath("$.question.answer") { value("partial") } }
        assertThat(auditActions()).containsExactly("assessment.started", "assessment.answer.saved")
    }

    @Test
    fun `a stale save of a delegated question is refused, like any answer`() {
        answer("CTRL-A-Q1", "partial", version = 0).andExpect {
            status { isOk() }
            jsonPath("$.version") { value(1) }
        }
        question("CTRL-A-Q1").andExpect { jsonPath("$.question.version") { value(1) } }

        answer("CTRL-A-Q1", "no", version = 0).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ANSWER_CHANGED") }
            jsonPath("$.answer") { value("partial") }
            jsonPath("$.version") { value(1) }
        }
        question("CTRL-A-Q1").andExpect { jsonPath("$.question.answer") { value("partial") } }
    }

    @Test
    fun `a question not delegated to the analyst is not found, and nothing is saved`() {
        question("CTRL-B-Q1").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("QUESTION_NOT_ASSIGNED") }
        }
        answer("CTRL-B-Q1", "yes").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("QUESTION_NOT_ASSIGNED") }
        }
        assertThat(answerRows()).isZero()
        assertThat(auditActions()).containsExactly("assessment.started")
    }

    @Test
    fun `a question delegated to another analyst is not found`() {
        val other = "analyst.${UUID.randomUUID()}.$tenant"

        question("CTRL-A-Q1", token = other).andExpect { status { isNotFound() } }
        answer("CTRL-A-Q1", "yes", token = other).andExpect { status { isNotFound() } }
        assertThat(answerRows()).isZero()
    }

    @Test
    fun `an answer waiting for the assessment lock is refused if its task was taken away meanwhile`() {
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            // Another answer (or the submit) holds the assessment's row lock.
            val holder = pool.submit {
                tenants.runAs(TenantId(tenant)) {
                    TransactionTemplate(transactions).executeWithoutResult {
                        assessmentRows.findForUpdateById(UUID.fromString(id))
                        locked.countDown()
                        release.await(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)
                    }
                }
            }
            assertThat(locked.await(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()
            val saving = pool.submit<Int> { answer("CTRL-A-Q1", "yes").andReturn().response.status }
            Thread.sleep(BLOCKED_FOR_MILLIS)
            assertThat(saving.isDone).describedAs("the answer must wait for the row lock").isFalse()

            // The Designated Officer takes the question back while the answer waits.
            // The test context binds a mock request to this thread, and runAs refuses to run inside a request.
            RequestContextHolder.resetRequestAttributes()
            tenants.runAs(TenantId(tenant)) { tasks.unassign(TASK_TYPE, "$id/CTRL-A-Q1") }
            release.countDown()
            holder.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)

            assertThat(saving.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(404)
        } finally {
            release.countDown()
            pool.shutdown()
        }
        assertThat(answerRows()).isZero()
        assertThat(auditActions()).doesNotContain("assessment.answer.saved")
    }

    @Test
    fun `a task that is done no longer opens the question`() {
        tasks.delegate(tenant, TASK_TYPE, "$id/CTRL-A-Q1", analystSub, TaskStatus.DONE)

        question("CTRL-A-Q1").andExpect { status { isNotFound() } }
        answer("CTRL-A-Q1", "yes").andExpect { status { isNotFound() } }
    }

    @Test
    fun `a task of another kind of work does not count`() {
        tasks.delegate(tenant, "asset-registration", "$id/CTRL-B-Q1", analystSub)

        question("CTRL-B-Q1").andExpect { status { isNotFound() } }
    }

    @Test
    fun `the same task in another organization does not count`() {
        val otherTenant = UUID.randomUUID()
        tasks.delegate(otherTenant, TASK_TYPE, "$id/CTRL-B-Q1", analystSub)

        question("CTRL-B-Q1").andExpect { status { isNotFound() } }
    }

    @Test
    fun `a delegated question above the assessment's level is not part of it`() {
        tasks.delegate(tenant, TASK_TYPE, "$id/CTRL-C-Q1", analystSub)

        question("CTRL-C-Q1").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("QUESTION_NOT_IN_ASSESSMENT") }
        }
    }

    @Test
    fun `answers to a delegated question are frozen after submit`() {
        jdbc.update("update assessment.assessment set status = 'SUBMITTED' where id = ?::uuid", id)

        answer("CTRL-A-Q1", "yes").andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_EDITABLE") }
        }
    }

    @Test
    fun `the delegated-question endpoints are the analyst's only`() {
        val consultant = "consultant.${UUID.randomUUID()}.$tenant"
        for (token in listOf(responsible, consultant)) {
            mvc.get("$ASSESSMENTS/$id/assigned-questions/CTRL-A-Q1") {
                header("Authorization", "Bearer $token")
                if (token == consultant) header("X-Alinha-Tenant", tenant.toString())
            }.andExpect { status { isForbidden() } }
            mvc.put("$ASSESSMENTS/$id/assigned-questions/CTRL-A-Q1/answer") {
                header("Authorization", "Bearer $token")
                if (token == consultant) header("X-Alinha-Tenant", tenant.toString())
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "yes"}"""
            }.andExpect { status { isForbidden() } }
        }
    }
}

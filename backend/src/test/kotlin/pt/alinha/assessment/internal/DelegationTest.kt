package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.core.tenant.TenantContext
import pt.alinha.organization.api.TaskStatus
import pt.alinha.organization.api.TaskView
import pt.alinha.pluginapi.TenantId
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"
private const val TASK_TYPE = "assessment-question"

/** Important entity: nis2-qnrcs v2 cut to substantial, so CTRL-A, CTRL-B and CTRL-D (3 questions). */
private const val IMPORTANT_SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/**
 * assessment#4: the Designated Officer delegates questions to the organization's analysts. A delegation is a task of
 * the organization plugin ([FakeTaskApi] here), the one [AssignedQuestionService] checks.
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class DelegationTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var tasks: FakeTaskApi
    @Autowired private lateinit var team: FakeTenantMembership
    @Autowired private lateinit var tenants: TenantContext

    private lateinit var tenant: UUID
    private lateinit var officerSub: String
    private lateinit var analystSub: String
    private lateinit var id: String
    private val officer get() = "responsible.$officerSub.$tenant"
    private val analyst get() = "analyst.$analystSub.$tenant"

    @BeforeEach
    fun assessmentAndTeam() {
        tenant = UUID.randomUUID()
        officerSub = UUID.randomUUID().toString()
        analystSub = UUID.randomUUID().toString()
        team.add(tenant, officerSub, "responsible")
        team.add(tenant, analystSub, "analyst")
        scopes.declare(tenant, IMPORTANT_SCOPE)
        id = start(tenant, officer)
    }

    private fun start(tenant: UUID, token: String): String {
        scopes.declare(tenant, IMPORTANT_SCOPE)
        val body = mvc.post(ASSESSMENTS) {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"framework": "nis2-qnrcs"}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        return JsonPath.read(body, "$.id")
    }

    private fun delegate(
        questionId: String,
        assignee: String = analystSub,
        token: String = officer,
        assessment: String = id,
        dueDate: String? = null,
    ): ResultActionsDsl = mvc.put("$ASSESSMENTS/$assessment/delegations/$questionId") {
        header("Authorization", "Bearer $token")
        contentType = MediaType.APPLICATION_JSON
        content = if (dueDate == null) """{"assigneeId": "$assignee"}""" else """{"assigneeId": "$assignee", "dueDate": "$dueDate"}"""
    }

    private fun undelegate(questionId: String, token: String = officer, assessment: String = id): ResultActionsDsl =
        mvc.delete("$ASSESSMENTS/$assessment/delegations/$questionId") { header("Authorization", "Bearer $token") }

    private fun delegations(token: String = officer): ResultActionsDsl =
        mvc.get("$ASSESSMENTS/$id/delegations") { header("Authorization", "Bearer $token") }

    private fun questionTasks(of: UUID = tenant): List<TaskView> =
        asTenant(of) { tasks.tasks(TASK_TYPE) }

    /** The test context binds a mock request to this thread, and runAs refuses to run inside a request. */
    private fun <T> asTenant(of: UUID, block: () -> T): T {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(of), block)
    }

    private fun auditEntries(): List<Map<String, Any?>> = jdbc.queryForList(
        "select action, actor, details::text as details from audit.audit_event where entity_id = ? order by occurred_at, id",
        id,
    )

    private fun auditActions(): List<String> = auditEntries().map { it["action"] as String }

    @Test
    fun `delegating a question asks the task API for exactly one task for that analyst, with a link to the question`() {
        delegate("CTRL-A-Q1", dueDate = "2026-12-20").andExpect {
            status { isOk() }
            jsonPath("$.questionId") { value("CTRL-A-Q1") }
            jsonPath("$.assigneeId") { value(analystSub) }
            jsonPath("$.dueDate") { value("2026-12-20") }
            jsonPath("$.status") { value("open") }
        }

        val task = questionTasks().single()
        assertThat(task.reference).isEqualTo("$id/CTRL-A-Q1")
        assertThat(task.assigneeId).isEqualTo(analystSub)
        assertThat(task.link).isEqualTo("assessment/$id/questions/CTRL-A-Q1")
        assertThat(task.typeLabel).isEqualTo("Pergunta da avaliação")
        assertThat(task.title).startsWith("Responder a uma pergunta sobre: ")
    }

    @Test
    fun `the analyst then reads and answers it, and the officer sees the answer as theirs`() {
        delegate("CTRL-A-Q1").andExpect { status { isOk() } }

        mvc.get("$ASSESSMENTS/$id/assigned-questions/CTRL-A-Q1") { header("Authorization", "Bearer $analyst") }
            .andExpect { status { isOk() } }
        mvc.put("$ASSESSMENTS/$id/assigned-questions/CTRL-A-Q1/answer") {
            header("Authorization", "Bearer $analyst")
            contentType = MediaType.APPLICATION_JSON
            content = """{"answer": "partial"}"""
        }.andExpect { status { isOk() } }

        mvc.get("$ASSESSMENTS/$id") { header("Authorization", "Bearer $officer") }.andExpect {
            jsonPath("$.controls[0].questions[0].id") { value("CTRL-A-Q1") }
            jsonPath("$.controls[0].questions[0].answer") { value("partial") }
            jsonPath("$.controls[0].questions[0].answeredBy") { value(analystSub) }
        }
        val saved = auditEntries().single { it["action"] == "assessment.answer.saved" }
        assertThat(saved["actor"]).isEqualTo(analystSub)
    }

    @Test
    fun `an answer by the officer is theirs`() {
        mvc.put("$ASSESSMENTS/$id/answers/CTRL-A-Q1") {
            header("Authorization", "Bearer $officer")
            contentType = MediaType.APPLICATION_JSON
            content = """{"answer": "yes"}"""
        }.andExpect { status { isOk() } }

        mvc.get("$ASSESSMENTS/$id") { header("Authorization", "Bearer $officer") }.andExpect {
            jsonPath("$.controls[0].questions[0].answeredBy") { value(officerSub) }
        }
    }

    @Test
    fun `delegating is audited on the assessment with the question and task ids only`() {
        delegate("CTRL-A-Q1", dueDate = "2026-12-20").andExpect { status { isOk() } }

        val entry = auditEntries().single { it["action"] == "assessment.question.delegated" }
        assertThat(entry["actor"]).isEqualTo(officerSub)
        val details = entry["details"] as String
        assertThat(details).contains("CTRL-A-Q1", questionTasks().single().id.toString())
        assertThat(details).doesNotContain(analystSub)
        assertThat(details).doesNotContain("dueDate", "2026-12-20")
    }

    @Test
    fun `the same delegation again changes nothing and records nothing`() {
        delegate("CTRL-A-Q1").andExpect { status { isOk() } }
        delegate("CTRL-A-Q1").andExpect { status { isOk() } }

        assertThat(questionTasks()).hasSize(1)
        assertThat(auditActions().count { it == "assessment.question.delegated" }).isEqualTo(1)
    }

    @Test
    fun `delegating to another analyst takes the question away from the first`() {
        val second = UUID.randomUUID().toString()
        team.add(tenant, second, "analyst")
        delegate("CTRL-A-Q1").andExpect { status { isOk() } }

        delegate("CTRL-A-Q1", assignee = second).andExpect { status { isOk() } }

        assertThat(questionTasks().single().assigneeId).isEqualTo(second)
        mvc.get("$ASSESSMENTS/$id/assigned-questions/CTRL-A-Q1") { header("Authorization", "Bearer $analyst") }
            .andExpect { status { isNotFound() } }
    }

    @ParameterizedTest
    @ValueSource(strings = ["officer", "unknown", "other-tenant-analyst"])
    fun `delegating to someone who is not an analyst of this organization is refused`(who: String) {
        val assignee = when (who) {
            "officer" -> officerSub
            "unknown" -> UUID.randomUUID().toString()
            else -> UUID.randomUUID().toString().also { team.add(UUID.randomUUID(), it, "analyst") }
        }

        delegate("CTRL-A-Q1", assignee = assignee).andExpect {
            status { isUnprocessableContent() }
            jsonPath("$.code") { value("VALIDATION_FAILED") }
            jsonPath("$.errors[0].field") { value("assigneeId") }
        }
        assertThat(questionTasks()).isEmpty()
        assertThat(auditActions()).containsExactly("assessment.started")
    }

    @Test
    fun `when the team cannot be read, the core's 503 reaches the client with its code and wait`() {
        team.unavailable = true
        try {
            delegate("CTRL-A-Q1").andExpect {
                status { isServiceUnavailable() }
                jsonPath("$.code") { value("IDENTITY_UNAVAILABLE") }
                header { string("Retry-After", "30") }
            }
        } finally {
            team.unavailable = false
        }
        assertThat(questionTasks()).isEmpty()
        assertThat(auditActions()).containsExactly("assessment.started")
    }

    @Test
    fun `a question that is not in this assessment cannot be delegated`() {
        delegate("CTRL-C-Q1").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("QUESTION_NOT_IN_ASSESSMENT") }
        }
        assertThat(questionTasks()).isEmpty()
    }

    @Test
    fun `submitting removes the analysts' open question tasks, audited, and keeps the done ones`() {
        delegate("CTRL-A-Q1").andExpect { status { isOk() } }
        delegate("CTRL-B-Q1").andExpect { status { isOk() } }
        asTenant(tenant) { tasks.complete(TASK_TYPE, "$id/CTRL-B-Q1") }
        val detail = mvc.get("$ASSESSMENTS/$id") { header("Authorization", "Bearer $officer") }
            .andReturn().response.contentAsString
        JsonPath.read<List<String>>(detail, "$.controls[*].questions[*].id").forEach { question ->
            mvc.put("$ASSESSMENTS/$id/answers/$question") {
                header("Authorization", "Bearer $officer")
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "yes"}"""
            }.andExpect { status { isOk() } }
        }

        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", "Bearer $officer") }.andExpect { status { isOk() } }

        assertThat(questionTasks().map { it.reference }).containsExactly("$id/CTRL-B-Q1")
        val takenBack = auditEntries().filter { it["action"] == "assessment.question.undelegated" }
        assertThat(takenBack.single()["details"] as String).contains("CTRL-A-Q1").doesNotContain(analystSub)
    }

    @Test
    fun `a submitted assessment gets no new delegation`() {
        jdbc.update("update assessment.assessment set status = 'SUBMITTED' where id = ?", UUID.fromString(id))

        delegate("CTRL-A-Q1").andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_EDITABLE") }
        }
        assertThat(questionTasks()).isEmpty()
    }

    @Test
    fun `taking a question back removes its task, and the analyst can no longer open it`() {
        delegate("CTRL-A-Q1").andExpect { status { isOk() } }
        val taskId = questionTasks().single().id

        undelegate("CTRL-A-Q1").andExpect { status { isNoContent() } }
        undelegate("CTRL-A-Q1").andExpect { status { isNoContent() } }

        assertThat(questionTasks()).isEmpty()
        mvc.get("$ASSESSMENTS/$id/assigned-questions/CTRL-A-Q1") { header("Authorization", "Bearer $analyst") }
            .andExpect { status { isNotFound() } }
        val taken = auditEntries().filter { it["action"] == "assessment.question.undelegated" }
        assertThat(taken).hasSize(1)
        assertThat(taken.single()["details"] as String).contains("CTRL-A-Q1", taskId.toString()).doesNotContain(analystSub)
    }

    @Test
    fun `the officer lists this assessment's delegations, open and done`() {
        delegate("CTRL-A-Q1").andExpect { status { isOk() } }
        delegate("CTRL-B-Q1").andExpect { status { isOk() } }
        asTenant(tenant) { tasks.complete(TASK_TYPE, "$id/CTRL-B-Q1") }
        // A task of the same type for another assessment of the organization is not listed.
        tasks.delegate(tenant, TASK_TYPE, "${UUID.randomUUID()}/CTRL-A-Q1", analystSub)

        delegations().andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(2) }
            jsonPath("$[0].questionId") { value("CTRL-A-Q1") }
            jsonPath("$[0].status") { value("open") }
            jsonPath("$[1].questionId") { value("CTRL-B-Q1") }
            jsonPath("$[1].status") { value("done") }
        }
    }

    @Test
    fun `an assessment of another organization is not found, and nothing is written`() {
        val otherTenant = UUID.randomUUID()
        val otherOfficer = "responsible.${UUID.randomUUID()}.$otherTenant"
        val other = start(otherTenant, otherOfficer)

        delegate("CTRL-A-Q1", assessment = other).andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_FOUND") }
        }
        undelegate("CTRL-A-Q1", assessment = other).andExpect { status { isNotFound() } }
        mvc.get("$ASSESSMENTS/$other/delegations") { header("Authorization", "Bearer $officer") }
            .andExpect { status { isNotFound() } }

        assertThat(questionTasks()).isEmpty()
        assertThat(questionTasks(otherTenant)).isEmpty()
        assertThat(
            jdbc.queryForObject(
                "select count(*) from audit.audit_event where entity_id = ? and action like 'assessment.question.%'",
                Long::class.java, other,
            ),
        ).isZero()
    }

    @ParameterizedTest
    @ValueSource(strings = ["analyst", "consultant"])
    fun `only the Designated Officer delegates`(role: String) {
        val token = "$role.${UUID.randomUUID()}.$tenant"

        delegations(token).andExpect { status { isForbidden() } }
        delegate("CTRL-A-Q1", token = token).andExpect { status { isForbidden() } }
        undelegate("CTRL-A-Q1", token = token).andExpect { status { isForbidden() } }
        assertThat(questionTasks()).isEmpty()
    }

    @Test
    fun `an analyst cannot submit the assessment or read its results`() {
        delegate("CTRL-A-Q1").andExpect { status { isOk() } }

        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", "Bearer $analyst") }
            .andExpect { status { isForbidden() } }
        mvc.get("$ASSESSMENTS/$id/results") { header("Authorization", "Bearer $analyst") }
            .andExpect { status { isForbidden() } }
    }

    @Test
    fun `a task done is reopened when the question is delegated again`() {
        delegate("CTRL-A-Q1").andExpect { status { isOk() } }
        asTenant(tenant) { tasks.complete(TASK_TYPE, "$id/CTRL-A-Q1") }

        delegate("CTRL-A-Q1").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("open") }
        }
        assertThat(questionTasks().single().status).isEqualTo(TaskStatus.OPEN)
    }
}

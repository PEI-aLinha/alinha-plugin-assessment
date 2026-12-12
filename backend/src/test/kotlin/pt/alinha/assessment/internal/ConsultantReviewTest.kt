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
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import pt.alinha.assessment.events.AssessmentReturned
import java.util.UUID

private const val BASE = "/api/assessment/assessments"
private const val ACTION_TASK = "assessment-roadmap-action"

/** The consultant's workflow (item 15): return to the client, comment on a control, assign and remind. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
@RecordApplicationEvents
class ConsultantReviewTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var events: ApplicationEvents
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var members: FakeTenantMembership
    @Autowired private lateinit var tasks: FakeTaskApi

    private lateinit var org: AssessmentDriver
    private val analyst = UUID.randomUUID().toString()

    @BeforeEach
    fun organization() {
        org = AssessmentDriver(mvc, UUID.randomUUID())
        scopes.declare(org.tenant, THREE_CONTROLS_SCOPE)
        members.add(org.tenant, org.officerSub, "responsible")
        members.add(org.tenant, analyst, "analyst")
    }

    private fun evaluated(): String = org.answered("A" to "no", "B" to "yes", "D" to "yes").also(org::submit)

    private fun giveBack(id: String, body: String, token: String = org.consultant): ResultActionsDsl =
        mvc.post("$BASE/$id/return") {
            header("Authorization", "Bearer $token")
            if (token == org.consultant) header("X-Alinha-Tenant", org.tenant.toString())
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun comment(id: String, body: String, token: String = org.consultant): ResultActionsDsl =
        mvc.post("$BASE/$id/comments") {
            header("Authorization", "Bearer $token")
            if (token == org.consultant) header("X-Alinha-Tenant", org.tenant.toString())
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun comments(id: String, token: String = org.consultant): String =
        mvc.get("$BASE/$id/comments") {
            header("Authorization", "Bearer $token")
            if (token == org.consultant) header("X-Alinha-Tenant", org.tenant.toString())
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString

    private fun status(id: String) =
        jdbc.queryForObject("select status from assessment.assessment where id = ?::uuid", String::class.java, id)

    private fun count(table: String, id: String) = jdbc.queryForObject(
        "select count(*) from assessment.$table where assessment_id = ?::uuid", Int::class.java, id,
    )

    @Test
    fun `the consultant returns an evaluated assessment with a comment and the client can answer and submit again`() {
        val id = evaluated()

        giveBack(id, """{"comment": "Reveja a resposta sobre cópias de segurança."}""").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("draft") }
        }

        assertThat(status(id)).isEqualTo("DRAFT")
        assertThat(count("result", id)).isZero()
        assertThat(count("roadmap", id)).isZero()
        assertThat(events.stream(AssessmentReturned::class.java).filter { it.assessmentId.toString() == id }.count()).isEqualTo(1)
        val audited = jdbc.queryForList(
            "select details::text from audit.audit_event where entity_id = ? and action = 'assessment.returned'",
            String::class.java, id,
        )
        assertThat(audited).hasSize(1)
        assertThat(audited.single()).doesNotContain("cópias")
        // The client reads the reason in the thread, and can change the answer and submit again.
        val thread = comments(id, org.officer)
        assertThat(JsonPath.read<String>(thread, "$[0].kind")).isEqualTo("returned")
        assertThat(JsonPath.read<String>(thread, "$[0].side")).isEqualTo("consultant")
        assertThat(JsonPath.read<String>(thread, "$[0].body")).contains("cópias")
        mvc.put("$BASE/$id/answers/CTRL-A-Q1") {
            header("Authorization", "Bearer ${org.officer}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"answer": "yes"}"""
        }.andExpect { status { isOk() } }
        org.submit(id)
        assertThat(status(id)).isEqualTo("EVALUATED")
        assertThat(count("roadmap", id)).isEqualTo(1)
    }

    @Test
    fun `only an evaluated assessment can be returned, and it needs a comment`() {
        val draft = org.answered("A" to "no", "B" to "yes", "D" to "yes")
        giveBack(draft, """{"comment": "x"}""").andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_RETURNABLE") }
        }
        org.submit(draft)
        val id = draft
        giveBack(id, """{"comment": "  "}""").andExpect {
            status { isUnprocessableContent() }
            jsonPath("$.errors[0].field") { value("comment") }
        }
        org.validate(id)
        giveBack(id, """{"comment": "tarde"}""").andExpect { status { isConflict() } }
    }

    @Test
    fun `the client cannot return an assessment`() {
        val id = evaluated()
        giveBack(id, """{"comment": "x"}""", org.officer).andExpect { status { isForbidden() } }
        assertThat(status(id)).isEqualTo("EVALUATED")
    }

    @Test
    fun `both sides comment on a control and read the same thread, audited without the text`() {
        val id = evaluated()

        comment(id, """{"controlId": "CTRL-A", "body": "Falta o registo de acessos."}""")
            .andExpect { status { isCreated() }; jsonPath("$.side") { value("consultant") } }
        comment(id, """{"controlId": "CTRL-A", "questionId": "CTRL-A-Q1", "body": "Vamos tratar disto."}""", org.officer)
            .andExpect { status { isCreated() }; jsonPath("$.side") { value("client") } }

        listOf(org.consultant, org.officer).forEach { token ->
            val thread = comments(id, token)
            assertThat(JsonPath.read<List<String>>(thread, "$[*].body"))
                .containsExactly("Falta o registo de acessos.", "Vamos tratar disto.")
            assertThat(JsonPath.read<String>(thread, "$[1].questionId")).isEqualTo("CTRL-A-Q1")
        }
        val audited = jdbc.queryForList(
            "select details::text from audit.audit_event where entity_id = ? and action = 'assessment.comment.added'",
            String::class.java, id,
        )
        assertThat(audited).hasSize(2)
        assertThat(audited.joinToString()).contains("CTRL-A").doesNotContain("registo")
    }

    @Test
    fun `a comment needs text and a control of the assessment, and an analyst cannot comment`() {
        val id = evaluated()
        comment(id, """{"controlId": "CTRL-A", "body": ""}""").andExpect { status { isUnprocessableContent() } }
        comment(id, """{"controlId": "NOPE", "body": "x"}""").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("COMMENT_TARGET_NOT_FOUND") }
        }
        comment(id, """{"body": "x"}""", "analyst.$analyst.${org.tenant}").andExpect { status { isForbidden() } }
    }

    @Test
    fun `comments of one organization are not visible to another`() {
        val id = evaluated()
        comment(id, """{"body": "Só para nós."}""").andExpect { status { isCreated() } }
        val other = AssessmentDriver(mvc, UUID.randomUUID())
        mvc.get("$BASE/$id/comments") { header("Authorization", "Bearer ${other.officer}") }
            .andExpect { status { isNotFound() } }
    }

    private fun assign(action: String, body: String, token: String = org.consultant): ResultActionsDsl =
        mvc.put("/api/assessment/roadmap/actions/$action/assignment") {
            header("Authorization", "Bearer $token")
            if (token == org.consultant) header("X-Alinha-Tenant", org.tenant.toString())
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun validatedAction(): String {
        org.validate(evaluated())
        return JsonPath.read(
            mvc.get("/api/assessment/roadmap") {
                header("Authorization", "Bearer ${org.consultant}")
                header("X-Alinha-Tenant", org.tenant.toString())
            }.andReturn().response.contentAsString,
            "$.actions[0].id",
        )
    }

    @Test
    fun `the consultant assigns an action to a person of the client and reminds them once a day`() {
        val action = validatedAction()

        assign(action, """{"assigneeId": "$analyst", "dueDate": "2027-03-01"}""").andExpect {
            status { isOk() }
            jsonPath("$.assigneeId") { value(analyst) }
            jsonPath("$.status") { value("todo") }
        }
        val remind = {
            mvc.post("/api/assessment/roadmap/actions/$action/remind") {
                header("Authorization", "Bearer ${org.consultant}")
                header("X-Alinha-Tenant", org.tenant.toString())
            }
        }
        remind().andExpect { status { isOk() }; jsonPath("$.result") { value("sent") } }
        remind().andExpect { status { isConflict() }; jsonPath("$.code") { value("REMINDER_TOO_SOON") } }
        assertThat(tasks.reminders).contains(ACTION_TASK to action)
    }

    @Test
    fun `the consultant lists the people an action can go to, and the client cannot`() {
        mvc.get("/api/assessment/roadmap/assignees") {
            header("Authorization", "Bearer ${org.consultant}")
            header("X-Alinha-Tenant", org.tenant.toString())
        }.andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(2) }
            jsonPath("$[?(@.id == '$analyst')].role") { value("analyst") }
        }
        mvc.get("/api/assessment/roadmap/assignees") { header("Authorization", "Bearer ${org.officer}") }
            .andExpect { status { isForbidden() } }
    }

    @Test
    fun `an action without an assignee cannot be reminded, and the client cannot use the consultant's endpoints`() {
        val action = validatedAction()
        mvc.post("/api/assessment/roadmap/actions/$action/remind") {
            header("Authorization", "Bearer ${org.consultant}")
            header("X-Alinha-Tenant", org.tenant.toString())
        }.andExpect { status { isConflict() }; jsonPath("$.code") { value("NOBODY_TO_REMIND") } }
        assign(action, """{"assigneeId": "$analyst"}""", org.officer).andExpect { status { isForbidden() } }
        assign(action, """{"assigneeId": "someone-else"}""").andExpect { status { isUnprocessableContent() } }
    }
}

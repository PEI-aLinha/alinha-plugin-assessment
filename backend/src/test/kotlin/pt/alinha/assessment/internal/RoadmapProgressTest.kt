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
import pt.alinha.core.tenant.CorrelationContext
import pt.alinha.core.tenant.TenantContext
import pt.alinha.organization.api.TaskStatus
import pt.alinha.organization.api.TaskView
import pt.alinha.organization.events.TaskCancelled
import pt.alinha.organization.events.TaskCompleted
import pt.alinha.pluginapi.TenantId
import java.util.UUID

private const val ACTION_TASK = "assessment-roadmap-action"

/** The client follows up the validated plan: state, assignee and date of each action. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class RoadmapProgressTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var correlation: CorrelationContext
    @Autowired private lateinit var publisher: ApplicationEventPublisher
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

    private fun planned(): String = org.answered("A" to "no", "B" to "yes", "D" to "yes").also(org::submit)

    private fun validatedAction(): String {
        org.validate(planned())
        return actionId()
    }

    private fun roadmap(token: String = org.officer): String =
        mvc.get("/api/assessment/roadmap") {
            header("Authorization", "Bearer $token")
            if (token == org.consultant) header("X-Alinha-Tenant", org.tenant.toString())
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString

    private fun actionId(): String = JsonPath.read(roadmap(org.consultant), "$.actions[0].id")

    private fun progress(action: String, body: String, token: String = org.officer): ResultActionsDsl =
        mvc.put("/api/assessment/roadmap/actions/$action/progress") {
            header("Authorization", "Bearer $token")
            if (token == org.consultant) header("X-Alinha-Tenant", org.tenant.toString())
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun actionTasks(): List<TaskView> {
        // The test listener leaves a mock request on the thread, and runAs refuses to run inside one.
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(org.tenant)) { tasks.tasks(ACTION_TASK) }
    }

    private fun audited(): List<String> = jdbc.queryForList(
        """select details::text from audit.audit_event
           where action = 'roadmap.action.progress' and tenant_id = ? order by occurred_at""",
        String::class.java, org.tenant,
    ).filterNotNull()

    @Test
    fun `a planned action starts to do, without assignee`() {
        validatedAction()

        val body = roadmap()
        assertThat(JsonPath.read<String>(body, "$.actions[0].status")).isEqualTo("todo")
        assertThat(JsonPath.read<Any?>(body, "$.actions[0].assigneeId")).isNull()
    }

    @Test
    fun `assigning with a date gives the assignee a task, and done closes it`() {
        val action = validatedAction()

        progress(action, """{"status": "in-progress", "assigneeId": "$analyst", "dueDate": "2027-02-01"}""").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("in-progress") }
            jsonPath("$.assigneeId") { value(analyst) }
            jsonPath("$.dueOn") { value("2027-02-01") }
        }
        val task = actionTasks().single()
        assertThat(task.reference).isEqualTo(action)
        assertThat(task.assigneeId).isEqualTo(analyst)
        assertThat(task.dueDate.toString()).isEqualTo("2027-02-01")
        assertThat(task.status).isEqualTo(TaskStatus.OPEN)
        // The analyst has no access to the plan page.
        assertThat(task.link).isNull()

        progress(action, """{"status": "done", "assigneeId": "$analyst", "dueDate": "2027-02-01"}""")
            .andExpect { status { isOk() } }
        assertThat(actionTasks().single().status).isEqualTo(TaskStatus.DONE)
        assertThat(audited()).hasSize(2)
        assertThat(audited().joinToString()).contains(action).doesNotContain(analyst)
    }

    @Test
    fun `the same request again records nothing, and removing the assignee removes the task`() {
        val action = validatedAction()
        val body = """{"status": "todo", "assigneeId": "${org.officerSub}"}"""
        progress(action, body).andExpect { status { isOk() } }
        progress(action, body).andExpect { status { isOk() } }
        assertThat(audited()).hasSize(1)
        assertThat(actionTasks().single().link).isEqualTo("assessment/roadmap")

        progress(action, """{"status": "todo"}""").andExpect { status { isOk() } }
        assertThat(actionTasks()).isEmpty()
    }

    @Test
    fun `the assignee must be a member of the organization`() {
        val action = validatedAction()

        progress(action, """{"status": "todo", "assigneeId": "${UUID.randomUUID()}"}""").andExpect {
            status { isUnprocessableContent() }
            jsonPath("$.errors[0].field") { value("assigneeId") }
        }
        assertThat(actionTasks()).isEmpty()
    }

    @Test
    fun `an unknown state is refused`() {
        val action = validatedAction()

        progress(action, """{"status": "later"}""").andExpect {
            status { isUnprocessableContent() }
            jsonPath("$.errors[0].field") { value("status") }
        }
    }

    @Test
    fun `before validation the plan cannot be followed up`() {
        planned()

        progress(actionId(), """{"status": "done"}""").andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ROADMAP_UNDER_REVIEW") }
        }
    }

    @Test
    fun `only the responsible person changes it, never another organization`() {
        val action = validatedAction()
        val body = """{"status": "done"}"""

        progress(action, body, org.consultant).andExpect { status { isForbidden() } }
        progress(action, body, "analyst.$analyst.${org.tenant}").andExpect { status { isForbidden() } }
        progress(action, body, "responsible.${UUID.randomUUID()}.${UUID.randomUUID()}").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("ROADMAP_ACTION_NOT_FOUND") }
        }
    }

    @Test
    fun `a new submission cancels the open tasks of the old plan, but not those of proposed actions`() {
        val planned = validatedAction()
        val proposed: String = JsonPath.read(
            mvc.post("/api/assessment/roadmap/actions") {
                header("Authorization", "Bearer ${org.consultant}")
                header("X-Alinha-Tenant", org.tenant.toString())
                contentType = MediaType.APPLICATION_JSON
                content = """{"title": "Rever os acessos dos fornecedores"}"""
            }.andExpect { status { isCreated() } }.andReturn().response.contentAsString,
            "$.id",
        )
        progress(planned, """{"status": "todo", "assigneeId": "$analyst"}""").andExpect { status { isOk() } }
        progress(proposed, """{"status": "todo", "assigneeId": "$analyst"}""").andExpect { status { isOk() } }

        org.submit(org.answered("A" to "no", "B" to "yes", "D" to "yes"))

        assertThat(actionTasks().map { it.reference }).containsExactly(proposed)
        // TaskApi.unassign publishes no event: the plan forgets the assignee itself, audited.
        assertThat(assigneeOf(planned)).isNull()
        assertThat(assigneeOf(proposed)).isEqualTo(analyst)
        assertThat(
            jdbc.queryForObject(
                "select count(*) from audit.audit_event where tenant_id = ? and action = 'roadmap.action.progress' " +
                    "and details ->> 'actionId' = ? and details ->> 'fields' like '%assigneeId%'",
                Int::class.java, org.tenant, planned,
            ),
        ).isEqualTo(2)
    }

    private fun assigneeOf(action: String): String? = jdbc.queryForObject(
        "select assignee_id from assessment.roadmap_action where id = ?::uuid", String::class.java, action,
    )

    @Test
    fun `the assignee marking the task as done closes the action, and cancelling it takes the assignee off`() {
        val action = validatedAction()
        progress(action, """{"status": "todo", "assigneeId": "$analyst"}""").andExpect { status { isOk() } }
        val task = actionTasks().single()
        RequestContextHolder.resetRequestAttributes()

        tenants.runAs(TenantId(org.tenant)) {
            tasks.complete(ACTION_TASK, action)
            publisher.publishEvent(
                TaskCompleted(tenants.current(), correlation.current(), task.id, ACTION_TASK, action, analyst),
            )
        }
        assertThat(JsonPath.read<String>(roadmap(), "$.actions[0].status")).isEqualTo("done")

        RequestContextHolder.resetRequestAttributes()
        tenants.runAs(TenantId(org.tenant)) {
            publisher.publishEvent(
                TaskCancelled(tenants.current(), correlation.current(), task.id, ACTION_TASK, action, analyst),
            )
        }
        assertThat(JsonPath.read<Any?>(roadmap(), "$.actions[0].assigneeId")).isNull()
    }
}

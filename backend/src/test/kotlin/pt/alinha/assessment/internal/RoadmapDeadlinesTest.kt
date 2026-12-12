package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.assessment.api.AssessmentApi
import pt.alinha.assessment.api.RoadmapDeadlines
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import java.time.LocalDate
import java.util.UUID

private val LONG_AGO: LocalDate = LocalDate.of(2020, 1, 15)
private val FAR_AHEAD: LocalDate = LocalDate.of(2099, 1, 15)

/** [AssessmentApi.roadmapDeadlines] over real roadmaps: what the consultant's work queue reads per client. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class RoadmapDeadlinesTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var api: AssessmentApi
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var members: FakeTenantMembership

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

    private fun actionId(): String = JsonPath.read(
        mvc.get("/api/assessment/roadmap") {
            header("Authorization", "Bearer ${org.consultant}")
            header("X-Alinha-Tenant", org.tenant.toString())
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString,
        "$.actions[0].id",
    )

    private fun progress(action: String, body: String) {
        mvc.put("/api/assessment/roadmap/actions/$action/progress") {
            header("Authorization", "Bearer ${org.officer}")
            contentType = MediaType.APPLICATION_JSON
            content = body
        }.andExpect { status { isOk() } }
    }

    /** As server code does: as the tenant, with no request on the thread (the test listener leaves a mock one). */
    private fun deadlines(tenant: UUID = org.tenant): RoadmapDeadlines {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(tenant)) { api.roadmapDeadlines() }
    }

    @Test
    fun `a roadmap the consultant has not validated has no deadlines for anyone else`() {
        planned()

        assertThat(deadlines()).isEqualTo(RoadmapDeadlines.NONE)
    }

    @Test
    fun `a late action with an assignee is counted, and is the most urgent one`() {
        org.validate(planned())
        progress(actionId(), """{"status": "in-progress", "assigneeId": "$analyst", "dueDate": "$LONG_AGO"}""")

        assertThat(deadlines()).isEqualTo(RoadmapDeadlines(overdueActions = 1, nextDueOn = LONG_AGO, assigneeId = analyst))
    }

    @Test
    fun `an action due later is not late, and still gives the next date and its owner`() {
        org.validate(planned())
        progress(actionId(), """{"status": "todo", "assigneeId": "$analyst", "dueDate": "$FAR_AHEAD"}""")

        assertThat(deadlines()).isEqualTo(RoadmapDeadlines(overdueActions = 0, nextDueOn = FAR_AHEAD, assigneeId = analyst))
    }

    @Test
    fun `a done action no longer counts`() {
        org.validate(planned())
        progress(actionId(), """{"status": "done", "assigneeId": "$analyst", "dueDate": "$LONG_AGO"}""")

        assertThat(deadlines()).isEqualTo(RoadmapDeadlines.NONE)
    }

    @Test
    fun `another organization never sees this one's deadlines`() {
        org.validate(planned())
        progress(actionId(), """{"status": "todo", "assigneeId": "$analyst", "dueDate": "$LONG_AGO"}""")

        assertThat(deadlines(UUID.randomUUID())).isEqualTo(RoadmapDeadlines.NONE)
    }
}

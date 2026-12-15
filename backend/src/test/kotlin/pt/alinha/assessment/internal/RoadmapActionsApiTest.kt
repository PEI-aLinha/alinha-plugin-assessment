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
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.assessment.api.AssessmentApi
import pt.alinha.assessment.api.RoadmapActionSummary
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import java.time.LocalDate
import java.util.UUID

/** [AssessmentApi.roadmapActions] over real roadmaps: what the consultant's traceability view reads. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class RoadmapActionsApiTest {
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

    @BeforeEach
    fun organization() {
        org = AssessmentDriver(mvc, UUID.randomUUID())
        scopes.declare(org.tenant, THREE_CONTROLS_SCOPE)
        members.add(org.tenant, org.officerSub, "responsible")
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

    private fun actions(framework: String, tenant: UUID = org.tenant): List<RoadmapActionSummary> {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(tenant)) { api.roadmapActions(framework) }
    }

    @Test
    fun `a draft roadmap's actions are listed, by control`() {
        planned()

        val gap = actions("nis2-qnrcs").single { it.controlId == "CTRL-A" }
        assertThat(gap.title).isNotBlank()
        assertThat(gap.status).isEqualTo("todo")
    }

    @Test
    fun `the organization's due date and status are the ones given`() {
        org.validate(planned())
        progress(actionId(), """{"status": "in-progress", "dueDate": "2020-01-15"}""")

        val gap = actions("nis2-qnrcs").single { it.controlId == "CTRL-A" }
        assertThat(gap.status).isEqualTo("in-progress")
        assertThat(gap.dueDate).isEqualTo(LocalDate.of(2020, 1, 15))
    }

    @Test
    fun `a proposed action is left out, since it has no control`() {
        org.validate(planned())
        mvc.post("/api/assessment/roadmap/actions") {
            header("Authorization", "Bearer ${org.consultant}")
            header("X-Alinha-Tenant", org.tenant.toString())
            contentType = MediaType.APPLICATION_JSON
            content = """{"title": "Rever os acessos dos fornecedores"}"""
        }.andExpect { status { isCreated() } }

        assertThat(actions("nis2-qnrcs").map { it.title }).doesNotContain("Rever os acessos dos fornecedores")
    }

    @Test
    fun `a framework without a roadmap has no actions`() {
        planned()

        assertThat(actions("gdpr")).isEmpty()
    }

    @Test
    fun `another organization never sees this one's actions`() {
        planned()

        assertThat(actions("nis2-qnrcs", UUID.randomUUID())).isEmpty()
    }
}

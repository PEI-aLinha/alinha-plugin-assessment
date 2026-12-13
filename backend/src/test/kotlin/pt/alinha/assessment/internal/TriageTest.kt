package pt.alinha.assessment.internal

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
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.assessment.AssessmentPlugin
import pt.alinha.core.access.Permissions
import pt.alinha.core.aigateway.AssistantActionProvider
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.AssistantTool
import pt.alinha.core.aigateway.AssistantToolResult
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.EvidenceOutcome
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.util.UUID

private const val BASE = "/api/assessment"

/** The consultant's read-only first look (RNF12): findings from the real data, never a verdict or a decision. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class TriageTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var recorder: ProviderEvidenceRecorder
    @Autowired private lateinit var tools: List<AssistantTool>
    @Autowired private lateinit var providers: List<AssistantActionProvider>
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var tx: TransactionTemplate

    private lateinit var org: AssessmentDriver

    @BeforeEach
    fun organization() {
        org = AssessmentDriver(mvc, UUID.randomUUID())
        scopes.declare(org.tenant, THREE_CONTROLS_SCOPE)
    }

    private fun triage(path: String, token: String, tenant: UUID = org.tenant): ResultActionsDsl = mvc.get("$BASE$path") {
        header("Authorization", "Bearer $token")
        if (token.startsWith("consultant")) header("X-Alinha-Tenant", tenant.toString())
    }

    private fun other(): String {
        val tenant = UUID.randomUUID()
        scopes.declare(tenant, THREE_CONTROLS_SCOPE)
        return "consultant.${UUID.randomUUID()}.$tenant"
    }

    private fun caller(role: String) = AssistantCaller(
        TenantId(org.tenant),
        object : Permissions {
            override fun has(resource: String, action: String) =
                "$resource:$action" in AssessmentPlugin().manifest.rolePermissions.getValue(role)
        },
        null,
    )

    private fun run(name: String, role: String, requestTenant: UUID = org.tenant): AssistantToolResult? {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(requestTenant)) {
            tx.execute { tools.single { it.spec.name == name }.call(caller(role), emptyMap()) }
        }
    }

    @Test
    fun `an assessment under review lists the unknown answer and the yes a provider contradicts, to the consultant only`() {
        val id = org.answered("A" to "yes", "B" to "unknown", "D" to "yes").also(org::submit)
        recorder.collected(org.tenant, Instant.now(), EvidenceOutcome.NOT_SATISFIED, "CTRL-A")

        triage("/assessments/$id/triage", org.consultant).andExpect {
            status { isOk() }
            jsonPath("$.assessmentId") { value(id) }
            jsonPath("$.triage.counts.blocking") { value(1) }
            jsonPath("$.triage.counts.attention") { value(1) }
            jsonPath("$.triage.counts.ok") { value(1) }
            jsonPath("$.triage.blocking[0].code") { value("conflict") }
            jsonPath("$.triage.blocking[0].subjectId") { value("CTRL-A-Q1") }
            jsonPath("$.triage.attention[0].code") { value("unknown") }
            jsonPath("$.ready") { doesNotExist() }
            jsonPath("$.triage.ready") { doesNotExist() }
        }
        triage("/assessments/$id/triage", org.officer).andExpect { status { isForbidden() } }
    }

    @Test
    fun `a started assessment lists its unanswered questions`() {
        val id = org.answered("A" to "yes")

        triage("/assessments/$id/triage", org.consultant).andExpect {
            status { isOk() }
            jsonPath("$.triage.counts.blocking") { value(2) }
            jsonPath("$.triage.blocking[0].code") { value("unanswered") }
        }
    }

    @Test
    fun `another organization's consultant does not find the assessment`() {
        val id = org.answered().also(org::submit)

        val intruder = other()
        triage("/assessments/$id/triage", intruder, UUID.fromString(intruder.substringAfterLast('.'))).andExpect { status { isNotFound() } }
    }

    @Test
    fun `the roadmap triage lists a proposed action with no date, and only the consultant may read it`() {
        org.answered("A" to "no", "B" to "yes", "D" to "yes").also(org::submit)
        mvc.post("$BASE/roadmap/actions") {
            header("Authorization", "Bearer ${org.consultant}")
            header("X-Alinha-Tenant", org.tenant.toString())
            contentType = MediaType.APPLICATION_JSON
            content = """{"title": "Rever a política de acessos"}"""
        }.andExpect { status { isCreated() } }

        triage("/roadmap/triage", org.consultant).andExpect {
            status { isOk() }
            jsonPath("$.framework") { value("nis2-qnrcs") }
            jsonPath("$.triage.counts.attention") { value(1) }
            jsonPath("$.triage.attention[0].code") { value("no-due-date") }
            jsonPath("$.triage.attention[0].title") { value("Rever a política de acessos") }
        }
        triage("/roadmap/triage", org.officer).andExpect { status { isForbidden() } }
    }

    @Test
    fun `without a roadmap the triage is a 404, and another organization never sees this one's`() {
        triage("/roadmap/triage", org.consultant).andExpect { status { isNotFound() } }
        org.answered("A" to "no", "B" to "yes", "D" to "yes").also(org::submit)
        val intruder = other()
        triage("/roadmap/triage", intruder, UUID.fromString(intruder.substringAfterLast('.'))).andExpect { status { isNotFound() } }
    }

    @Test
    fun `the tools give the consultant facts and records, and nobody else, nor another organization`() {
        org.answered("A" to "yes", "B" to "unknown", "D" to "yes").also(org::submit)

        val assessment = run("triage_assessment", "consultant")!!
        assertThat(assessment.facts.first().value).contains("1 a rever").contains("a decisão de validar ou devolver é do consultor")
        assertThat(assessment.facts.joinToString { it.value }).contains("respondida «Não sei»")
        assertThat(assessment.entities.map { it.type }).containsOnly("question")
        val roadmap = run("triage_roadmap", "consultant")!!
        assertThat(roadmap.facts.first().label).startsWith("Triagem —")

        assertThat(run("triage_assessment", "responsible")).isNull()
        assertThat(run("triage_roadmap", "responsible")).isNull()
        assertThat(run("triage_assessment", "consultant", requestTenant = UUID.randomUUID())).isNull()
        assertThat(run("triage_roadmap", "consultant", requestTenant = UUID.randomUUID())).isNull()
    }

    @Test
    fun `no chat action ever validates or returns, with the triage tools there`() {
        val ids = providers.flatMap { it.actions() }.map { it.id }
        assertThat(ids).noneMatch { it.contains("validate") || it.contains("return") }
        assertThat(tools.map { it.spec.name }).contains("triage_assessment", "triage_roadmap")
    }
}

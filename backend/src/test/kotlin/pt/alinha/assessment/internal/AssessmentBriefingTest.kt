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
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.assessment.AssessmentPlugin
import pt.alinha.core.access.Permissions
import pt.alinha.core.aigateway.AssistantBriefingProvider
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.BriefingSection
import pt.alinha.core.aigateway.BriefingStatus
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"
private const val SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

private val CLIENT = setOf(AssessmentPlugin.READ, AssessmentPlugin.ROADMAP_READ)
private val CONSULTANT = setOf(
    AssessmentPlugin.READ, AssessmentPlugin.REVIEW, AssessmentPlugin.ROADMAP_READ, AssessmentPlugin.ROADMAP_EDIT,
)

/** The assessment's section of the consultant's briefing (ADR 0024): the endpoints' release rules, one tenant, counts only. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class AssessmentBriefingTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var providers: List<AssistantBriefingProvider>
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var tx: TransactionTemplate

    private lateinit var tenant: UUID

    @BeforeEach
    fun newOrganization() {
        tenant = UUID.randomUUID()
        scopes.declare(tenant, SCOPE)
    }

    private fun briefing(granted: Set<String>, callerTenant: UUID = tenant, requestTenant: UUID = callerTenant): BriefingSection? {
        RequestContextHolder.resetRequestAttributes()
        val caller = AssistantCaller(TenantId(callerTenant), object : Permissions {
            override fun has(resource: String, action: String) = "$resource:$action" in granted
        })
        return tenants.runAs(TenantId(requestTenant)) { tx.execute { providers.single { it.id == "assessment" }.briefingFor(caller) } }
    }

    private fun BriefingSection.value(label: String) = items.single { it.label == label }.value

    private fun BriefingSection.text() = items.joinToString("\n") { "${it.label}: ${it.value}" }

    private fun answer(id: String, question: String, answer: String) {
        mvc.put("$ASSESSMENTS/$id/answers/$question") {
            header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$tenant")
            contentType = MediaType.APPLICATION_JSON
            content = """{"answer": "$answer"}"""
        }.andExpect { status { isOk() } }
    }

    private fun started(vararg given: Pair<String, String>): String {
        val id: String = JsonPath.read(
            mvc.post(ASSESSMENTS) {
                header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$tenant")
                contentType = MediaType.APPLICATION_JSON
                content = """{"framework": "nis2-qnrcs"}"""
            }.andExpect { status { isCreated() } }.andReturn().response.contentAsString,
            "$.id",
        )
        given.forEach { (question, value) -> answer(id, question, value) }
        return id
    }

    private fun submitted(): String {
        val id = started("CTRL-A-Q1" to "no", "CTRL-B-Q1" to "partial", "CTRL-D-Q1" to "yes")
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$tenant") }
            .andExpect { status { isOk() } }
        return id
    }

    private fun validated() {
        jdbc.update("update assessment.assessment set status = 'VALIDATED' where tenant_id = ?", tenant)
    }

    @Test
    fun `an open assessment shows its state and progress, and no results`() {
        started("CTRL-A-Q1" to "no")

        val section = briefing(CONSULTANT)!!

        assertThat(section.status).isEqualTo(BriefingStatus.ATTENTION)
        assertThat(section.value("NIS2 test catalogue v2: estado")).isEqualTo("em curso")
        assertThat(section.value("NIS2 test catalogue v2: perguntas respondidas")).startsWith("1 de ")
        assertThat(section.items.map { it.label }).noneMatch { it.endsWith("resultado") }
        assertThat(section.nextActions.map { it.label }).containsExactly("Acompanhar o preenchimento da avaliação")
    }

    @Test
    fun `an evaluated assessment gives the consultant the engine's counts and asks to validate the roadmap`() {
        submitted()

        val section = briefing(CONSULTANT)!!

        assertThat(section.value("NIS2 test catalogue v2: estado")).isEqualTo("avaliada, a aguardar validação")
        assertThat(section.value("NIS2 test catalogue v2: resultado")).isEqualTo("1 lacunas, 1 parciais, 1 conformes")
        assertThat(section.value("NIS2 test catalogue v2: roteiro")).startsWith("por validar; ").contains("ações")
        val validate = section.nextActions.single { it.label == "Validar a avaliação e o roteiro" }
        assertThat(validate.route).isEqualTo("assessment/review")
        assertThat(validate.reason).contains("roteiro ainda não foi validado")
        assertThat(validate.priority).isLessThan(section.nextActions.minus(validate).minOfOrNull { it.priority } ?: Int.MAX_VALUE)
    }

    @Test
    fun `before validation a caller without review sees neither the results nor the roadmap's content`() {
        submitted()

        val section = briefing(CLIENT)!!

        assertThat(section.text()).doesNotContain("lacunas", "ações")
        assertThat(section.value("NIS2 test catalogue v2: roteiro")).isEqualTo("em preparação")
        assertThat(section.nextActions.map { it.label }).doesNotContain("Validar a avaliação e o roteiro")
    }

    @Test
    fun `a validated assessment with a validated roadmap counts the actions by priority and those past their due date`() {
        submitted()
        validated()
        jdbc.update("update assessment.roadmap_action set due_on = date '2020-01-01' where tenant_id = ? and position = 0", tenant)

        val section = briefing(CONSULTANT)!!

        assertThat(section.value("NIS2 test catalogue v2: estado")).isEqualTo("validada")
        assertThat(section.value("NIS2 test catalogue v2: roteiro")).startsWith("validado; ").contains("1 com prazo ultrapassado")
        assertThat(section.items.single { it.label.endsWith("roteiro") }.route).isEqualTo("assessment/roadmap")
        assertThat(section.nextActions.map { it.label }).containsExactly("Rever as ações do roteiro com prazo ultrapassado")
        assertThat(section.status).isEqualTo(BriefingStatus.ATTENTION)
    }

    @Test
    fun `a validated assessment with nothing overdue and no gaps is in order`() {
        val id = started("CTRL-A-Q1" to "yes", "CTRL-B-Q1" to "yes", "CTRL-D-Q1" to "yes")
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$tenant") }
            .andExpect { status { isOk() } }
        validated()

        val section = briefing(CONSULTANT)!!

        assertThat(section.value("NIS2 test catalogue v2: resultado")).startsWith("0 lacunas, 0 parciais")
        assertThat(section.status).isEqualTo(BriefingStatus.OK)
        assertThat(section.nextActions).isEmpty()
    }

    @Test
    fun `without any assessment it says so and suggests asking the client to start`() {
        val section = briefing(CONSULTANT)!!

        assertThat(section.status).isEqualTo(BriefingStatus.NONE)
        assertThat(section.nextActions.single().label).isEqualTo("Pedir ao cliente que inicie a avaliação")
    }

    @Test
    fun `is null without permission and for another organization, and never carries answers`() {
        submitted()

        assertThat(briefing(setOf(AssessmentPlugin.ROADMAP_READ))).isNull()
        assertThat(briefing(CONSULTANT, callerTenant = tenant, requestTenant = UUID.randomUUID())).isNull()
        assertThat(briefing(CONSULTANT, callerTenant = UUID.randomUUID(), requestTenant = tenant)).isNull()
        assertThat(briefing(CONSULTANT)!!.text()).doesNotContain("CTRL-", "-Q1")
    }
}

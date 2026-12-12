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
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.AssistantFact
import pt.alinha.core.aigateway.AssistantTool
import pt.alinha.core.aigateway.internal.AssistantToolRegistry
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
private val TOOLS = listOf("get_assessment_status", "get_roadmap", "list_assessment_results")

/** The assistant's read tools of the assessment plugin (ADR 0023): the endpoints' release rules, one tenant, no people. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class AssessmentAssistantToolsTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var tools: List<AssistantTool>
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var tx: TransactionTemplate

    private lateinit var tenant: UUID

    @BeforeEach
    fun newOrganization() {
        tenant = UUID.randomUUID()
        scopes.declare(tenant, SCOPE)
    }

    private fun caller(granted: Set<String>, tenant: UUID = this.tenant) = AssistantCaller(
        TenantId(tenant),
        object : Permissions {
            override fun has(resource: String, action: String) = "$resource:$action" in granted
        },
    )

    private fun call(
        name: String,
        granted: Set<String>,
        args: Map<String, Any?> = emptyMap(),
        tenant: UUID = this.tenant,
        requestTenant: UUID = tenant,
    ): List<AssistantFact>? {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(requestTenant)) {
            tx.execute { tools.single { it.spec.name == name }.call(caller(granted, tenant), args)?.facts }
        }
    }

    private fun List<AssistantFact>?.text() = orEmpty().joinToString("\n") { "${it.label}: ${it.value}" }

    private fun List<AssistantFact>.value(label: String) = single { it.label == label }.value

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

    /** A, B and D answered (a gap, a partial and a compliant control), submitted and evaluated by the engine. */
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
    fun `the core accepts the three tools and offers each with its permission`() {
        val registry = AssistantToolRegistry(tools)
        fun offered(granted: Set<String>) = registry.offered(caller(granted)).map { it.spec.name }.filter { it in TOOLS }

        assertThat(offered(CLIENT)).containsExactly("get_assessment_status", "get_roadmap", "list_assessment_results")
        assertThat(offered(setOf(AssessmentPlugin.ROADMAP_READ))).containsExactly("get_roadmap")
        assertThat(offered(setOf(AssessmentPlugin.READ))).containsExactly("get_assessment_status", "list_assessment_results")
        assertThat(offered(emptySet())).isEmpty()
    }

    @Test
    fun `a tool called without its permission returns nothing`() {
        submitted()
        validated()

        assertThat(call("get_assessment_status", setOf(AssessmentPlugin.ROADMAP_READ))).isNull()
        assertThat(call("list_assessment_results", setOf(AssessmentPlugin.ROADMAP_READ))).isNull()
        assertThat(call("get_roadmap", setOf(AssessmentPlugin.READ))).isNull()
    }

    @Test
    fun `get_assessment_status gives the open assessment's state, progress and the controls still to answer`() {
        started("CTRL-A-Q1" to "no")

        val facts = call("get_assessment_status", CLIENT)!!

        val value = facts.single { it.label == "NIS2 test catalogue v2" }.value
        assertThat(value).startsWith("estado: em curso; perguntas respondidas: 1 de ")
        assertThat(value).contains("controlos completos: 1 de ")
        assertThat(facts.map { it.label }).contains("Por responder — NIS2 test catalogue v2")
        assertThat(facts.value("Por responder — NIS2 test catalogue v2")).doesNotContain("Basic control").contains("Substantial control")
        assertThat(facts.text()).doesNotContain("-Q1")
    }

    @Test
    fun `get_assessment_status gives the submission date only once the results may be seen`() {
        submitted()

        val client = call("get_assessment_status", CLIENT)!!
        assertThat(client.value("NIS2 test catalogue v2")).contains("estado: avaliada, a aguardar validação").doesNotContain("submetida em")
        val consultant = call("get_assessment_status", CONSULTANT)!!
        assertThat(consultant.value("NIS2 test catalogue v2")).contains("submetida em")

        validated()
        assertThat(call("get_assessment_status", CLIENT)!!.value("NIS2 test catalogue v2"))
            .contains("estado: validada").contains("submetida em")
    }

    @Test
    fun `get_assessment_status filters by framework, and finds nothing for an unknown one or no assessment`() {
        submitted()

        assertThat(call("get_assessment_status", CLIENT, mapOf("framework" to "nis2-qnrcs"))).isNotNull
        assertThat(call("get_assessment_status", CLIENT, mapOf("framework" to "soc-cmm"))).isNull()
        assertThat(call("get_assessment_status", CLIENT, tenant = UUID.randomUUID())).isNull()
    }

    @Test
    fun `list_assessment_results gives the engine's status per control, with level and coverage, once validated`() {
        submitted()
        validated()

        val facts = call("list_assessment_results", CLIENT)!!

        assertThat(facts.value("Resultado — NIS2 test catalogue v2")).startsWith("1 conformes, 1 parciais, 1 lacunas; nível atual:")
        assertThat(facts.value("Resultado — NIS2 test catalogue v2")).contains("alvo:").contains("cobertura:")
        assertThat(facts.value("Controlos encontrados")).isEqualTo("3")
        assertThat(facts.filter { it.label.startsWith("CTRL-") }).containsExactly(
            AssistantFact("CTRL-A", "Basic control: lacuna"),
            AssistantFact("CTRL-B", "Substantial control: parcial"),
            AssistantFact("CTRL-D", "New basic control: conforme"),
        )
    }

    @Test
    fun `list_assessment_results filters by status and by the control id prefix, and keeps to the limit`() {
        submitted()
        validated()

        fun controls(args: Map<String, Any?>) = call("list_assessment_results", CLIENT, args)!!.filter { it.label.startsWith("CTRL-") }.map { it.label }

        assertThat(controls(mapOf("status" to "gap"))).containsExactly("CTRL-A")
        assertThat(controls(mapOf("status" to "partial"))).containsExactly("CTRL-B")
        assertThat(controls(mapOf("domain" to "CTRL-B"))).containsExactly("CTRL-B")
        assertThat(controls(mapOf("domain" to "ctrl-"))).hasSize(3)
        assertThat(controls(mapOf("limit" to 2))).hasSize(2)
        assertThat(call("list_assessment_results", CLIENT, mapOf("status" to "gap"))!!.value("Controlos encontrados")).isEqualTo("1")
    }

    @Test
    fun `before validation the client gets no results, only that they are under review, and the consultant gets them`() {
        submitted()

        val client = call("list_assessment_results", CLIENT)!!
        assertThat(client.map { it.label }).containsExactly("Resultados")
        assertThat(client.single().value).isEqualTo("em validação pelo consultor")
        assertThat(client.text()).doesNotContain("CTRL-", "lacunas")

        val consultant = call("list_assessment_results", CONSULTANT)!!
        assertThat(consultant.count { it.label.startsWith("CTRL-") }).isEqualTo(3)
    }

    @Test
    fun `list_assessment_results has nothing while the assessment is still open`() {
        started("CTRL-A-Q1" to "no")

        assertThat(call("list_assessment_results", CONSULTANT)).isNull()
    }

    @Test
    fun `get_roadmap gives the actions with priority and due date, ranked, once validated`() {
        submitted()
        validated()

        val facts = call("get_roadmap", CLIENT)!!

        assertThat(facts.value("Roteiro — NIS2 test catalogue v2")).isEqualTo("validado; 2 ações")
        val actions = facts.filter { it.label.startsWith("Ação ") }
        assertThat(actions).hasSize(2)
        assertThat(actions.map { it.value }).allMatch { it.contains("prioridade:") && it.contains("prazo:") }
        assertThat(actions.map { it.value }).noneMatch { it.contains("responsável") || it.contains("técnico") }
    }

    @Test
    fun `before validation the client gets the roadmap only as in preparation, and the consultant gets it as to validate`() {
        submitted()

        val client = call("get_roadmap", CLIENT)!!
        assertThat(client.single().value).isEqualTo("em preparação")
        assertThat(client.text()).doesNotContain("Ação ")

        val consultant = call("get_roadmap", CONSULTANT)!!
        assertThat(consultant.value("Roteiro — NIS2 test catalogue v2")).isEqualTo("por validar; 2 ações")
        assertThat(consultant.count { it.label.startsWith("Ação ") }).isEqualTo(2)
    }

    @Test
    fun `get_roadmap keeps to the limit and has nothing without a roadmap`() {
        assertThat(call("get_roadmap", CONSULTANT)).isNull()
        submitted()
        validated()

        assertThat(call("get_roadmap", CLIENT, mapOf("limit" to 1))!!.count { it.label.startsWith("Ação ") }).isEqualTo(1)
        assertThat(call("get_roadmap", CLIENT, mapOf("framework" to "soc-cmm"))).isNull()
    }

    @Test
    fun `another organization's data never shows, and a caller that is not the request's gets nothing`() {
        submitted()
        validated()
        val other = UUID.randomUUID()
        scopes.declare(other, SCOPE)

        TOOLS.forEach { name ->
            assertThat(call(name, CONSULTANT, tenant = other)).isNull()
            assertThat(call(name, CONSULTANT, tenant = other, requestTenant = tenant)).isNull()
            assertThat(call(name, CONSULTANT, tenant = tenant, requestTenant = other)).isNull()
        }
        assertThat(call("list_assessment_results", CONSULTANT)).isNotNull
    }
}

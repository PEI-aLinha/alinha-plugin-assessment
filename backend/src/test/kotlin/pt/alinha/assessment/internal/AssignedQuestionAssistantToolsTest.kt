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
import org.springframework.test.web.servlet.get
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
private const val TASK_TYPE = "assessment-question"
private const val SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/** What each role holds, read from the plugin's own role mapping (the one the core's RBAC applies). */
private fun role(name: String): Set<String> = AssessmentPlugin().manifest.rolePermissions.getValue(name)

private val RESULT_WORDS = arrayOf("lacuna", "parcial", "conforme", "nível", "cobertura", "Resultado")

/**
 * The assistant's tools for the IT team and for controls (ADR 0023): `list_assigned_questions` and
 * `explain_assigned_question` give an analyst only the questions delegated to them (as the assigned-question endpoints
 * do), `get_control` explains a control from the catalogue and says its status only to who may see the results.
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class AssignedQuestionAssistantToolsTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var tasks: FakeTaskApi
    @Autowired private lateinit var tools: List<AssistantTool>
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var tx: TransactionTemplate

    private lateinit var tenant: UUID
    private lateinit var ana: String
    private lateinit var bruno: String

    @BeforeEach
    fun newOrganization() {
        tenant = UUID.randomUUID()
        ana = "ana-${UUID.randomUUID()}"
        bruno = "bruno-${UUID.randomUUID()}"
        scopes.declare(tenant, SCOPE)
    }

    private fun caller(granted: Set<String>, subject: String?, tenant: UUID = this.tenant) = AssistantCaller(
        TenantId(tenant),
        object : Permissions {
            override fun has(resource: String, action: String) = "$resource:$action" in granted
        },
        subject,
    )

    private fun call(
        name: String,
        role: String,
        args: Map<String, Any?> = emptyMap(),
        subject: String? = ana,
        tenant: UUID = this.tenant,
        requestTenant: UUID = tenant,
    ): List<AssistantFact>? {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(requestTenant)) {
            tx.execute { tools.single { it.spec.name == name }.call(caller(role(role), subject, tenant), args)?.facts }
        }
    }

    private fun List<AssistantFact>?.text() = orEmpty().joinToString("\n") { "${it.label}: ${it.value}" }

    private fun started(vararg given: Pair<String, String>, tenant: UUID = this.tenant): String {
        val id: String = JsonPath.read(
            mvc.post(ASSESSMENTS) {
                header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$tenant")
                contentType = MediaType.APPLICATION_JSON
                content = """{"framework": "nis2-qnrcs"}"""
            }.andExpect { status { isCreated() } }.andReturn().response.contentAsString,
            "$.id",
        )
        given.forEach { (question, value) ->
            mvc.put("$ASSESSMENTS/$id/answers/$question") {
                header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$tenant")
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "$value"}"""
            }.andExpect { status { isOk() } }
        }
        return id
    }

    private fun delegate(assessment: String, question: String, to: String, tenant: UUID = this.tenant) =
        tasks.delegate(tenant, TASK_TYPE, "$assessment/$question", to)

    private fun submitAndValidate(id: String) {
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$tenant") }
            .andExpect { status { isOk() } }
        jdbc.update("update assessment.assessment set status = 'VALIDATED' where id = ?", UUID.fromString(id))
    }

    private fun submitOnly(id: String) {
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$tenant") }
            .andExpect { status { isOk() } }
    }

    @Test
    fun `the core offers the assigned-question tools to the analyst only, and get_control to who reads assessments`() {
        val registry = AssistantToolRegistry(tools)
        fun offered(role: String) = registry.offered(caller(role(role), "sub")).map { it.spec.name }
            .filter { it in setOf("list_assigned_questions", "explain_assigned_question", "get_control") }

        assertThat(offered("analyst")).containsExactly("explain_assigned_question", "list_assigned_questions")
        assertThat(offered("responsible")).containsExactly("get_control")
        assertThat(offered("consultant")).containsExactly("get_control")
    }

    @Test
    fun `an analyst lists only the questions delegated to them, with control, domain and whether answered`() {
        val id = started("CTRL-B-Q1" to "yes")
        delegate(id, "CTRL-A-Q1", ana)
        delegate(id, "CTRL-B-Q1", ana)
        delegate(id, "CTRL-D-Q1", bruno)

        val facts = call("list_assigned_questions", "analyst")!!

        assertThat(facts.first()).isEqualTo(AssistantFact("Perguntas atribuídas", "2"))
        assertThat(facts.drop(1).map { it.label }).containsExactly("CTRL-A-Q1", "CTRL-B-Q1")
        assertThat(facts[1].value).isEqualTo("avaliação (assessmentId): $id; controlo CTRL-A: Basic control; domínio: CTRL; por responder")
        assertThat(facts[2].value).contains("assessmentId): $id").endsWith("já respondida; resposta atual: Sim")
        assertThat(facts.text()).doesNotContain("CTRL-D", bruno, ana)
    }

    @Test
    fun `another analyst's question, a done task and another organization's task are not listed`() {
        val id = started()
        delegate(id, "CTRL-D-Q1", bruno)
        tasks.delegate(tenant, TASK_TYPE, "$id/CTRL-A-Q1", ana, status = pt.alinha.organization.api.TaskStatus.DONE)
        val other = UUID.randomUUID()
        scopes.declare(other, SCOPE)
        delegate(started(tenant = other), "CTRL-A-Q1", ana, tenant = other)

        assertThat(call("list_assigned_questions", "analyst")).isNull()
        assertThat(call("list_assigned_questions", "analyst", tenant = other, requestTenant = tenant)).isNull()
        assertThat(call("list_assigned_questions", "analyst", tenant = tenant, requestTenant = other)).isNull()
        assertThat(call("list_assigned_questions", "analyst", subject = null)).isNull()
    }

    @Test
    fun `list_assigned_questions filters by answered state and domain and keeps to the limit`() {
        val id = started("CTRL-B-Q1" to "no")
        listOf("CTRL-A-Q1", "CTRL-B-Q1", "CTRL-D-Q1").forEach { delegate(id, it, ana) }

        fun labels(args: Map<String, Any?>) = call("list_assigned_questions", "analyst", args)!!.drop(1).map { it.label }

        assertThat(labels(mapOf("status" to "answered"))).containsExactly("CTRL-B-Q1")
        assertThat(labels(mapOf("status" to "unanswered"))).containsExactly("CTRL-A-Q1", "CTRL-D-Q1")
        assertThat(labels(mapOf("domain" to "ctrl"))).hasSize(3)
        assertThat(call("list_assigned_questions", "analyst", mapOf("domain" to "GR.CO"))).isNull()
        assertThat(labels(mapOf("limit" to 1))).hasSize(1)
    }

    @Test
    fun `the consultant and the client's people get nothing from the assigned-question tools`() {
        val id = started()
        delegate(id, "CTRL-A-Q1", ana)

        listOf("responsible", "consultant").forEach { role ->
            assertThat(call("list_assigned_questions", role)).isNull()
            assertThat(call("explain_assigned_question", role, mapOf("questionId" to "CTRL-A-Q1"))).isNull()
        }
    }

    @Test
    fun `explain_assigned_question gives the question, its guidance and the evidence of the control`() {
        val id = started()
        delegate(id, "CTRL-A-Q1", ana)

        val facts = call("explain_assigned_question", "analyst", mapOf("questionId" to "CTRL-A-Q1"))!!

        assertThat(facts.associate { it.label to it.value }).containsEntry("Pergunta", "Question A?")
            .containsEntry("Porque importa", "Why A matters.").containsEntry("Exemplo", "Example A.")
            .containsEntry("Controlo", "CTRL-A: Basic control")
            .containsEntry("Evidência normalmente necessária", "Evidence A.")
    }

    @Test
    fun `explain_assigned_question finds nothing for another analyst's question, an unknown one, another organization or no one`() {
        val id = started()
        delegate(id, "CTRL-A-Q1", bruno)
        delegate(id, "CTRL-D-Q1", ana)
        val other = UUID.randomUUID()
        scopes.declare(other, SCOPE)

        fun explain(question: String, subject: String? = ana, tenant: UUID = this.tenant, requestTenant: UUID = tenant) =
            call("explain_assigned_question", "analyst", mapOf("questionId" to question), subject, tenant, requestTenant)

        assertThat(explain("CTRL-A-Q1")).isNull()
        assertThat(explain("CTRL-B-Q1")).isNull()
        assertThat(explain("NOPE-Q1")).isNull()
        assertThat(explain("CTRL-D-Q1", subject = null)).isNull()
        assertThat(explain("CTRL-D-Q1", tenant = other)).isNull()
        assertThat(explain("CTRL-D-Q1", requestTenant = other)).isNull()
        assertThat(explain("CTRL-D-Q1")).isNotNull
    }

    @Test
    fun `explain_assigned_question never gives results, status or levels, even when the assessment was evaluated`() {
        val id = started("CTRL-A-Q1" to "no", "CTRL-B-Q1" to "partial", "CTRL-D-Q1" to "yes")
        submitAndValidate(id)
        delegate(id, "CTRL-A-Q1", ana)

        val text = call("explain_assigned_question", "analyst", mapOf("questionId" to "CTRL-A-Q1")).text()

        assertThat(text).contains("Question A?").doesNotContain(*RESULT_WORDS)
        assertThat(call("list_assigned_questions", "analyst").text()).doesNotContain(*RESULT_WORDS)
    }

    @Test
    fun `an analyst has the same view on the endpoints, no results and no assessment`() {
        val id = started()
        delegate(id, "CTRL-A-Q1", ana)
        val token = "Bearer analyst.$ana.$tenant"

        mvc.get("$ASSESSMENTS/$id/results") { header("Authorization", token) }.andExpect { status { isForbidden() } }
        mvc.get("$ASSESSMENTS/$id") { header("Authorization", token) }.andExpect { status { isForbidden() } }
        mvc.get("$ASSESSMENTS/$id/assigned-questions/CTRL-A-Q1") { header("Authorization", token) }.andExpect { status { isOk() } }
    }

    @Test
    fun `get_control explains a control from the catalogue without a status while no results may be seen`() {
        val id = started("CTRL-A-Q1" to "no")

        val facts = call("get_control", "responsible", mapOf("controlId" to "ctrl-a"))!!

        val byLabel = facts.associate { it.label to it.value }
        assertThat(byLabel["Controlo"]).isEqualTo("CTRL-A: Basic control")
        assertThat(byLabel["Requisito"]).isEqualTo("Test reference 1: Test requirement.")
        assertThat(byLabel["Evidência normalmente necessária"]).isEqualTo("Evidence A.")
        assertThat(byLabel["Orientação"]).contains("Why A matters.")
        assertThat(facts.text()).doesNotContain(*RESULT_WORDS)
        assertThat(id).isNotBlank()
    }

    @Test
    fun `get_control gives the engine's status to the consultant once evaluated, to the client only once validated`() {
        val id = started("CTRL-A-Q1" to "no", "CTRL-B-Q1" to "partial", "CTRL-D-Q1" to "yes")
        submitOnly(id)

        assertThat(call("get_control", "responsible", mapOf("controlId" to "CTRL-A")).text()).doesNotContain("lacuna")
        assertThat(call("get_control", "consultant", mapOf("controlId" to "CTRL-A"))!!.single { it.label.startsWith("Estado") }.value)
            .isEqualTo("lacuna")

        jdbc.update("update assessment.assessment set status = 'VALIDATED' where id = ?", UUID.fromString(id))
        assertThat(call("get_control", "responsible", mapOf("controlId" to "CTRL-A"))!!.single { it.label.startsWith("Estado") }.value)
            .isEqualTo("lacuna")
        assertThat(call("get_control", "responsible", mapOf("controlId" to "CTRL-B"))!!.single { it.label.startsWith("Estado") }.value)
            .isEqualTo("parcial")
    }

    @Test
    fun `get_control gives an analyst nothing, not even for the control of an assigned question`() {
        val id = started("CTRL-A-Q1" to "no", "CTRL-B-Q1" to "no", "CTRL-D-Q1" to "yes")
        submitAndValidate(id)
        delegate(id, "CTRL-A-Q1", ana)

        assertThat(call("get_control", "analyst", mapOf("controlId" to "CTRL-A"))).isNull()
    }

    @Test
    fun `get_control finds nothing for an unknown control, another framework or another organization's request`() {
        val id = started("CTRL-A-Q1" to "no", "CTRL-B-Q1" to "no", "CTRL-D-Q1" to "yes")
        submitAndValidate(id)
        val other = UUID.randomUUID()
        scopes.declare(other, SCOPE)

        assertThat(call("get_control", "consultant", mapOf("controlId" to "NOPE"))).isNull()
        assertThat(call("get_control", "consultant", mapOf("controlId" to "CTRL-A", "framework" to "gdpr"))).isNull()
        assertThat(call("get_control", "consultant", mapOf("controlId" to "CTRL-A"), tenant = other, requestTenant = tenant)).isNull()
        // Another organization has no assessment: the catalogue still explains the control, but no status shows.
        assertThat(call("get_control", "consultant", mapOf("controlId" to "CTRL-A"), tenant = other)!!.text()).doesNotContain("lacuna")
    }
}

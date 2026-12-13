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
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.assessment.AssessmentPlugin
import pt.alinha.core.access.Permissions
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.AssistantContextSection
import pt.alinha.core.aigateway.AssistantFact
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"
private const val SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/** The client's people: they read the assessment and the roadmap, but neither review nor edit. */
private val CLIENT = setOf(AssessmentPlugin.READ, AssessmentPlugin.ROADMAP_READ)
/** The Designated Officer: answers and submits (the roles of AssessmentPlugin). */
private val RESPONSIBLE = setOf(
    AssessmentPlugin.READ, AssessmentPlugin.START, AssessmentPlugin.ANSWER, AssessmentPlugin.SUBMIT, AssessmentPlugin.ROADMAP_READ,
)
private val CONSULTANT = setOf(
    AssessmentPlugin.READ, AssessmentPlugin.REVIEW, AssessmentPlugin.ROADMAP_READ, AssessmentPlugin.ROADMAP_EDIT,
)

/** The assistant's view of the assessments (ADR 0017): stored results only, the RF22 visibility, one tenant only. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class AssessmentAssistantContextTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var provider: AssessmentAssistantContext
    @Autowired private lateinit var tenants: TenantContext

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

    /** A NIS2/QNRCS assessment submitted with CTRL-A a gap and CTRL-B partial; the engine evaluates it. */
    private fun submitted(tenant: UUID = this.tenant) {
        val responsible = "Bearer responsible.${UUID.randomUUID()}.$tenant"
        val id: String = JsonPath.read(
            mvc.post(ASSESSMENTS) {
                header("Authorization", responsible)
                contentType = MediaType.APPLICATION_JSON
                content = """{"framework": "nis2-qnrcs"}"""
            }.andExpect { status { isCreated() } }.andReturn().response.contentAsString,
            "$.id",
        )
        listOf("CTRL-A-Q1" to "no", "CTRL-B-Q1" to "partial", "CTRL-D-Q1" to "yes").forEach { (question, answer) ->
            mvc.put("$ASSESSMENTS/$id/answers/$question") {
                header("Authorization", responsible)
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "$answer"}"""
            }.andExpect { status { isOk() } }
        }
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", responsible) }.andExpect { status { isOk() } }
    }

    /** A started assessment with the given answers (question -> answer) and nothing else. */
    private fun started(vararg given: Pair<String, String>): String {
        val responsible = "Bearer responsible.${UUID.randomUUID()}.$tenant"
        val id: String = JsonPath.read(
            mvc.post(ASSESSMENTS) {
                header("Authorization", responsible)
                contentType = MediaType.APPLICATION_JSON
                content = """{"framework": "nis2-qnrcs"}"""
            }.andExpect { status { isCreated() } }.andReturn().response.contentAsString,
            "$.id",
        )
        given.forEach { (question, answer) ->
            mvc.put("$ASSESSMENTS/$id/answers/$question") {
                header("Authorization", responsible)
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "$answer"}"""
            }.andExpect { status { isOk() } }
        }
        return id
    }

    private fun validated() {
        jdbc.update("update assessment.assessment set status = 'VALIDATED' where tenant_id = ?", tenant)
    }

    /** As the core asks it: in the request of [requestTenant], for a caller of [tenant]. */
    private fun facts(granted: Set<String>, tenant: UUID = this.tenant, requestTenant: UUID = tenant): List<AssistantFact>? {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(requestTenant)) { provider.contextFor(caller(granted, tenant)) }?.facts
    }

    private fun List<AssistantFact>.valueOf(label: String) = firstOrNull { it.label == label }?.value

    @Test
    fun `a validated assessment gives its status, the engine's counts, the gaps and the roadmap's actions`() {
        submitted()
        validated()

        val facts = facts(CLIENT)!!

        assertThat(provider.id).isEqualTo("assessment")
        assertThat(provider.label).isEqualTo("Avaliação")
        assertThat(facts.valueOf("Avaliação mais recente")).isEqualTo("NIS2 test catalogue v2: validada")
        assertThat(facts.valueOf("Versão do catálogo")).isEqualTo("nis2-qnrcs v2")
        assertThat(facts.valueOf("Resultado — NIS2 test catalogue v2")).startsWith("1 conformes, 1 parciais, 1 lacunas")
        // Full gaps first, then partial ones.
        assertThat(facts.filter { it.label.startsWith("CTRL-") })
            .containsExactly(AssistantFact("CTRL-A", "Basic control"), AssistantFact("CTRL-B", "Substantial control"))
        assertThat(facts.valueOf("Roteiro")).isEqualTo("validado (2 ações)")
        assertThat(facts.filter { it.label.startsWith("Ação ") }).hasSize(2)
        assertThat(facts.size).isLessThanOrEqualTo(AssistantContextSection.MAX_FACTS)
    }

    @Test
    fun `nothing without assessment read, and nothing when there is no assessment`() {
        submitted()

        assertThat(facts(setOf(AssessmentPlugin.ROADMAP_READ))).isNull()
        assertThat(facts(CONSULTANT, tenant = UUID.randomUUID())).isNull()
    }

    @Test
    fun `another organization's assessment never shows`() {
        submitted()
        val other = UUID.randomUUID()
        scopes.declare(other, SCOPE)

        assertThat(facts(CONSULTANT, tenant = other)).isNull()
        // A caller that does not match the request's organization gets nothing either.
        assertThat(facts(CONSULTANT, tenant = this.tenant, requestTenant = other)).isNull()
        assertThat(facts(CONSULTANT, tenant = other, requestTenant = this.tenant)).isNull()
        assertThat(facts(CONSULTANT)).isNotNull
    }

    @Test
    fun `before validation the client gets the roadmap only as in preparation, and no results, the consultant gets both`() {
        submitted()

        val client = facts(CLIENT)!!
        assertThat(client.valueOf("Avaliação mais recente")).isEqualTo("NIS2 test catalogue v2: avaliada, a aguardar validação")
        assertThat(client.valueOf("Roteiro")).isEqualTo("em preparação")
        assertThat(client.filter { it.label.startsWith("Ação ") || it.label.startsWith("CTRL-") || it.label.startsWith("Resultado") })
            .isEmpty()

        val consultant = facts(CONSULTANT)!!
        assertThat(consultant.valueOf("Roteiro")).isEqualTo("por validar (2 ações)")
        assertThat(consultant.filter { it.label.startsWith("Ação ") }).hasSize(2)
        assertThat(consultant.filter { it.label.startsWith("CTRL-") }).hasSize(2)
        // The id `request-ai-roadmap` copies: only for who reviews.
        assertThat(consultant.valueOf("Avaliação em revisão (id)")).matches("id=[0-9a-f-]{36}; NIS2 test catalogue v2")
        assertThat(client.map { it.label }).doesNotContain("Avaliação em revisão (id)")
    }

    @Test
    fun `who may submit gets the open assessment's id and progress, and where to find the questions`() {
        val id = started("CTRL-A-Q1" to "no")

        val facts = facts(RESPONSIBLE)!!

        assertThat(facts.valueOf("Avaliação em curso (id)")).isEqualTo("id=$id; NIS2 test catalogue v2")
        assertThat(facts.valueOf("Progresso da avaliação em curso")).endsWith(" perguntas respondidas").startsWith("1 de ")
        // Question ids come from list_questionnaire, never from the facts; answers are saved only once the person confirms.
        assertThat(facts.map { it.value }).noneMatch { it.contains("-Q1") }
        assertThat(facts.valueOf("Respostas")).contains("list_questionnaire").contains("depois de a pessoa confirmar")
        assertThat(facts.size).isLessThanOrEqualTo(AssistantContextSection.MAX_FACTS)
        // Ids only: the UUID of the assessment, nothing about people.
        assertThat(facts.valueOf("Avaliação em curso (id)")).doesNotContain("@")
    }

    @Test
    fun `a submitted assessment has no open id`() {
        val id = started("CTRL-A-Q1" to "no")
        listOf("CTRL-B-Q1", "CTRL-D-Q1").forEach {
            mvc.put("$ASSESSMENTS/$id/answers/$it") {
                header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$tenant")
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "yes"}"""
            }.andExpect { status { isOk() } }
        }
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$tenant") }
            .andExpect { status { isOk() } }

        val after = facts(RESPONSIBLE)!!
        assertThat(after.map { it.label }).doesNotContain("Avaliação em curso (id)", "Progresso da avaliação em curso")
    }

    @Test
    fun `the id needs the submit permission`() {
        started()

        // read-only (a consultant reviewing, the client's people) and answering alone: no id to act on.
        val answerOnly = setOf(AssessmentPlugin.READ, AssessmentPlugin.ANSWER)
        listOf(CONSULTANT, CLIENT, answerOnly).forEach {
            assertThat(facts(it)!!.map { fact -> fact.label }).doesNotContain("Avaliação em curso (id)")
        }
    }

    @Test
    fun `another organization's draft id and answers never show`() {
        val draft = started("CTRL-A-Q1" to "no")
        val own = tenant
        tenant = UUID.randomUUID()
        scopes.declare(tenant, SCOPE)
        val otherDraft = started()

        // Read as the second organization, in its own request: only the repositories' tenant filter keeps the first out.
        val facts = facts(RESPONSIBLE)!!

        assertThat(facts.valueOf("Avaliação em curso (id)")).startsWith("id=$otherDraft;")
        assertThat(facts.valueOf("Progresso da avaliação em curso")).startsWith("0 de ")
        assertThat(facts.map { it.value }).noneMatch { it.contains(draft) }
        assertThat(facts(RESPONSIBLE, tenant = own)!!.valueOf("Avaliação em curso (id)")).startsWith("id=$draft;")
    }
}

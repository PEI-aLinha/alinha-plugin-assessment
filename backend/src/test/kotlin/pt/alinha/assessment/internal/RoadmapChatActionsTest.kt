package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.assessment.AssessmentPlugin
import pt.alinha.core.access.Permissions
import pt.alinha.core.aigateway.AssistantActionProvider
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.AssistantEntity
import pt.alinha.core.aigateway.AssistantTool
import pt.alinha.core.aigateway.AssistantToolResult
import pt.alinha.core.aigateway.ProposedAction
import pt.alinha.core.aigateway.internal.AssistantActions
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/** The roadmap follow-up the assistant proposes (assign, state, reminder): each card is accepted by the real endpoint. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class RoadmapChatActionsTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var members: FakeTenantMembership
    @Autowired private lateinit var tools: List<AssistantTool>
    @Autowired private lateinit var providers: List<AssistantActionProvider>
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var tx: TransactionTemplate

    private lateinit var org: AssessmentDriver
    private val analyst = UUID.randomUUID().toString()
    private val everything = object : Permissions {
        override fun has(resource: String, action: String) = true
    }
    private val core get() = AssistantActions(providers, everything)

    @BeforeEach
    fun organization() {
        org = AssessmentDriver(mvc, UUID.randomUUID())
        scopes.declare(org.tenant, THREE_CONTROLS_SCOPE)
        members.add(org.tenant, org.officerSub, "responsible")
        members.add(org.tenant, analyst, "analyst")
    }

    private fun caller(role: String, tenant: UUID = org.tenant) = AssistantCaller(
        TenantId(tenant),
        object : Permissions {
            override fun has(resource: String, action: String) =
                "$resource:$action" in AssessmentPlugin().manifest.rolePermissions.getValue(role)
        },
        null,
    )

    private fun run(name: String, role: String, tenant: UUID = org.tenant, requestTenant: UUID = org.tenant): AssistantToolResult? {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(requestTenant)) {
            tx.execute { tools.single { it.spec.name == name }.call(caller(role, tenant), emptyMap()) }
        }
    }

    private fun planned() = org.answered("A" to "no", "B" to "yes", "D" to "yes").also(org::submit)

    private fun propose(id: String, params: Map<String, Any?>, entities: List<AssistantEntity>) =
        core.validate(listOf(mapOf("actionId" to id, "params" to params)), listOf(id), entities).single()

    private fun send(card: ProposedAction, token: String) = mvc.perform(
        request(HttpMethod.valueOf(card.request!!.method), "/api" + card.request!!.path)
            .header("Authorization", "Bearer $token")
            .header("X-Alinha-Tenant", org.tenant.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(JsonMapper.builder().build().writeValueAsString(card.request!!.body ?: emptyMap<String, Any>())),
    )

    private fun action(token: String, field: String): String =
        JsonPath.read(
            mvc.get("/api/assessment/roadmap") {
                header("Authorization", "Bearer $token")
                header("X-Alinha-Tenant", org.tenant.toString())
            }.andReturn().response.contentAsString,
            "$.actions[0].$field",
        )

    @Test
    fun `list_roadmap_actions gives the client nothing before validation and the consultant the plan`() {
        planned()

        assertThat(run("list_roadmap_actions", "responsible")).isNull()
        val consultant = run("list_roadmap_actions", "consultant")!!
        assertThat(consultant.entities).isNotEmpty.allSatisfy { assertThat(it.type).isEqualTo("roadmap_action") }
        assertThat(consultant.facts.first().value).contains("por validar")
    }

    @Test
    fun `list_roadmap_actions names the validated actions with state, role and due date, assignee by first name only`() {
        org.validate(planned())

        val result = run("list_roadmap_actions", "responsible")!!

        assertThat(result.entities.map { it.id }).contains(action(org.consultant, "id"))
        val fact = result.facts[1].value
        assertThat(fact).contains("estado: por fazer", "prazo: ", "atribuída a: ninguém")
        result.entities.zip(result.facts.drop(1)).forEach { (entity, f) -> assertThat(f.value).endsWith("id=${entity.id}") }
        assertThat(result.facts.joinToString { it.value }).doesNotContain("@", analyst)
        assertThat(result.facts.size).isLessThanOrEqualTo(30)
    }

    @Test
    fun `the roadmap tools need their permission and the request's own organization`() {
        org.validate(planned())
        val other = UUID.randomUUID()
        scopes.declare(other, THREE_CONTROLS_SCOPE)

        assertThat(run("list_roadmap_actions", "analyst")).isNull()
        assertThat(run("list_roadmap_actions", "responsible", tenant = other, requestTenant = org.tenant)).isNull()
        assertThat(run("list_roadmap_actions", "responsible", tenant = org.tenant, requestTenant = other)).isNull()
        assertThat(run("list_roadmap_assignees", "responsible")).isNull()
        assertThat(run("list_roadmap_assignees", "consultant", tenant = org.tenant, requestTenant = other)).isNull()
        val people = run("list_roadmap_assignees", "consultant")!!
        assertThat(people.entities.map { it.id }).containsExactlyInAnyOrder(org.officerSub, analyst)
        assertThat(people.entities.map { it.label }).containsExactlyInAnyOrder("Responsável", "Analista")
    }

    @Test
    fun `assigning, setting the state and reminding go through the real endpoints and keep the other fields`() {
        org.validate(planned())
        val entities = run("list_roadmap_actions", "consultant")!!.entities + run("list_roadmap_assignees", "consultant")!!.entities
        val id = action(org.consultant, "id")

        val assign = propose("assign-roadmap-action", mapOf("actionId" to id, "assigneeId" to "Analista", "dueDate" to "2030-02-01"), entities)
        assertThat(assign.summary).contains("«Analista»")
        send(assign, org.officer).andExpect(status().isForbidden)
        send(assign, org.consultant).andExpect(status().isOk)
        assertThat(action(org.consultant, "assigneeId")).isEqualTo(analyst)

        val state = propose("update-roadmap-progress", mapOf("actionId" to id, "status" to "in-progress"), entities)
        assertThat(state.details.map { it.value }).contains("Em curso")
        send(state, org.consultant).andExpect(status().isForbidden)
        send(state, org.officer).andExpect(status().isOk)
        assertThat(action(org.consultant, "status")).isEqualTo("in-progress")
        assertThat(action(org.consultant, "assigneeId")).isEqualTo(analyst)
        assertThat(action(org.consultant, "dueOn")).isEqualTo("2030-02-01")

        val remind = propose("remind-roadmap-action", mapOf("actionId" to id), entities)
        send(remind, org.officer).andExpect(status().isForbidden)
        send(remind, org.consultant).andExpect(status().isOk)
    }

    @Test
    fun `a roadmap action no tool listed cannot be proposed`() {
        org.validate(planned())

        val cards = core.validate(
            listOf(mapOf("actionId" to "remind-roadmap-action", "params" to mapOf("actionId" to UUID.randomUUID().toString()))),
            listOf("remind-roadmap-action"), emptyList(),
        )

        assertThat(cards).isEmpty()
    }
}

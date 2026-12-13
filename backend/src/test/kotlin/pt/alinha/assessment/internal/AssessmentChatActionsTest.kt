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
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.assessment.AssessmentPlugin
import pt.alinha.assessment.internal.web.AssessmentController
import pt.alinha.assessment.internal.web.RoadmapController
import pt.alinha.core.access.Permissions
import pt.alinha.core.access.RequiresPermission
import pt.alinha.core.aigateway.AssistantActionKind
import pt.alinha.core.aigateway.AssistantActionProvider
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.AssistantEntity
import pt.alinha.core.aigateway.AssistantParamType
import pt.alinha.core.aigateway.AssistantTool
import pt.alinha.core.aigateway.ProposedAction
import pt.alinha.core.aigateway.AssistantToolResult
import pt.alinha.core.aigateway.internal.AssistantActions
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"
private const val SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/**
 * What the assistant may propose in the chat (ADR 0019, 0023): the specs describe the real endpoints, the tools name the
 * records the actions refer to, and the request a confirmed card sends is accepted by the real endpoint.
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class AssessmentChatActionsTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var tasks: FakeTaskApi
    @Autowired private lateinit var team: FakeTenantMembership
    @Autowired private lateinit var tools: List<AssistantTool>
    @Autowired private lateinit var providers: List<AssistantActionProvider>
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var tx: TransactionTemplate

    private lateinit var tenant: UUID
    private val everything = object : Permissions {
        override fun has(resource: String, action: String) = true
    }
    private val chat get() = AssessmentChatActions().actions()
    private val core get() = AssistantActions(providers, everything)

    @BeforeEach
    fun newOrganization() {
        tenant = UUID.randomUUID()
        scopes.declare(tenant, SCOPE)
    }

    private fun bearer(role: String, sub: String = UUID.randomUUID().toString()) = "Bearer $role.$sub.$tenant"

    private fun caller(granted: Set<String>, subject: String? = null, tenant: UUID = this.tenant) = AssistantCaller(
        TenantId(tenant),
        object : Permissions {
            override fun has(resource: String, action: String) = "$resource:$action" in granted
        },
        subject,
    )

    private fun role(name: String) = AssessmentPlugin().manifest.rolePermissions.getValue(name)

    private fun run(
        name: String,
        role: String,
        args: Map<String, Any?> = emptyMap(),
        subject: String? = null,
        tenant: UUID = this.tenant,
        requestTenant: UUID = tenant,
    ): AssistantToolResult? {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(requestTenant)) {
            tx.execute { tools.single { it.spec.name == name }.call(caller(role(role), subject, tenant), args) }
        }
    }

    private fun started(): String = JsonPath.read(
        mvc.post(ASSESSMENTS) {
            header("Authorization", bearer("responsible"))
            contentType = MediaType.APPLICATION_JSON
            content = """{"framework": "nis2-qnrcs"}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString,
        "$.id",
    )

    private fun send(card: ProposedAction, authorization: String) = mvc.perform(
        request(HttpMethod.valueOf(card.request!!.method), "/api" + card.request!!.path)
            .header("Authorization", authorization)
            .header("X-Alinha-Tenant", tenant.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(JsonMapper.builder().build().writeValueAsString(card.request!!.body)),
    )

    private fun delegated(): List<String> {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(tenant)) { tasks.tasks("assessment-question").map { it.reference } }
    }

    private fun propose(id: String, params: Map<String, Any?>, entities: List<AssistantEntity>) =
        core.validate(listOf(mapOf("actionId" to id, "params" to params)), listOf(id), entities).single()

    // --- the specs -------------------------------------------------------------------------------------------------

    private data class Endpoint(val verb: String, val path: String, val permission: String, val variables: Set<String>)

    private val endpoints: List<Endpoint> = listOf(AssessmentController::class.java, RoadmapController::class.java).flatMap { controller ->
        controller.methods.mapNotNull { method ->
            val required = method.getAnnotation(RequiresPermission::class.java) ?: return@mapNotNull null
            val base = controller.getAnnotation(RequestMapping::class.java).value.single().removePrefix("/api")
            val (verb, path) = listOf(
                method.getAnnotation(GetMapping::class.java)?.let { "GET" to it.value.single() },
                method.getAnnotation(PostMapping::class.java)?.let { "POST" to it.value.single() },
                method.getAnnotation(PutMapping::class.java)?.let { "PUT" to it.value.single() },
                method.getAnnotation(DeleteMapping::class.java)?.let { "DELETE" to it.value.single() },
            ).firstNotNullOfOrNull { it } ?: return@mapNotNull null
            Endpoint(
                verb, base + path, "${required.resource}:${required.action}",
                method.parameters.mapNotNull { it.getAnnotation(PathVariable::class.java)?.value }.toSet(),
            )
        }
    }

    @Test
    fun `the chat actions are these eight writes, and the core accepts all of them next to the catalogue and the other providers`() {
        val ids = listOf("save-answer", "save-assigned-answer", "delegate-question", "undelegate-question", "create-roadmap-action",
            "assign-roadmap-action", "update-roadmap-progress", "remind-roadmap-action",
        )
        assertThat(chat.map { it.id }).containsExactlyElementsOf(ids)
        assertThat(chat.map { it.kind }).containsOnly(AssistantActionKind.WRITE)
        assertThat(chat.map { it.id }).doesNotHaveDuplicates()
        // `all()` drops a spec that is invalid or whose id is taken by the catalogue or another provider.
        assertThat(core.all().map { it.id }).containsAll(ids).doesNotHaveDuplicates()
    }

    @Test
    fun `every spec calls an existing endpoint with its permission and its path variables as required params`() {
        chat.forEach { spec ->
            val request = spec.request!!
            val endpoint = endpoints.singleOrNull { it.verb == request.method && it.path == request.path }
            assertThat(endpoint).describedAs("${request.method} ${request.path}").isNotNull
            assertThat("${spec.permission!!.resource}:${spec.permission!!.action}").describedAs(spec.id).isEqualTo(endpoint!!.permission)
            val placeholders = Regex("\\{([A-Za-z]+)}").findAll(request.path).map { it.groupValues[1] }.toSet()
            assertThat(endpoint.variables).describedAs(spec.id).isEqualTo(placeholders)
            placeholders.forEach { name ->
                val param = spec.params.single { it.name == name }
                assertThat(param.required).isTrue()
                assertThat(param.personal).isFalse()
            }
            val summaryPlaceholders = Regex("\\{([A-Za-z]+)}").findAll(spec.summary!!).map { it.groupValues[1] }.toList()
            assertThat(summaryPlaceholders).isSubsetOf(spec.params.map { it.name })
            assertThat(spec.request!!.path).doesNotContain("validate")
        }
    }

    @Test
    fun `an answer never sends a version, offers the four answers in Portuguese and refers to records by entity`() {
        val answer = chat.single { it.id == "save-answer" }.params.single { it.name == "answer" }
        assertThat(answer.values).containsExactly("yes", "partial", "no", "unknown")
        assertThat(answer.valueLabels).containsEntry("yes", "Sim").containsEntry("partial", "Em parte")
            .containsEntry("no", "Não").containsEntry("unknown", "Não sei")
        chat.filter { it.id.endsWith("answer") }.forEach { assertThat(it.params.map { p -> p.name }).doesNotContain("version") }
        assertThat(chat.single { it.id == "save-answer" }.params.single { it.name == "questionId" }.entity).isEqualTo("question")
        assertThat(chat.single { it.id == "save-assigned-answer" }.params.single { it.name == "questionId" }.entity)
            .isEqualTo("assigned-question")
        val delegate = chat.single { it.id == "delegate-question" }
        assertThat(delegate.params.single { it.name == "assigneeId" }.entity).isEqualTo("analyst")
        assertThat(delegate.params.single { it.name == "dueDate" }).satisfies({ assertThat(it.type).isEqualTo(AssistantParamType.STRING) })
        assertThat(chat.single { it.id == "undelegate-question" }.summary).contains("deixa de a ver")
    }

    @Test
    fun `labels and summaries are Portuguese and descriptions English`() {
        chat.forEach { spec ->
            assertThat(spec.label).matches("[A-ZÁÉÍÓÚÂÊÔÃÕÇ].*")
            assertThat(spec.summary).isNotBlank
            assertThat(spec.description).containsPattern("[Tt]ake|Adds|Saves|Gives|Sets|Reminds")
        }
    }

    // --- the tools -------------------------------------------------------------------------------------------------

    @Test
    fun `list_questionnaire names the questions of the open assessment, with the current answer and section`() {
        val id = started()
        mvc.put("$ASSESSMENTS/$id/answers/CTRL-A-Q1") {
            header("Authorization", bearer("responsible"))
            contentType = MediaType.APPLICATION_JSON
            content = """{"answer": "no"}"""
        }.andExpect { status { isOk() } }

        val result = run("list_questionnaire", "responsible")!!

        assertThat(result.facts.first().value).contains("assessmentId: $id")
        assertThat(result.facts.single { it.label == "CTRL-A-Q1" }.value).contains("secção: CTRL").endsWith("resposta atual: Não")
        assertThat(result.facts.single { it.label == "CTRL-B-Q1" }.value).endsWith("por responder")
        assertThat(result.entities).contains(AssistantEntity("question", "CTRL-A-Q1", "Question A?"))
        assertThat(result.facts.size).isLessThanOrEqualTo(30)
    }

    @Test
    fun `list_questionnaire filters by section and state, and pages with an offset`() {
        started()

        fun ids(args: Map<String, Any?>) = run("list_questionnaire", "responsible", args)?.entities.orEmpty().map { it.id }

        assertThat(ids(mapOf("section" to "ctrl-a"))).containsExactly("CTRL-A-Q1")
        assertThat(ids(mapOf("status" to "answered"))).isEmpty()
        assertThat(ids(mapOf("offset" to 1))).doesNotContain("CTRL-A-Q1").isNotEmpty
        assertThat(ids(mapOf("offset" to 1000))).isEmpty()
        assertThat(ids(mapOf("section" to "NOPE"))).isEmpty()
        assertThat(run("list_questionnaire", "responsible", mapOf("framework" to "gdpr"))).isNull()
    }

    @Test
    fun `list_questionnaire needs assessment answer, an open assessment and the request's own organization`() {
        started()
        val other = UUID.randomUUID()
        scopes.declare(other, SCOPE)

        assertThat(run("list_questionnaire", "consultant")).isNull()
        assertThat(run("list_questionnaire", "analyst")).isNull()
        assertThat(run("list_questionnaire", "responsible", tenant = other)).isNull()
        assertThat(run("list_questionnaire", "responsible", tenant = other, requestTenant = tenant)).isNull()
        assertThat(run("list_questionnaire", "responsible", tenant = tenant, requestTenant = other)).isNull()
        assertThat(tools.single { it.spec.name == "list_questionnaire" }.spec.permission.let { "${it.resource}:${it.action}" })
            .isEqualTo("assessment:answer")
    }

    @Test
    fun `list_questionnaire gives nothing once the assessment is submitted`() {
        val id = started()
        listOf("CTRL-A-Q1", "CTRL-B-Q1", "CTRL-D-Q1").forEach {
            mvc.put("$ASSESSMENTS/$id/answers/$it") {
                header("Authorization", bearer("responsible"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "yes"}"""
            }.andExpect { status { isOk() } }
        }
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", bearer("responsible")) }.andExpect { status { isOk() } }

        assertThat(run("list_questionnaire", "responsible")).isNull()
    }

    @Test
    fun `list_assignable_analysts names the analysts by first name and role, without e-mail, for who may delegate`() {
        team.add(tenant, "sub-ana", "analyst")
        team.add(tenant, "sub-rui", "analyst")
        team.add(tenant, "sub-officer", "responsible")
        val other = UUID.randomUUID()
        scopes.declare(other, SCOPE)
        team.add(other, "sub-other", "analyst")

        val result = run("list_assignable_analysts", "responsible")!!

        assertThat(result.entities.map { it.type }).containsOnly("analyst")
        assertThat(result.entities.map { it.id }).containsExactly("sub-ana", "sub-rui")
        assertThat(result.entities.map { it.label }).containsExactly("Analista", "Analista 2")
        assertThat(result.facts.joinToString { "${it.label}${it.value}" }).doesNotContain("@")
        // The model sees only the facts, so the account id a propose_* param needs is in the fact text.
        result.entities.zip(result.facts.drop(1)).forEach { (entity, fact) -> assertThat(fact.value).contains("id=${entity.id}") }
        assertThat(run("list_assignable_analysts", "analyst")).isNull()
        assertThat(run("list_assignable_analysts", "consultant")).isNull()
        assertThat(run("list_assignable_analysts", "responsible", tenant = other, requestTenant = tenant)).isNull()
        assertThat(run("list_assignable_analysts", "responsible", tenant = other)!!.entities.map { it.id }).containsExactly("sub-other")
    }

    @Test
    fun `list_assignable_analysts gives nothing when the team cannot be read`() {
        team.add(tenant, "sub-ana", "analyst")
        team.unavailable = true
        try {
            assertThat(run("list_assignable_analysts", "responsible")).isNull()
        } finally {
            team.unavailable = false
        }
    }

    @Test
    fun `list_assigned_questions names the assigned questions as records and gives the assessment id`() {
        val id = started()
        tasks.delegate(tenant, "assessment-question", "$id/CTRL-A-Q1", "sub-ana")

        val result = run("list_assigned_questions", "analyst", subject = "sub-ana")!!

        assertThat(result.entities).containsExactly(AssistantEntity("assigned-question", "CTRL-A-Q1", "Question A?"))
        assertThat(result.facts.single { it.label == "CTRL-A-Q1" }.value).contains(id)
        val explained = run("explain_assigned_question", "analyst", mapOf("questionId" to "CTRL-A-Q1"), subject = "sub-ana")!!
        assertThat(explained.entities.single().type).isEqualTo("assigned-question")
        assertThat(explained.facts.single { it.label.startsWith("Avaliação") }.value).isEqualTo(id)
        assertThat(explained.facts.single { it.label == "Resposta atual" }.value).isEqualTo("por responder")
    }

    // --- the cards, against the real endpoints -----------------------------------------------------------------------

    @Test
    fun `a proposed answer becomes a card naming the question, and confirming it saves the answer`() {
        val id = started()
        val entities = run("list_questionnaire", "responsible")!!.entities

        val card = propose("save-answer", mapOf("assessmentId" to id, "questionId" to "CTRL-A-Q1", "answer" to "partial"), entities)

        assertThat(card.summary).contains("«Question A?»")
        assertThat(card.request!!.method).isEqualTo("PUT")
        send(card, bearer("responsible")).andExpect(status().isOk)
        val saved = mvc.get("$ASSESSMENTS/$id") { header("Authorization", bearer("responsible")) }
            .andReturn().response.contentAsString
        assertThat(JsonPath.read<List<String>>(saved, "$..questions[?(@.id=='CTRL-A-Q1')].answer")).containsExactly("partial")
    }

    @Test
    fun `a proposal about a question no tool listed is dropped, so the model cannot pick the record`() {
        val id = started()

        val cards = core.validate(
            listOf(mapOf("actionId" to "save-answer", "params" to mapOf("assessmentId" to id, "questionId" to "CTRL-A-Q1", "answer" to "yes"))),
            listOf("save-answer"), emptyList(),
        )

        assertThat(cards).isEmpty()
    }

    @Test
    fun `an analyst's proposed answer is saved through the assigned-question endpoint, and a consultant may not send it`() {
        val id = started()
        val analyst = "sub-ana"
        tasks.delegate(tenant, "assessment-question", "$id/CTRL-A-Q1", analyst)
        val entities = run("list_assigned_questions", "analyst", subject = analyst)!!.entities

        val card = propose("save-assigned-answer", mapOf("assessmentId" to id, "questionId" to "CTRL-A-Q1", "answer" to "no"), entities)

        send(card, bearer("consultant")).andExpect(status().isForbidden)
        send(card, bearer("analyst", analyst)).andExpect(status().isOk)
        assertThat(
            JsonPath.read<String>(
                mvc.get("$ASSESSMENTS/$id/assigned-questions/CTRL-A-Q1") { header("Authorization", bearer("analyst", analyst)) }
                    .andReturn().response.contentAsString,
                "$.question.answer",
            ),
        ).isEqualTo("no")
    }

    @Test
    fun `delegating and taking a question back work through the real endpoints`() {
        val id = started()
        team.add(tenant, "sub-ana", "analyst")
        val entities = run("list_questionnaire", "responsible")!!.entities + run("list_assignable_analysts", "responsible")!!.entities

        val delegate = propose(
            "delegate-question",
            mapOf("assessmentId" to id, "questionId" to "CTRL-B-Q1", "assigneeId" to "Analista", "dueDate" to "2030-01-31"),
            entities,
        )
        send(delegate, bearer("responsible")).andExpect(status().isOk)
        assertThat(delegated()).contains("$id/CTRL-B-Q1")
        assertThat(delegate.summary).contains("«Analista»")

        val undelegate = propose("undelegate-question", mapOf("assessmentId" to id, "questionId" to "CTRL-B-Q1"), entities)
        assertThat(undelegate.summary).contains("deixa de a ver")
        send(undelegate, bearer("responsible")).andExpect(status().isNoContent)
        assertThat(delegated()).doesNotContain("$id/CTRL-B-Q1")
    }

    @Test
    fun `a roadmap action is proposed by the consultant only, and the endpoint accepts the card's body`() {
        started()
        val card = core.validate(
            listOf(mapOf("actionId" to "create-roadmap-action", "params" to mapOf("title" to "Rever a política de cópias de segurança"))),
            listOf("create-roadmap-action"), emptyList(),
        ).single()

        assertThat(card.summary).isEqualTo("Acrescentar ao roteiro a ação «Rever a política de cópias de segurança».")
        send(card, bearer("responsible")).andExpect(status().isForbidden)
        // The consultant's request is accepted as a body: with no roadmap yet it is a 409, not a 400.
        send(card, bearer("consultant")).andExpect(status().isConflict)
    }
}

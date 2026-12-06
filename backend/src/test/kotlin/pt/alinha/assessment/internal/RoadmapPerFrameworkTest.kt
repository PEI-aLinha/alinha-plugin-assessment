package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.core.compliance.RoadmapActions
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"
private const val ROADMAP = "/api/assessment/roadmap"
private const val ROADMAPS = "/api/assessment/roadmaps"
private const val NIS2 = "nis2-qnrcs"

/** The second framework of the test catalogues; stands in for SOC-CMM, which is its own assessment (ADR 0007). */
private const val OTHER = "gdpr"
private const val SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/** Answers that leave gaps, so each submit plans actions: NIS2 CTRL-A, CTRL-B; GDPR CTRL-G, CTRL-GH. */
private val ANSWERS = mapOf(
    NIS2 to listOf("CTRL-A-Q1" to "no", "CTRL-B-Q1" to "partial", "CTRL-D-Q1" to "yes"),
    OTHER to listOf("CTRL-G-Q1" to "no", "CTRL-GH-Q1" to "partial"),
)

/**
 * One roadmap per assessment, so one current roadmap per framework: submitting one framework never hides another's
 * roadmap, and a proposal lands on the roadmap of the framework it was made for.
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class RoadmapPerFrameworkTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var roadmapActions: RoadmapActions
    @Autowired private lateinit var tenants: TenantContext

    private lateinit var tenant: UUID

    @BeforeEach
    fun newOrganization() {
        tenant = UUID.randomUUID()
        scopes.declare(tenant, SCOPE)
    }

    @AfterEach
    fun signOut() = SecurityContextHolder.clearContext()

    private fun token(role: String, tenant: UUID = this.tenant) = "Bearer $role.${UUID.randomUUID()}.$tenant"

    private fun submitted(framework: String, tenant: UUID = this.tenant) {
        val responsible = token("responsible", tenant)
        val id: String = JsonPath.read(
            mvc.post(ASSESSMENTS) {
                header("Authorization", responsible)
                contentType = MediaType.APPLICATION_JSON
                content = """{"framework": "$framework"}"""
            }.andExpect { status { isCreated() } }.andReturn().response.contentAsString,
            "$.id",
        )
        ANSWERS.getValue(framework).forEach { (question, answer) ->
            mvc.put("$ASSESSMENTS/$id/answers/$question") {
                header("Authorization", responsible)
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "$answer"}"""
            }.andExpect { status { isOk() } }
        }
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", responsible) }.andExpect { status { isOk() } }
    }

    /** Validation (assessment#8) does not exist yet; only after it can the framework start again. */
    private fun resubmitted(framework: String) {
        jdbc.update(
            "update assessment.assessment set status = 'VALIDATED' where tenant_id = ? and framework = ?", tenant, framework,
        )
        submitted(framework)
    }

    private fun get(path: String, tenant: UUID = this.tenant): ResultActionsDsl = mvc.get(path) {
        header("Authorization", token("consultant", tenant))
        header("X-Alinha-Tenant", tenant)
    }

    private fun roadmap(framework: String? = null) = get(if (framework == null) ROADMAP else "$ROADMAP?framework=$framework")

    private fun controls(framework: String? = null): List<String?> =
        JsonPath.read(roadmap(framework).andExpect { status { isOk() } }.andReturn().response.contentAsString, "$.actions[*].controlId")

    private fun propose(title: String, framework: String?): ResultActionsDsl = mvc.post("$ROADMAP/actions") {
        header("Authorization", token("consultant"))
        header("X-Alinha-Tenant", tenant)
        contentType = MediaType.APPLICATION_JSON
        content = if (framework == null) """{"title": "$title"}""" else """{"title": "$title", "framework": "$framework"}"""
    }

    private fun proposed(title: String, framework: String?): String =
        JsonPath.read(propose(title, framework).andExpect { status { isCreated() } }.andReturn().response.contentAsString, "$.id")

    @Test
    fun `each framework's roadmap is read on its own, and a newer submit of another framework hides neither`() {
        submitted(NIS2)
        submitted(OTHER)

        assertThat(controls(NIS2)).containsExactly("CTRL-A", "CTRL-B")
        assertThat(controls(OTHER)).containsExactlyInAnyOrder("CTRL-G", "CTRL-GH")
        roadmap(OTHER).andExpect { jsonPath("$.framework") { value(OTHER) } }
        // Without a framework, the NIS2/QNRCS roadmap, though the other one is newer.
        roadmap().andExpect { jsonPath("$.framework") { value(NIS2) } }
        assertThat(controls()).containsExactly("CTRL-A", "CTRL-B")
    }

    @Test
    fun `without a framework and without NIS2, the newest roadmap is read`() {
        submitted(OTHER)
        roadmap().andExpect { jsonPath("$.framework") { value(OTHER) } }
        roadmap(NIS2).andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("ROADMAP_NOT_FOUND") }
        }
        roadmap("no-such-framework").andExpect { status { isNotFound() } }
    }

    @Test
    fun `the list names every framework with a roadmap, NIS2 first`() {
        get(ROADMAPS).andExpect { jsonPath("$.length()") { value(0) } }
        submitted(OTHER)
        submitted(NIS2)
        val nis2Id: String = JsonPath.read(roadmap(NIS2).andReturn().response.contentAsString, "$.id")

        get(ROADMAPS).andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(2) }
            jsonPath("$[0].framework") { value(NIS2) }
            jsonPath("$[0].frameworkTitle") { value("NIS2 test catalogue v2") }
            jsonPath("$[0].roadmapId") { value(nis2Id) }
            jsonPath("$[0].validated") { value(false) }
            jsonPath("$[1].framework") { value(OTHER) }
            jsonPath("$[1].frameworkTitle") { value("GDPR test catalogue v1") }
        }
    }

    @Test
    fun `a proposal lands on the chosen framework's roadmap, and outlives that framework's next submit only`() {
        submitted(NIS2)
        submitted(OTHER)
        val onOther = proposed("Nomear um encarregado de dados", OTHER)
        val onDefault = proposed("Isolar as cópias de segurança", null)

        fun ids(framework: String): List<String> =
            JsonPath.read(roadmap(framework).andReturn().response.contentAsString, "$.actions[*].id")
        assertThat(ids(OTHER)).contains(onOther).doesNotContain(onDefault)
        assertThat(ids(NIS2)).contains(onDefault).doesNotContain(onOther)

        resubmitted(OTHER)
        assertThat(ids(OTHER).last()).isEqualTo(onOther)
        assertThat(ids(NIS2)).doesNotContain(onOther)
        propose("Ação sem roadmap", "no-such-framework").andExpect { status { isConflict() } }
    }

    @Test
    fun `the core contract proposes on the chosen framework and finds the actions of every current roadmap`() {
        submitted(NIS2)
        submitted(OTHER)
        val nis2Actions: List<String> = JsonPath.read(roadmap(NIS2).andReturn().response.contentAsString, "$.actions[*].id")
        RequestContextHolder.resetRequestAttributes()
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("user", "", "ROLE_consultant")

        val ref = tenants.runAs(TenantId(tenant)) { roadmapActions.addProposed("Nomear um encarregado de dados", OTHER) }
        val none = tenants.runAs(TenantId(tenant)) { roadmapActions.addProposed("Nomear um encarregado", "soc-cmm") }
        val found = tenants.runAs(TenantId(tenant)) { roadmapActions.find(nis2Actions.map(UUID::fromString)) }
        val elsewhere = tenants.runAs(TenantId(UUID.randomUUID())) { roadmapActions.find(nis2Actions.map(UUID::fromString)) }

        assertThat(ref).isNotNull
        assertThat(none).isNull()
        assertThat(found.map { it.id.toString() }).containsExactlyInAnyOrderElementsOf(nis2Actions)
        assertThat(elsewhere).isEmpty()
        val otherRoadmap: String = JsonPath.read(roadmap(OTHER).andReturn().response.contentAsString, "$.id")
        assertThat(requireNotNull(ref).roadmapId.toString()).isEqualTo(otherRoadmap)
    }

    private fun validate(framework: String) {
        jdbc.update(
            "update assessment.assessment set status = 'VALIDATED' where tenant_id = ? and framework = ?", tenant, framework,
        )
    }

    private fun isValidated(): Boolean {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(tenant)) { roadmapActions.isValidated() }
    }

    @Test
    fun `a newer submit of another framework never hides the validated register (ADR 0007)`() {
        submitted(NIS2)
        validate(NIS2)
        assertThat(isValidated()).isTrue()

        // The other framework's roadmap is newer and still a draft: the register follows the NIS2/QNRCS roadmap.
        submitted(OTHER)
        assertThat(isValidated()).isTrue()
    }

    @Test
    fun `another framework's validated roadmap does not open the register while the NIS2 one is a draft`() {
        submitted(OTHER)
        validate(OTHER)
        // Without NIS2/QNRCS, the newest roadmap gates the register, as GET /roadmap shows it.
        assertThat(isValidated()).isTrue()

        submitted(NIS2)
        assertThat(isValidated()).isFalse()
    }

    @Test
    fun `another organization's roadmaps are not listed`() {
        submitted(NIS2)
        val other = UUID.randomUUID()
        scopes.declare(other, SCOPE)
        get(ROADMAPS, tenant = other).andExpect { jsonPath("$.length()") { value(0) } }
        get("$ROADMAP?framework=$NIS2", tenant = other).andExpect { status { isNotFound() } }
    }
}

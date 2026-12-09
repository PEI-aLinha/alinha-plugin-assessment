package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.assessment.internal.persistence.RoadmapRepository
import pt.alinha.core.compliance.RoadmapActions
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import pt.alinha.riskassets.api.RiskLevel
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val ASSESSMENTS = "/api/assessment/assessments"
private const val ROADMAP = "/api/assessment/roadmap"
private const val PARALLEL_PROPOSALS = 4
private const val LOCK_WAIT_SECONDS = 30L
private const val BLOCKED_FOR_MILLIS = 500L
private const val SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/**
 * The roadmap ranked by the risk register (risk-assets#6, US36), with Risk & Assets' public API faked: the contract
 * test on the assessment side. Base order of the submitted assessment: CTRL-A (basic gap, high), CTRL-B (partial, low).
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class RoadmapRiskRankingTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var risks: FakeRiskRegister
    @Autowired private lateinit var roadmapActions: RoadmapActions
    @Autowired private lateinit var reader: RoadmapReader
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var roadmapRows: RoadmapRepository
    @Autowired private lateinit var transactions: PlatformTransactionManager

    private lateinit var tenant: UUID

    @BeforeEach
    fun newOrganization() {
        tenant = UUID.randomUUID()
    }

    @AfterEach
    fun registerUp() {
        risks.failing = false
        risks.crashing = false
        SecurityContextHolder.clearContext()
    }

    private fun token(role: String, tenant: UUID = this.tenant) =
        if (role == "registrant") "Bearer registrant.${UUID.randomUUID()}" else "Bearer $role.${UUID.randomUUID()}.$tenant"

    /** Submits an assessment of [tenant], so it gets a roadmap: CTRL-A first, then CTRL-B. */
    private fun submitted(tenant: UUID = this.tenant) {
        scopes.declare(tenant, SCOPE)
        val responsible = token("responsible", tenant)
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

    /** Validation (assessment#8) does not exist yet; only after it can the organization start the framework again. */
    private fun validated(tenant: UUID = this.tenant) {
        jdbc.update("update assessment.assessment set status = 'VALIDATED' where tenant_id = ?", tenant)
    }

    /** The next assessment of [tenant], whose submit plans a new roadmap. */
    private fun resubmitted(tenant: UUID = this.tenant) {
        validated(tenant)
        submitted(tenant)
    }

    private fun roadmap(role: String = "consultant", tenant: UUID = this.tenant): ResultActionsDsl =
        mvc.get(ROADMAP) {
            header("Authorization", token(role, tenant))
            if (role == "consultant") header("X-Alinha-Tenant", tenant)
        }

    private fun propose(title: String, role: String = "consultant", tenant: UUID = this.tenant): ResultActionsDsl =
        mvc.post("$ROADMAP/actions") {
            header("Authorization", token(role, tenant))
            if (role == "consultant") header("X-Alinha-Tenant", tenant)
            contentType = MediaType.APPLICATION_JSON
            content = """{"title": "$title"}"""
        }

    private fun currentRoadmapId(): UUID =
        UUID.fromString(JsonPath.read(roadmap().andReturn().response.contentAsString, "$.id"))

    private fun actionIds(): List<String> =
        JsonPath.read(roadmap().andReturn().response.contentAsString, "$.actions[*].id")

    private fun controls(): List<String?> =
        JsonPath.read(roadmap().andExpect { status { isOk() } }.andReturn().response.contentAsString, "$.actions[*].controlId")

    private fun auditCount(tenant: UUID = this.tenant) =
        jdbc.queryForObject("select count(*) from audit.audit_event where tenant_id = ?", Long::class.java, tenant)!!

    @Test
    fun `without risks the roadmap keeps its planned order`() {
        submitted()
        roadmap().andExpect {
            status { isOk() }
            jsonPath("$.rankingVersion") { value("roadmap-ranking/1") }
            jsonPath("$.actions[0].controlId") { value("CTRL-A") }
            jsonPath("$.actions[0].baseRank") { value(1) }
            jsonPath("$.actions[0].rank") { value(1) }
            jsonPath("$.actions[0].priority") { value("high") }
            jsonPath("$.actions[0].legalReferences") { isArray() }
            jsonPath("$.actions[1].linkedRisks.length()") { value(0) }
        }
    }

    @Test
    fun `an action linked to a high risk moves up and shows the risk, and goes back when the link is removed`() {
        submitted()
        val (_, ctrlB) = actionIds().map(UUID::fromString)
        val riskId = risks.link(tenant, ctrlB, RiskLevel.HIGH, "Ransomware no servidor")
        roadmap().andExpect {
            status { isOk() }
            jsonPath("$.actions[0].controlId") { value("CTRL-B") }
            jsonPath("$.actions[0].baseRank") { value(2) }
            jsonPath("$.actions[0].rank") { value(1) }
            jsonPath("$.actions[0].linkedRisks[0].riskId") { value(riskId.toString()) }
            jsonPath("$.actions[0].linkedRisks[0].level") { value("high") }
            jsonPath("$.actions[0].linkedRisks[0].title") { value("Ransomware no servidor") }
        }
        risks.reset(tenant)
        assertThat(controls()).containsExactly("CTRL-A", "CTRL-B")
    }

    @Test
    fun `a high risk on the control moves the action up even with a new action id`() {
        submitted()
        risks.linkControl(tenant, "CTRL-B", RiskLevel.HIGH)
        assertThat(controls()).containsExactly("CTRL-B", "CTRL-A")
    }

    @Test
    fun `when the risk register fails the planned order stays, and the roadmap says it is not ranked`() {
        submitted()
        risks.link(tenant, UUID.fromString(actionIds()[1]), RiskLevel.HIGH)
        risks.failing = true
        assertThat(controls()).containsExactly("CTRL-A", "CTRL-B")
        roadmap().andExpect {
            jsonPath("$.rankingVersion") { value("planned-order/1") }
            jsonPath("$.rankingApplied") { value(false) }
        }

        risks.failing = false
        roadmap().andExpect {
            jsonPath("$.rankingVersion") { value("roadmap-ranking/1") }
            jsonPath("$.rankingApplied") { value(true) }
        }
    }

    @Test
    fun `a proposal answers with the rank a read gives, even when a risk already moved it up`() {
        submitted()
        // The first proposal is linked to a high risk, so it leads; the next one must answer the rank a read gives it.
        val created = propose("Isolar as cópias de segurança").andReturn().response.contentAsString
        val id = UUID.fromString(JsonPath.read<String>(created, "$.id"))
        risks.link(tenant, id, RiskLevel.HIGH)

        val second = propose("Formar a equipa em phishing").andExpect {
            status { isCreated() }
            jsonPath("$.baseRank") { value(4) }
            jsonPath("$.rank") { value(4) }
        }.andReturn().response.contentAsString
        val secondId: String = JsonPath.read(second, "$.id")
        roadmap().andExpect {
            jsonPath("$.actions[0].id") { value(id.toString()) }
            jsonPath("$.actions[3].id") { value(secondId) }
            jsonPath("$.actions[3].rank") { value(4) }
        }
    }

    @Test
    fun `a proposal waits for the lock on the current roadmap, so it never takes a place another write is taking`() {
        submitted()
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val holder = pool.submit {
                tenants.runAs(TenantId(tenant)) {
                    TransactionTemplate(transactions).executeWithoutResult {
                        roadmapRows.findForUpdateById(currentRoadmapId())
                        locked.countDown()
                        release.await(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)
                    }
                }
            }
            assertThat(locked.await(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()
            val proposal = pool.submit<Int> { propose("Isolar as cópias de segurança").andReturn().response.status }

            Thread.sleep(BLOCKED_FOR_MILLIS)
            assertThat(proposal.isDone).describedAs("the proposal must wait for the roadmap row lock").isFalse()

            release.countDown()
            holder.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)
            assertThat(proposal.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(201)
        } finally {
            release.countDown()
            pool.shutdown()
        }
        assertThat(actionIds()).hasSize(3)
    }

    @Test
    fun `an Error while reading the register is not taken for an unavailable register`() {
        submitted()
        risks.crashing = true
        RequestContextHolder.resetRequestAttributes()
        // As the consultant: the client's people read only a validated roadmap (RF22).
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("user", "", "ROLE_consultant")
        assertThatThrownBy { tenants.runAs(TenantId(tenant)) { reader.current() } }
            .isInstanceOf(AssertionError::class.java)
    }

    @Test
    fun `a proposal outlives the next submit, keeping its id and its linked risk`() {
        submitted()
        val first: String = JsonPath.read(propose("Isolar as cópias de segurança").andReturn().response.contentAsString, "$.id")
        val plannedBefore = actionIds().filterNot { it == first }
        risks.link(tenant, UUID.fromString(first), RiskLevel.HIGH)

        resubmitted()

        roadmap().andExpect {
            jsonPath("$.actions.length()") { value(3) }
            jsonPath("$.actions[0].id") { value(first) }
            jsonPath("$.actions[0].baseRank") { value(3) }
            jsonPath("$.actions[0].linkedRisks.length()") { value(1) }
        }
        assertThat(actionIds()).doesNotContainAnyElementsOf(plannedBefore)
        propose("Formar a equipa em phishing").andExpect { jsonPath("$.rank") { value(4) } }
        val second = actionIds().last()
        resubmitted()
        assertThat(actionIds().filter { it == first || it == second }).containsExactly(first, second)
        assertThat(actionIds().last()).isEqualTo(second)

        RequestContextHolder.resetRequestAttributes()
        val found = tenants.runAs(TenantId(tenant)) { roadmapActions.find((plannedBefore + first).map(UUID::fromString)) }
        assertThat(found.map { it.id.toString() }).containsExactly(first)
        // A ref names the roadmap the action belongs to, not the current one.
        val madeOn = jdbc.queryForObject(
            "select roadmap_id from assessment.roadmap_action where id = ?", UUID::class.java, UUID.fromString(first),
        )
        assertThat(found.single().roadmapId).isEqualTo(madeOn)
    }

    @Test
    fun `another organization's proposals never join this roadmap`() {
        submitted()
        val other = UUID.randomUUID()
        submitted(other)
        val theirs: String = JsonPath.read(
            propose("Isolar as cópias de segurança", tenant = other).andReturn().response.contentAsString, "$.id",
        )
        resubmitted()

        assertThat(actionIds()).hasSize(2).doesNotContain(theirs)
        RequestContextHolder.resetRequestAttributes()
        assertThat(tenants.runAs(TenantId(tenant)) { roadmapActions.find(listOf(UUID.fromString(theirs))) }).isEmpty()
    }

    @Test
    fun `another organization's risks do not move this roadmap`() {
        submitted()
        val other = UUID.randomUUID()
        risks.link(other, UUID.fromString(actionIds()[1]), RiskLevel.HIGH)
        assertThat(controls()).containsExactly("CTRL-A", "CTRL-B")
    }

    @Test
    fun `no roadmap yet is a 404, and proposing to it a 409`() {
        roadmap().andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("ROADMAP_NOT_FOUND") }
        }
        propose("Isolar as cópias de segurança").andExpect { status { isConflict() } }
        assertThat(auditCount()).isZero()
    }

    @Test
    fun `a proposed action goes last, low priority, and is audited with ids only`() {
        submitted()
        val before = auditCount()
        val body = propose("Isolar as cópias de segurança da rede").andExpect {
            status { isCreated() }
            jsonPath("$.proposed") { value(true) }
            jsonPath("$.controlId") { value(null) }
            jsonPath("$.dueOn") { value(null) }
            jsonPath("$.priority") { value("low") }
            jsonPath("$.rank") { value(3) }
        }.andReturn().response.contentAsString
        val id: String = JsonPath.read(body, "$.id")
        assertThat(actionIds().last()).isEqualTo(id)
        assertThat(auditCount()).isEqualTo(before + 1)
        val details = jdbc.queryForObject(
            "select details::text from audit.audit_event where tenant_id = ? and action = 'roadmap.action.propose'",
            String::class.java, tenant,
        )
        assertThat(details).contains(id).doesNotContain("cópias")
        // Linked to a high risk, it moves to the top.
        risks.link(tenant, UUID.fromString(id), RiskLevel.HIGH)
        assertThat(actionIds().first()).isEqualTo(id)
    }

    @Test
    fun `proposals sent at the same time each get their own place`() {
        submitted()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(PARALLEL_PROPOSALS)
        val statuses = (1..PARALLEL_PROPOSALS).map { n ->
            pool.submit<Int> { start.await(); propose("Ação proposta $n").andReturn().response.status }
        }
        start.countDown()
        val results = statuses.map { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()
        assertThat(results).containsOnly(201)
        assertThat(actionIds()).hasSize(2 + PARALLEL_PROPOSALS).doesNotHaveDuplicates()
    }

    @Test
    fun `a proposal needs a short description`() {
        submitted()
        val before = auditCount()
        propose("abc").andExpect {
            status { isUnprocessableContent() }
            jsonPath("$.errors[0].field") { value("title") }
        }
        assertThat(auditCount()).isEqualTo(before)
    }

    @ParameterizedTest(name = "{0} {1} -> {2}")
    @CsvSource(
        "consultant,GET,200", "consultant,POST,201",
        // The Designated Officer reads it only once validated (RF22): 409 until then.
        "responsible,GET,409", "responsible,POST,403",
        "analyst,GET,403", "analyst,POST,403",
        "registrant,GET,403", "registrant,POST,403",
    )
    fun `only the consultant reads and extends the roadmap until it is validated`(role: String, method: String, expected: Int) {
        submitted()
        val before = auditCount()
        val result = if (method == "GET") roadmap(role) else propose("Formar a equipa em phishing", role)
        result.andExpect { status { isEqualTo(expected) } }
        if (expected == 403) assertThat(auditCount()).isEqualTo(before)
    }

    @Test
    fun `the core contract finds only the current organization's actions`() {
        submitted()
        val mine = actionIds().map(UUID::fromString)
        val other = UUID.randomUUID()
        submitted(other)
        RequestContextHolder.resetRequestAttributes()
        val found = tenants.runAs(TenantId(other)) { roadmapActions.find(mine) }
        assertThat(found).isEmpty()
        val own = tenants.runAs(TenantId(tenant)) { roadmapActions.find(mine + UUID.randomUUID()) }
        assertThat(own.map { it.id }).containsExactlyInAnyOrderElementsOf(mine)
        assertThat(own.map { it.controlId }).containsExactlyInAnyOrder("CTRL-A", "CTRL-B")
    }

    @Test
    fun `the core contract proposes an action for the current organization, audited, and nothing without a roadmap`() {
        submitted()
        val before = auditCount()
        RequestContextHolder.resetRequestAttributes()
        callerWithRole("consultant")

        val ref = tenants.runAs(TenantId(tenant)) { roadmapActions.addProposed("Isolar as cópias de segurança") }
        val none = tenants.runAs(TenantId(UUID.randomUUID())) { roadmapActions.addProposed("Isolar as cópias de segurança") }

        assertThat(ref).isNotNull
        assertThat(ref!!.controlId).isNull()
        assertThat(actionIds().last()).isEqualTo(ref.id.toString())
        assertThat(auditCount()).isEqualTo(before + 1)
        assertThat(none).isNull()
    }

    /** Validation itself comes with assessment#8: until then the status is set directly. */
    private fun validate(tenant: UUID) {
        jdbc.update("update assessment.assessment set status = 'VALIDATED' where tenant_id = ?", tenant)
    }

    private fun isValidated(tenant: UUID): Boolean {
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(tenant)) { roadmapActions.isValidated() }
    }

    @Test
    fun `the roadmap counts as validated only for its organization, and only while the latest one is (alinha#240)`() {
        assertThat(isValidated(tenant)).isFalse()
        val other = UUID.randomUUID()
        submitted()
        submitted(other)

        validate(other)
        assertThat(isValidated(tenant)).isFalse()
        assertThat(isValidated(other)).isTrue()

        validate(tenant)
        assertThat(isValidated(tenant)).isTrue()

        // A newer submission plans a newer roadmap, still a draft: the older validated one no longer counts.
        submitted()
        assertThat(isValidated(tenant)).isFalse()
        assertThat(isValidated(other)).isTrue()
    }

    @ParameterizedTest
    @CsvSource("responsible", "analyst")
    fun `the core contract refuses a caller without roadmap edit, and nothing is saved or audited`(role: String) {
        submitted()
        val before = auditCount()
        val planned = actionIds()
        RequestContextHolder.resetRequestAttributes()
        callerWithRole(role)

        assertThatThrownBy { tenants.runAs(TenantId(tenant)) { roadmapActions.addProposed("Isolar as cópias de segurança") } }
            .isInstanceOf(AccessDeniedException::class.java)

        SecurityContextHolder.clearContext()
        assertThat(actionIds()).isEqualTo(planned)
        assertThat(auditCount()).isEqualTo(before)
    }

    @Test
    fun `the core contract checks the title again, whatever its caller checked, and saves nothing out of bounds`() {
        submitted()
        val before = auditCount()
        val planned = actionIds()
        RequestContextHolder.resetRequestAttributes()
        callerWithRole("consultant")

        listOf("", "    ", "abc ", "x".repeat(PROPOSAL_TITLE_MAX + 1)).forEach { title ->
            assertThatThrownBy { tenants.runAs(TenantId(tenant)) { roadmapActions.addProposed(title) } }
                .isInstanceOf(IllegalArgumentException::class.java)
        }

        SecurityContextHolder.clearContext()
        assertThat(actionIds()).isEqualTo(planned)
        assertThat(auditCount()).isEqualTo(before)
    }

    private fun callerWithRole(role: String) {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("user", "", "ROLE_$role")
    }
}

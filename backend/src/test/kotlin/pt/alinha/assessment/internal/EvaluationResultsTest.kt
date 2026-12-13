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
import pt.alinha.core.compliance.ControlRules
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.compliance.Evaluation
import pt.alinha.core.compliance.EvaluationResults
import pt.alinha.core.compliance.GapReason
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"

/** Important entity: nis2-qnrcs v2 cut to substantial, so CTRL-A, CTRL-B and CTRL-D (3 questions). */
private const val IMPORTANT_SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/**
 * The whole evaluation is stored with the assessment and read back through the core's EvaluationResults
 * (alinha#235, assessment#27): domain levels, gaps and their reasons are no longer lost after submit.
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class EvaluationResultsTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var evaluations: EvaluationResults

    private lateinit var tenant: UUID
    private lateinit var responsible: String

    @BeforeEach
    fun newOrganization() {
        tenant = UUID.randomUUID()
        responsible = "responsible.${UUID.randomUUID()}.$tenant"
        scopes.declare(tenant, IMPORTANT_SCOPE)
    }

    /** CTRL-A and CTRL-D in place, CTRL-B partial; submitted. */
    private fun submitted(): String {
        val body = mvc.post(ASSESSMENTS) {
            header("Authorization", "Bearer $responsible")
            contentType = MediaType.APPLICATION_JSON
            content = """{"framework": "nis2-qnrcs"}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        val id: String = JsonPath.read(body, "$.id")
        mapOf("CTRL-A-Q1" to "yes", "CTRL-B-Q1" to "partial", "CTRL-D-Q1" to "yes").forEach { (question, value) ->
            mvc.put("$ASSESSMENTS/$id/answers/$question") {
                header("Authorization", "Bearer $responsible")
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "$value"}"""
            }.andExpect { status { isOk() } }
        }
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", "Bearer $responsible") }
            .andExpect { status { isOk() } }
        return id
    }

    /** Like the other tests: runAs refuses to run inside the test's mock request. */
    private fun latest(of: UUID = tenant, framework: String = "nis2-qnrcs"): Evaluation? {
        val request = RequestContextHolder.getRequestAttributes()
        RequestContextHolder.resetRequestAttributes()
        try {
            return tenants.runAs(TenantId(of)) { evaluations.latest(framework) }
        } finally {
            RequestContextHolder.setRequestAttributes(request)
        }
    }

    private fun of(id: String, of: UUID = tenant, framework: String = "nis2-qnrcs"): Evaluation? {
        val request = RequestContextHolder.getRequestAttributes()
        RequestContextHolder.resetRequestAttributes()
        try {
            return tenants.runAs(TenantId(of)) { evaluations.of(framework, UUID.fromString(id)) }
        } finally {
            RequestContextHolder.setRequestAttributes(request)
        }
    }

    @Test
    fun `the evaluation of exactly one assessment comes back, and nothing of another organization, framework or id`() {
        val id = submitted()

        assertThat(of(id)).isNotNull
        assertThat(of(id)!!.coverage).isEqualTo(latest()!!.coverage)
        assertThat(of(UUID.randomUUID().toString())).isNull()
        assertThat(of(id, of = UUID.randomUUID())).isNull()
        assertThat(of(id, framework = "soc-cmm")).isNull()
    }

    @Test
    fun `the latest evaluation comes back whole, with domain levels, gaps and reasons`() {
        submitted()

        val evaluation = latest()

        assertThat(evaluation).isNotNull
        evaluation!!
        assertThat(evaluation.engineVersion).isEqualTo(ControlRules.VERSION)
        assertThat(evaluation.currentLevel).isEqualTo("basic")
        assertThat(evaluation.targetLevel).isEqualTo("substantial")
        assertThat(evaluation.framework).isEqualTo("nis2-qnrcs")
        assertThat(evaluation.domains).isNotEmpty
        assertThat(evaluation.gaps.map { it.controlId to it.reason }).containsExactly("CTRL-B" to GapReason.ANSWERED_PARTIAL)
        assertThat(evaluation.gaps.single().status).isEqualTo(ControlStatus.PARTIAL)
    }

    @Test
    fun `the evaluation is stored with the result, gaps and domains included`() {
        val id = submitted()

        val stored = jdbc.queryForMap(
            """select evaluation->'gaps'->0->>'controlId' as gap, evaluation->'gaps'->0->>'reason' as reason,
                      jsonb_array_length(evaluation->'domains') as domains
               from assessment.result where assessment_id = ?::uuid""",
            id,
        )
        assertThat(stored["gap"]).isEqualTo("CTRL-B")
        assertThat(stored["reason"]).isNotNull()
        assertThat(stored["domains"] as Int).isPositive()
    }

    @Test
    fun `nothing before a submit, for another framework or for another organization`() {
        assertThat(latest()).isNull()

        submitted()

        assertThat(latest(framework = "soc-cmm")).isNull()
        assertThat(latest(of = UUID.randomUUID())).isNull()
    }

    @Test
    fun `the latest is the most recently evaluated, not the most recently changed assessment`() {
        val older = submitted()
        jdbc.update("update assessment.assessment set status = 'VALIDATED' where id = ?::uuid", older)
        val newer = submitted()
        jdbc.update("update assessment.assessment set updated_at = now() + interval '1 day' where id = ?::uuid", older)
        jdbc.update(
            """update assessment.result set evaluation = jsonb_set(evaluation, '{currentLevel}', '"substantial"')
               where assessment_id = ?::uuid""",
            newer,
        )

        assertThat(latest()?.currentLevel).isEqualTo("substantial")
    }

    @Test
    fun `a stored evaluation that can no longer be read is not served`() {
        val id = submitted()
        jdbc.update(
            """update assessment.result set evaluation = '{"framework": 1}'::jsonb where assessment_id = ?::uuid""",
            id,
        )

        assertThat(latest()).isNull()
    }

    @Test
    fun `a result stored before the whole evaluation was kept is not served as one`() {
        val id = submitted()
        jdbc.update("update assessment.result set evaluation = null where assessment_id = ?::uuid", id)

        assertThat(latest()).isNull()
    }
}

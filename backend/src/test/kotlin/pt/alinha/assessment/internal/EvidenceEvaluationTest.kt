package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import pt.alinha.pluginapi.EvidenceOutcome.NOT_SATISFIED
import pt.alinha.pluginapi.EvidenceOutcome.SATISFIED
import pt.alinha.pluginapi.EvidenceStrength
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** assessment#70: the submit gives the providers' evidence to the Compliance Engine. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class EvidenceEvaluationTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var recorder: ProviderEvidenceRecorder

    private lateinit var org: AssessmentDriver
    private val run = Instant.now().truncatedTo(ChronoUnit.MICROS)

    @BeforeEach
    fun organization() {
        org = AssessmentDriver(mvc, UUID.randomUUID())
        scopes.declare(org.tenant, THREE_CONTROLS_SCOPE)
    }

    private fun control(body: String, id: String): Map<String, Any?> =
        JsonPath.read<List<Map<String, Any?>>>(body, "$.controls[?(@.controlId == '$id')]").single()

    @Test
    fun `a yes answer with failed evidence is a gap, with the reason and the provider`() {
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        val id = org.answered().also(org::submit)

        val failed = control(org.results(id), "CTRL-A")
        assertThat(failed["status"]).isEqualTo("gap")
        assertThat(failed["reason"]).isEqualTo("evidence-failed")
        assertThat(failed["evidenceProviders"]).isEqualTo(listOf("code-repository"))
        val passing = control(org.results(id), "CTRL-B")
        assertThat(passing["status"]).isEqualTo("compliant")
        assertThat(passing["reason"]).isNull()
        assertThat(passing["evidenceProviders"]).isEqualTo(emptyList<String>())
        assertThat(
            jdbc.queryForList(
                """select a.control_id from assessment.roadmap r join assessment.roadmap_action a on a.roadmap_id = r.id
                   where r.assessment_id = ?::uuid""",
                String::class.java, id,
            ),
        ).containsExactly("CTRL-A")
    }

    @Test
    fun `the evidence used is kept with the result, so a later run does not change it`() {
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        val id = org.answered().also(org::submit)
        val before = org.results(id)

        recorder.collected(org.tenant, run.plusSeconds(60), SATISFIED, "CTRL-A")

        val after = org.results(id)
        assertThat(control(after, "CTRL-A")).isEqualTo(control(before, "CTRL-A"))
        val stored = jdbc.queryForMap(
            """select evidence->0->>'controlId' as control, evidence->0->>'outcome' as outcome,
                      evidence->0->>'provider' as provider, evidence->0->>'strength' as strength
               from assessment.result where assessment_id = ?::uuid""",
            id,
        )
        assertThat(stored).containsEntry("control", "CTRL-A").containsEntry("outcome", "NOT_SATISFIED")
            .containsEntry("provider", "code-repository").containsEntry("strength", "TECHNICALLY_VERIFIED")
    }

    @Test
    fun `weak failed evidence does not fail a control, and without evidence nothing changes`() {
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A", strength = EvidenceStrength.SELF_REPORTED)
        val id = org.answered("A" to "yes", "B" to "partial", "D" to "yes").also(org::submit)

        assertThat(control(org.results(id), "CTRL-A")["status"]).isEqualTo("compliant")
        assertThat(control(org.results(id), "CTRL-B")["reason"]).isEqualTo("answered-partial")
    }

    @Test
    fun `another organization's evidence is never used`() {
        recorder.collected(UUID.randomUUID(), run, NOT_SATISFIED, "CTRL-A")
        val id = org.answered().also(org::submit)

        assertThat(control(org.results(id), "CTRL-A")["status"]).isEqualTo("compliant")
    }
}

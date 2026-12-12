package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.hamcrest.Matchers.closeTo
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.notNullValue
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import pt.alinha.assessment.events.AssessmentEvaluated
import pt.alinha.assessment.events.AssessmentSubmitted
import pt.alinha.assessment.internal.domain.RoadmapRules
import pt.alinha.core.compliance.ControlRules
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"

/** Important entity: nis2-qnrcs v2 cut to substantial, so CTRL-A (basic), CTRL-B (substantial), CTRL-D (basic). */
private const val IMPORTANT_SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/** Submit and results (assessment#5): one transaction, audited, published, consultant-only results. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
@RecordApplicationEvents
class SubmitAssessmentTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var events: ApplicationEvents
    @Autowired private lateinit var scopes: FakeApplicabilityQuery

    private lateinit var tenant: UUID
    private lateinit var responsible: String
    private lateinit var consultant: String

    @BeforeEach
    fun newOrganization() {
        tenant = UUID.randomUUID()
        responsible = "responsible.${UUID.randomUUID()}.$tenant"
        consultant = "consultant.${UUID.randomUUID()}.$tenant"
        scopes.declare(tenant, IMPORTANT_SCOPE)
    }

    private fun started(): String {
        val body = mvc.post(ASSESSMENTS) {
            header("Authorization", "Bearer $responsible")
            contentType = MediaType.APPLICATION_JSON
            content = """{"framework": "nis2-qnrcs"}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        return JsonPath.read(body, "$.id")
    }

    private fun answer(id: String, question: String, value: String) =
        mvc.put("$ASSESSMENTS/$id/answers/$question") {
            header("Authorization", "Bearer $responsible")
            contentType = MediaType.APPLICATION_JSON
            content = """{"answer": "$value"}"""
        }.andExpect { status { isOk() } }

    /** CTRL-A and CTRL-D in place, CTRL-B partial: basic reached, 2 of 3 controls compliant. */
    private fun answeredAll(): String = started().also {
        answer(it, "CTRL-A-Q1", "yes")
        answer(it, "CTRL-B-Q1", "partial")
        answer(it, "CTRL-D-Q1", "yes")
    }

    private fun submit(id: String, token: String = responsible): ResultActionsDsl =
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", "Bearer $token") }

    private fun results(id: String, token: String = consultant): ResultActionsDsl =
        mvc.get("$ASSESSMENTS/$id/results") {
            header("Authorization", "Bearer $token")
            if (token.startsWith("consultant.")) header("X-Alinha-Tenant", tenant.toString())
        }

    private fun auditActions(id: String): List<String> = jdbc.queryForList(
        "select action from audit.audit_event where entity_id = ? order by occurred_at, id", String::class.java, id,
    ).requireNoNulls()

    private fun status(id: String): String =
        jdbc.queryForObject("select status from assessment.assessment where id = ?::uuid", String::class.java, id)!!

    @Test
    fun `submit freezes the answers, computes the results and audits both steps`() {
        val id = answeredAll()

        submit(id).andExpect {
            status { isOk() }
            jsonPath("$.id") { value(id) }
            jsonPath("$.status") { value("evaluated") }
            jsonPath("$.progress.answered") { value(3) }
        }

        assertThat(status(id)).isEqualTo("EVALUATED")
        assertThat(auditActions(id).takeLast(2)).containsExactly("assessment.submitted", "assessment.evaluated")
        val evaluated = jdbc.queryForMap(
            """select details->>'engineVersion' as engine, details::text as details
               from audit.audit_event where entity_id = ? and action = 'assessment.evaluated'""",
            id,
        )
        assertThat(evaluated["engine"]).isEqualTo(ControlRules.VERSION)
        // The Designated Officer reads the audit history (audit:read): the figures stay out of it until the
        // consultant validates them (assessment#8). The results table keeps them.
        assertThat(evaluated["details"] as String)
            .doesNotContain("currentLevel", "targetLevel", "coverage")
        val submitted = jdbc.queryForMap(
            """select details->>'answered' as answered, details->>'questions' as questions
               from audit.audit_event where entity_id = ? and action = 'assessment.submitted'""",
            id,
        )
        assertThat(submitted["answered"]).isEqualTo("3")
        assertThat(submitted["questions"]).isEqualTo("3")
    }

    private fun roadmapActions(id: String): List<Map<String, Any?>> = jdbc.queryForList(
        """select a.position, a.control_id, a.title, a.priority, a.owner, a.due_on::text as due_on,
                  a.legal_references::text as legal_references, a.evidence::text as evidence,
                  r.rules_version, r.generated_at::date::text as generated_on
           from assessment.roadmap r join assessment.roadmap_action a on a.roadmap_id = r.id
           where r.assessment_id = ?::uuid order by a.position""",
        id,
    )

    private fun roadmapCount(id: String): Int =
        jdbc.queryForObject("select count(*) from assessment.roadmap where assessment_id = ?::uuid", Int::class.java, id)!!

    @Test
    fun `submit plans one roadmap action per control that is not compliant, and audits it`() {
        val id = answeredAll()
        submit(id).andExpect { status { isOk() } }

        val actions = roadmapActions(id)
        assertThat(actions).hasSize(1)
        val action = actions.single()
        assertThat(action["control_id"]).isEqualTo("CTRL-B")
        assertThat(action["title"]).isEqualTo("Substantial control")
        assertThat(action["priority"]).isEqualTo("LOW")
        assertThat(action["owner"]).isEqualTo("RESPONSIBLE")
        assertThat(action["legal_references"]).isEqualTo("""["Test reference 1"]""")
        assertThat(action["evidence"]).isEqualTo("""["Evidence B."]""")
        assertThat(action["rules_version"]).isEqualTo(RoadmapRules.VERSION)
        val generatedOn = java.time.LocalDate.parse(action["generated_on"] as String)
        assertThat(action["due_on"]).isEqualTo(generatedOn.plusDays(180).toString())

        val audited = jdbc.queryForMap(
            """select entity_type, details::text as details
               from audit.audit_event where action = 'roadmap.generate' and details->>'assessmentId' = ?""",
            id,
        )
        assertThat(audited["entity_type"]).isEqualTo("roadmap")
        // The number of actions is the number of controls not compliant: kept out until validation (assessment#8).
        assertThat(audited["details"] as String).doesNotContain("actions")

        val tenants = jdbc.queryForList(
            """select r.tenant_id from assessment.roadmap r where r.assessment_id = ?::uuid
               union select a.tenant_id from assessment.roadmap_action a
                     join assessment.roadmap r on r.id = a.roadmap_id where r.assessment_id = ?::uuid""",
            UUID::class.java, id, id,
        )
        assertThat(tenants).containsExactly(tenant)
    }

    @Test
    fun `the audit trail records the roadmap after the evaluation it is planned from`() {
        val id = answeredAll()
        submit(id).andExpect { status { isOk() } }

        // Timestamps are compared instead of the row order: two events of one transaction may share a microsecond, and
        // the id that would break the tie is random.
        val history = jdbc.queryForList(
            """select action, occurred_at from audit.audit_event
               where (entity_id = ? or details->>'assessmentId' = ?)
                 and action in ('assessment.submitted', 'assessment.evaluated', 'roadmap.generate')""",
            id, id,
        )
        assertThat(history.map { it["action"] })
            .containsExactlyInAnyOrder("assessment.submitted", "assessment.evaluated", "roadmap.generate")
        val at = history.associate { it["action"] to it["occurred_at"] as java.sql.Timestamp }
        assertThat(at.getValue("assessment.evaluated")).isAfterOrEqualTo(at.getValue("assessment.submitted"))
        assertThat(at.getValue("roadmap.generate")).isAfterOrEqualTo(at.getValue("assessment.evaluated"))
    }

    @Test
    fun `a gap in a basic control is the first and most urgent action`() {
        val id = started()
        answer(id, "CTRL-A-Q1", "no")
        answer(id, "CTRL-B-Q1", "partial")
        answer(id, "CTRL-D-Q1", "yes")
        submit(id).andExpect { status { isOk() } }

        assertThat(roadmapActions(id).map { it["control_id"] to it["priority"] })
            .containsExactly("CTRL-A" to "HIGH", "CTRL-B" to "LOW")
    }

    @Test
    fun `a fully compliant assessment gets an empty roadmap`() {
        val id = started()
        answer(id, "CTRL-A-Q1", "yes")
        answer(id, "CTRL-B-Q1", "yes")
        answer(id, "CTRL-D-Q1", "yes")
        submit(id).andExpect { status { isOk() } }

        assertThat(roadmapCount(id)).isEqualTo(1)
        assertThat(roadmapActions(id)).isEmpty()
    }

    @Test
    fun `the results store level ids of the catalogue's scale, not enum names`() {
        val id = answeredAll()
        submit(id).andExpect { status { isOk() } }

        val stored = jdbc.queryForMap(
            """select current_level, target_level, controls->1->>'level' as control_level
               from assessment.result where assessment_id = ?::uuid""",
            id,
        )
        assertThat(stored["current_level"]).isEqualTo("basic")
        assertThat(stored["target_level"]).isEqualTo("substantial")
        assertThat(stored["control_level"]).isEqualTo("substantial")
    }

    @Test
    fun `a stored control missing from the questionnaire keeps its id as the title`() {
        val id = answeredAll()
        submit(id).andExpect { status { isOk() } }
        jdbc.update(
            """update assessment.result
               set controls = controls || '[{"controlId": "CTRL-GONE", "level": "basic", "status": "GAP"}]'::jsonb
               where assessment_id = ?::uuid""",
            id,
        )

        results(id).andExpect {
            status { isOk() }
            jsonPath("$.controls[3].controlId") { value("CTRL-GONE") }
            jsonPath("$.controls[3].title") { value("CTRL-GONE") }
        }
    }

    @Test
    fun `the consultant sees the results, in catalogue order with the control titles`() {
        val id = answeredAll()
        submit(id).andExpect { status { isOk() } }

        results(id).andExpect {
            status { isOk() }
            jsonPath("$.assessmentId") { value(id) }
            jsonPath("$.evaluatedAt") { value(notNullValue()) }
            jsonPath("$.engineVersion") { value(ControlRules.VERSION) }
            jsonPath("$.currentLevel") { value("basic") }
            jsonPath("$.targetLevel") { value("substantial") }
            jsonPath("$.coverage") { value(closeTo(2.0 / 3, 1e-9)) }
            jsonPath("$.controls[*].controlId") { value(contains("CTRL-A", "CTRL-B", "CTRL-D")) }
            jsonPath("$.controls[*].status") { value(contains("compliant", "partial", "compliant")) }
            jsonPath("$.controls[0].title") { value("Basic control") }
            jsonPath("$.controls[1].level") { value("substantial") }
        }
    }

    @Test
    fun `a gap in a basic control gives no current level`() {
        val id = started()
        answer(id, "CTRL-A-Q1", "unknown")
        answer(id, "CTRL-B-Q1", "yes")
        answer(id, "CTRL-D-Q1", "yes")
        submit(id).andExpect { status { isOk() } }

        results(id).andExpect {
            jsonPath("$.currentLevel") { value(nullValue()) }
            jsonPath("$.controls[0].status") { value("gap") }
        }
    }

    @Test
    fun `submit publishes AssessmentSubmitted and AssessmentEvaluated for the organization`() {
        val id = answeredAll()
        submit(id).andExpect { status { isOk() } }

        val submitted = events.stream(AssessmentSubmitted::class.java).filter { it.assessmentId.toString() == id }.toList()
        val evaluated = events.stream(AssessmentEvaluated::class.java).filter { it.assessmentId.toString() == id }.toList()
        assertThat(submitted).hasSize(1)
        assertThat(evaluated).hasSize(1)
        assertThat(submitted.single().tenantId.value).isEqualTo(tenant)
        assertThat(evaluated.single().correlationId).isEqualTo(submitted.single().correlationId)
        assertThat(evaluated.single().framework).isEqualTo("nis2-qnrcs")
        assertThat(evaluated.single().catalogueVersion).isEqualTo(2)
    }

    @Test
    fun `AssessmentEvaluated carries the engine's figures, the same as the stored results`() {
        val id = answeredAll()
        submit(id).andExpect { status { isOk() } }

        val evaluated = events.stream(AssessmentEvaluated::class.java).filter { it.assessmentId.toString() == id }.toList().single()
        val stored = jdbc.queryForMap(
            "select coverage, engine_version from assessment.result where assessment_id = ?::uuid", id,
        )
        assertThat(evaluated.coverage).isEqualTo((stored["coverage"] as Number).toDouble())
        assertThat(evaluated.engineVersion).isEqualTo(stored["engine_version"])
        // The denominator of the coverage: every control the engine evaluated.
        assertThat(evaluated.evaluatedControls).isEqualTo(
            jdbc.queryForObject(
                "select count(*) from assessment.result r, jsonb_array_elements(r.controls::jsonb) c " +
                    "where r.assessment_id = ?::uuid",
                Int::class.java, id,
            ),
        )
        // One gap per control that is not compliant in the stored results.
        assertThat(evaluated.openGaps).isEqualTo(
            jdbc.queryForObject(
                "select count(*) from assessment.result r, jsonb_array_elements(r.controls::jsonb) c " +
                    "where r.assessment_id = ?::uuid and c->>'status' <> 'COMPLIANT'",
                Int::class.java, id,
            ),
        )
    }

    @Test
    fun `unanswered questions are a 422 that lists them, and nothing changes`() {
        val id = started()
        answer(id, "CTRL-A-Q1", "yes")

        submit(id).andExpect {
            status { isUnprocessableContent() }
            jsonPath("$.code") { value("ASSESSMENT_INCOMPLETE") }
            jsonPath("$.unanswered") { value(contains("CTRL-B-Q1", "CTRL-D-Q1")) }
        }
        assertThat(status(id)).isEqualTo("DRAFT")
        assertThat(auditActions(id)).doesNotContain("assessment.submitted", "assessment.evaluated")
        assertThat(roadmapCount(id)).isZero()
        assertThat(events.stream(AssessmentSubmitted::class.java).filter { it.assessmentId.toString() == id }).isEmpty()
    }

    @Test
    fun `a second submit is a 409 and the answers stay frozen`() {
        val id = answeredAll()
        submit(id).andExpect { status { isOk() } }

        submit(id).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_EDITABLE") }
        }
        mvc.put("$ASSESSMENTS/$id/answers/CTRL-A-Q1") {
            header("Authorization", "Bearer $responsible")
            contentType = MediaType.APPLICATION_JSON
            content = """{"answer": "no"}"""
        }.andExpect { status { isConflict() } }
        assertThat(auditActions(id).count { it == "assessment.evaluated" }).isEqualTo(1)
        assertThat(roadmapCount(id)).isEqualTo(1)
    }

    @Test
    fun `a draft has no results yet`() {
        val id = answeredAll()

        results(id).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("RESULTS_NOT_AVAILABLE") }
        }
    }

    @Test
    fun `only the responsible person submits, and the client reads the results only after validation`() {
        val id = answeredAll()
        val analyst = "analyst.${UUID.randomUUID()}.$tenant"

        submit(id, token = analyst).andExpect { status { isForbidden() } }
        mvc.post("$ASSESSMENTS/$id/submit") {
            header("Authorization", "Bearer $consultant")
            header("X-Alinha-Tenant", tenant.toString())
        }.andExpect { status { isForbidden() } }
        assertThat(status(id)).isEqualTo("DRAFT")

        submit(id).andExpect { status { isOk() } }
        // assessment#8: the Designated Officer reads results only once the consultant validates them; analysts
        // never read the global results (docs/rbac.md, assessment#45).
        results(id, token = responsible).andExpect { jsonPath("$.code") { value("RESULTS_UNDER_REVIEW") } }
        results(id, token = analyst).andExpect { status { isForbidden() } }
    }

    @Test
    fun `another organization can neither submit an assessment nor read its results`() {
        val id = answeredAll()
        val otherTenant = UUID.randomUUID()

        submit(id, token = "responsible.${UUID.randomUUID()}.$otherTenant").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_FOUND") }
        }
        assertThat(status(id)).isEqualTo("DRAFT")

        submit(id).andExpect { status { isOk() } }
        val otherConsultant = "consultant.${UUID.randomUUID()}.$otherTenant"
        mvc.get("$ASSESSMENTS/$id/results") {
            header("Authorization", "Bearer $otherConsultant")
            header("X-Alinha-Tenant", otherTenant.toString())
        }.andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_FOUND") }
        }
    }
}

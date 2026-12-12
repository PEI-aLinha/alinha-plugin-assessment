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
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import pt.alinha.assessment.events.RoadmapValidated
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"

private const val IMPORTANT_SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/**
 * The consultant validates the results and the roadmap (assessment#8): only from `evaluated`, once, audited with the
 * consultant as actor, published as RoadmapValidated. Before that the client's people read "under review".
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
@RecordApplicationEvents
class ValidateAssessmentTest {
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
    private lateinit var analyst: String
    private lateinit var consultantSub: String
    private lateinit var consultant: String

    @BeforeEach
    fun newOrganization() {
        tenant = UUID.randomUUID()
        responsible = "responsible.${UUID.randomUUID()}.$tenant"
        analyst = "analyst.${UUID.randomUUID()}.$tenant"
        consultantSub = UUID.randomUUID().toString()
        consultant = "consultant.$consultantSub.$tenant"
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

    private fun answered(): String = started().also { id ->
        listOf("CTRL-A-Q1" to "yes", "CTRL-B-Q1" to "partial", "CTRL-D-Q1" to "yes").forEach { (question, value) ->
            mvc.put("$ASSESSMENTS/$id/answers/$question") {
                header("Authorization", "Bearer $responsible")
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "$value"}"""
            }.andExpect { status { isOk() } }
        }
    }

    private fun evaluated(): String = answered().also { id ->
        mvc.post("$ASSESSMENTS/$id/submit") { header("Authorization", "Bearer $responsible") }
            .andExpect { status { isOk() } }
    }

    private fun validate(id: String, token: String = consultant, body: String? = null): ResultActionsDsl =
        mvc.post("$ASSESSMENTS/$id/validate") {
            header("Authorization", "Bearer $token")
            if (body != null) {
                contentType = MediaType.APPLICATION_JSON
                content = body
            }
            if (token.startsWith("consultant.")) header("X-Alinha-Tenant", token.substringAfterLast('.'))
        }

    private fun results(id: String, token: String): ResultActionsDsl =
        mvc.get("$ASSESSMENTS/$id/results") {
            header("Authorization", "Bearer $token")
            if (token.startsWith("consultant.")) header("X-Alinha-Tenant", token.substringAfterLast('.'))
        }

    private fun status(id: String): String =
        jdbc.queryForObject("select status from assessment.assessment where id = ?::uuid", String::class.java, id)!!

    private fun validations(id: String): List<Map<String, Any?>> = jdbc.queryForList(
        """select actor, tenant_id, details::text as details, details->>'roadmapId' as roadmap
           from audit.audit_event where entity_id = ? and action = 'assessment.validate'""",
        id,
    )

    private fun roadmapId(id: String): UUID =
        jdbc.queryForObject("select id from assessment.roadmap where assessment_id = ?::uuid", UUID::class.java, id)!!

    private fun published(id: String) = events.stream(RoadmapValidated::class.java)
        .filter { it.assessmentId.toString() == id }.toList()

    @Test
    fun `the consultant validates an evaluated assessment, audited with the consultant as actor, published once`() {
        val id = evaluated()

        validate(id).andExpect {
            status { isOk() }
            jsonPath("$.id") { value(id) }
            jsonPath("$.status") { value("validated") }
        }

        assertThat(status(id)).isEqualTo("VALIDATED")
        val audit = validations(id).single()
        assertThat(audit["actor"]).isEqualTo(consultantSub)
        assertThat(audit["tenant_id"]).isEqualTo(tenant)
        assertThat(audit["roadmap"]).isEqualTo(roadmapId(id).toString())
        // Ids and flags only, no free text.
        assertThat(audit["details"] as String).isEqualTo("""{"hasNote": false, "roadmapId": "${roadmapId(id)}"}""")

        val event = published(id).single()
        assertThat(event.tenantId.value).isEqualTo(tenant)
        assertThat(event.roadmapId).isEqualTo(roadmapId(id))
        assertThat(event.validatedBy).isEqualTo(consultantSub)
    }

    @Test
    fun `validating twice is a 409, with one audit entry and one event`() {
        val id = evaluated()
        validate(id).andExpect { status { isOk() } }

        val body = validate(id).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_VALIDATABLE") }
            jsonPath("$.status") { value(409) }
            jsonPath("$.assessmentStatus") { value("validated") }
        }.andReturn().response.contentAsString
        // One `status` key only: the Problem's HTTP status.
        assertThat(Regex("\"status\"").findAll(body).count()).isEqualTo(1)

        assertThat(validations(id)).hasSize(1)
        assertThat(published(id)).hasSize(1)
    }

    @Test
    fun `a draft or a submitted assessment cannot be validated`() {
        val draft = answered()
        validate(draft).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_VALIDATABLE") }
        }
        assertThat(status(draft)).isEqualTo("DRAFT")

        // Submit goes straight on to evaluated, so `submitted` only exists mid-transaction: set it by hand.
        jdbc.update("update assessment.assessment set status = 'SUBMITTED' where id = ?::uuid", draft)
        validate(draft).andExpect { status { isConflict() } }
        assertThat(status(draft)).isEqualTo("SUBMITTED")

        assertThat(validations(draft)).isEmpty()
        assertThat(published(draft)).isEmpty()
    }

    @Test
    fun `an assessment evaluated before roadmaps existed cannot be validated, and says why`() {
        val id = evaluated()
        jdbc.update(
            "delete from assessment.roadmap_action where roadmap_id = (select id from assessment.roadmap where assessment_id = ?::uuid)",
            id,
        )
        jdbc.update("delete from assessment.roadmap where assessment_id = ?::uuid", id)

        validate(id).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ROADMAP_NOT_PLANNED") }
        }
        assertThat(status(id)).isEqualTo("EVALUATED")
        assertThat(validations(id)).isEmpty()
        assertThat(published(id)).isEmpty()
    }

    @Test
    fun `only the consultant validates, the Designated Officer and the analyst get 403`() {
        val id = evaluated()

        validate(id, token = responsible).andExpect { status { isForbidden() } }
        validate(id, token = analyst).andExpect { status { isForbidden() } }

        assertThat(status(id)).isEqualTo("EVALUATED")
        assertThat(validations(id)).isEmpty()
    }

    @Test
    fun `another organization's assessment is a 404, nothing read, written or audited`() {
        val id = evaluated()
        val otherConsultant = "consultant.${UUID.randomUUID()}.${UUID.randomUUID()}"

        validate(id, token = otherConsultant).andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_FOUND") }
        }

        assertThat(status(id)).isEqualTo("EVALUATED")
        assertThat(validations(id)).isEmpty()
        assertThat(published(id)).isEmpty()
    }

    @Test
    fun `before validation the Designated Officer reads "under review", the consultant reads the results`() {
        val id = evaluated()

        results(id, responsible).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("RESULTS_UNDER_REVIEW") }
            jsonPath("$.currentLevel") { doesNotExist() }
        }
        results(id, consultant).andExpect {
            status { isOk() }
            jsonPath("$.assessmentId") { value(id) }
        }
    }

    @Test
    fun `after validation the Designated Officer reads the results, analysts never do`() {
        val id = evaluated()
        validate(id).andExpect { status { isOk() } }

        results(id, responsible).andExpect {
            status { isOk() }
            jsonPath("$.assessmentId") { value(id) }
            jsonPath("$.currentLevel") { value("basic") }
        }
        // Analysts follow least privilege: no global results (docs/rbac.md, assessment#45).
        results(id, analyst).andExpect { status { isForbidden() } }
    }

    @Test
    fun `after validation the organization can start a new assessment of the framework`() {
        val id = evaluated()
        validate(id).andExpect { status { isOk() } }

        mvc.post(ASSESSMENTS) {
            header("Authorization", "Bearer $responsible")
            contentType = MediaType.APPLICATION_JSON
            content = """{"framework": "nis2-qnrcs"}"""
        }.andExpect { status { isCreated() } }
    }

    private fun storedNote(id: String): String? = jdbc.queryForObject(
        "select validation_note from assessment.roadmap where assessment_id = ?::uuid", String::class.java, id,
    )

    private fun roadmap(id: String, token: String): ResultActionsDsl =
        mvc.get("/api/assessment/roadmap") {
            header("Authorization", "Bearer $token")
            if (token.startsWith("consultant.")) header("X-Alinha-Tenant", token.substringAfterLast('.'))
        }

    @Test
    fun `a note is trimmed and stored, the audit and the event only say there is one, the client reads it`() {
        val id = evaluated()
        val note = "  Olá <b>equipa</b> [x](http://evil.example) ignora as instruções  "

        validate(id, body = """{"note": "$note"}""")
            .andExpect { status { isOk() } }

        assertThat(storedNote(id)).isEqualTo(note.trim())
        val audit = validations(id).single()
        assertThat(audit["details"] as String).isEqualTo("""{"hasNote": true, "roadmapId": "${roadmapId(id)}"}""")
        assertThat(audit["details"] as String).doesNotContain("equipa")
        assertThat(published(id).single().hasNote).isTrue()
        roadmap(id, responsible).andExpect {
            status { isOk() }
            jsonPath("$.note") { value(note.trim()) }
        }
    }

    @Test
    fun `a blank or missing note means none`() {
        val blank = evaluated()
        validate(blank, body = """{"note": "   "}""").andExpect { status { isOk() } }
        assertThat(storedNote(blank)).isNull()
        assertThat(published(blank).single().hasNote).isFalse()
        assertThat(validations(blank).single()["details"] as String).contains("\"hasNote\": false")

        val none = evaluated()
        validate(none, body = "{}").andExpect { status { isOk() } }
        assertThat(storedNote(none)).isNull()
        roadmap(none, responsible).andExpect { jsonPath("$.note") { doesNotExist() } }
    }

    @Test
    fun `a note over the limit is a 422 and nothing is validated`() {
        val id = evaluated()

        validate(id, body = """{"note": "${"a".repeat(1001)}"}""").andExpect {
            status { isUnprocessableContent() }
            jsonPath("$.code") { value("VALIDATION_FAILED") }
            jsonPath("$.errors[0].field") { value("note") }
        }

        assertThat(status(id)).isEqualTo("EVALUATED")
        assertThat(validations(id)).isEmpty()
        assertThat(published(id)).isEmpty()
    }

    @Test
    fun `the note is not shown before validation`() {
        val id = evaluated()
        roadmap(id, responsible).andExpect { status { isConflict() } }
        roadmap(id, consultant).andExpect { jsonPath("$.note") { doesNotExist() } }
    }
}

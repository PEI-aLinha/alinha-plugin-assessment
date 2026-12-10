package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.hamcrest.Matchers.contains
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import pt.alinha.assessment.internal.domain.AiOrder
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"

private const val IMPORTANT_SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/**
 * The consultant reads the AI suggestions and accepts or rejects each item (FR22); the client sees only the accepted
 * ones, and only once the roadmap is validated. Every query here is scoped to the test's own organization: the
 * database is shared with the other test classes.
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class AiSuggestionReviewTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var gateway: FakeAiGateway

    private lateinit var tenant: UUID
    private lateinit var responsible: String
    private lateinit var analyst: String
    private lateinit var consultant: String

    @BeforeEach
    fun newOrganization() {
        gateway.reset()
        tenant = UUID.randomUUID()
        responsible = "responsible.${UUID.randomUUID()}.$tenant"
        analyst = "analyst.${UUID.randomUUID()}.$tenant"
        consultant = "consultant.${UUID.randomUUID()}.$tenant"
        scopes.declare(tenant, IMPORTANT_SCOPE)
    }

    /** What the token's subject is: the middle part. */
    private val consultantSub get() = consultant.split('.')[1]

    private fun tenantHeader(token: String): String? =
        if (token.startsWith("consultant.")) token.substringAfterLast('.') else null

    /** An assessment of this organization that is submitted, so it is `evaluated` with three roadmap actions. */
    private fun evaluated(): String {
        val body = mvc.post(ASSESSMENTS) {
            header("Authorization", "Bearer $responsible")
            contentType = MediaType.APPLICATION_JSON
            content = """{"framework": "nis2-qnrcs"}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        val id: String = JsonPath.read(body, "$.id")
        listOf("CTRL-A-Q1" to "no", "CTRL-B-Q1" to "partial", "CTRL-D-Q1" to "no").forEach { (question, value) ->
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

    /** An evaluated assessment that already has the AI's suggestion (reverse order of the deterministic one). */
    private fun withSuggestion(): String = evaluated().also { id ->
        mvc.post("$ASSESSMENTS/$id/ai-suggestions") {
            header("Authorization", "Bearer $consultant")
            header("X-Alinha-Tenant", tenant.toString())
        }.andExpect { status { isOk() } }
    }

    private fun validate(id: String) {
        mvc.post("$ASSESSMENTS/$id/validate") {
            header("Authorization", "Bearer $consultant")
            header("X-Alinha-Tenant", tenant.toString())
        }.andExpect { status { isOk() } }
    }

    private fun read(id: String, token: String = consultant): ResultActionsDsl =
        mvc.get("$ASSESSMENTS/$id/ai-suggestions") {
            header("Authorization", "Bearer $token")
            tenantHeader(token)?.let { header("X-Alinha-Tenant", it) }
        }

    private fun decideRaw(id: String, item: UUID, body: String, token: String = consultant): ResultActionsDsl =
        mvc.put("$ASSESSMENTS/$id/ai-suggestions/items/$item") {
            header("Authorization", "Bearer $token")
            tenantHeader(token)?.let { header("X-Alinha-Tenant", it) }
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun decide(id: String, item: UUID, decision: String, token: String = consultant) =
        decideRaw(id, item, """{"decision": "$decision"}""", token)

    private fun roadmapId(id: String): UUID =
        jdbc.queryForObject("select id from assessment.roadmap where assessment_id = ?::uuid", UUID::class.java, id)!!

    /** The live (not discarded) suggestion of the assessment's roadmap. */
    private fun suggestionId(id: String): UUID = jdbc.queryForObject(
        "select id from assessment.ai_suggestion where roadmap_id = ? and discarded_at is null", UUID::class.java, roadmapId(id),
    )!!

    private fun discard(id: String, token: String = consultant): ResultActionsDsl =
        mvc.delete("$ASSESSMENTS/$id/ai-suggestions") {
            header("Authorization", "Bearer $token")
            tenantHeader(token)?.let { header("X-Alinha-Tenant", it) }
        }

    private fun discardAudit(suggestion: UUID): List<Map<String, Any?>> = jdbc.queryForList(
        """select actor, details::text as details from audit.audit_event
           where action = 'roadmap.ai_suggestion.discard' and entity_id = ?""",
        suggestion.toString(),
    )

    /** The item ids in the deterministic order of their actions. */
    private fun itemIds(id: String): List<UUID> = jdbc.queryForList(
        """select i.id from assessment.ai_suggestion_item i join assessment.roadmap_action a on a.id = i.action_id
           where i.suggestion_id = ? order by a.position""",
        UUID::class.java, suggestionId(id),
    ).map { it!! }

    private fun actionOf(item: UUID): UUID =
        jdbc.queryForObject("select action_id from assessment.ai_suggestion_item where id = ?", UUID::class.java, item)!!

    private fun decisionOf(item: UUID): String =
        jdbc.queryForObject("select decision from assessment.ai_suggestion_item where id = ?", String::class.java, item)!!

    private fun deciderOf(item: UUID): Map<String, Any?> =
        jdbc.queryForMap("select decided_by, decided_at from assessment.ai_suggestion_item where id = ?", item)

    private fun deterministicOrder(id: String): List<UUID> = jdbc.queryForList(
        "select id from assessment.roadmap_action where roadmap_id = ? order by position", UUID::class.java, roadmapId(id),
    ).map { it!! }

    private fun acceptedRanks(id: String): Map<UUID, Int> = jdbc.queryForList(
        """select action_id, suggested_rank from assessment.ai_suggestion_item
           where suggestion_id = ? and decision = 'ACCEPTED'""",
        suggestionId(id),
    ).associate { it["action_id"] as UUID to it["suggested_rank"] as Int }

    /** The audit entries about one item, oldest first (each decision is its own transaction). */
    private fun auditFor(item: UUID): List<Map<String, Any?>> = jdbc.queryForList(
        """select action, actor, details::text as details from audit.audit_event
           where entity_type = 'ai_suggestion_item' and entity_id = ? order by occurred_at""",
        item.toString(),
    )

    private fun auditCount(forTenant: UUID): Int =
        jdbc.queryForObject("select count(*) from audit.audit_event where tenant_id = ?", Int::class.java, forTenant)!!

    @Test
    fun `the client never receives a suggestion before the roadmap is validated`() {
        val id = withSuggestion()
        itemIds(id).forEach { decide(id, it, "accepted").andExpect { status { isOk() } } }

        read(id, responsible).andExpect { status { isConflict() }; jsonPath("$.code") { value("RESULTS_UNDER_REVIEW") } }
    }

    @Test
    fun `after validation the client sees only accepted items, never rejected or pending ones`() {
        val id = withSuggestion()
        val (first, second) = itemIds(id)
        decide(id, first, "accepted").andExpect { status { isOk() } }
        decide(id, second, "rejected").andExpect { status { isOk() } }
        validate(id)

        read(id, responsible).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("ready") }
            jsonPath("$.items.length()") { value(1) }
            jsonPath("$.items[0].id") { value(first.toString()) }
            jsonPath("$.items[0].decision") { value("accepted") }
            jsonPath("$.items[0].aiGenerated") { value(true) }
        }
    }

    @Test
    fun `the client's sources are only those of the accepted items`() {
        val id = evaluated()
        gateway.answer = { request ->
            val draft = defaultDraft(request)
            draft.copy(
                sources = listOf("Ref 1") + draft.items.map { "Ref ${it.actionId}" },
                items = draft.items.map { it.copy(sources = listOf("Ref ${it.actionId}")) },
            )
        }
        mvc.post("$ASSESSMENTS/$id/ai-suggestions") {
            header("Authorization", "Bearer $consultant")
            header("X-Alinha-Tenant", tenant.toString())
        }.andExpect { status { isOk() } }
        val (first, second) = itemIds(id)
        decide(id, first, "accepted").andExpect { status { isOk() } }
        decide(id, second, "rejected").andExpect { status { isOk() } }
        validate(id)

        val body = read(id, responsible).andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(1) }
        }.andReturn().response.contentAsString
        val rejected = jdbc.queryForObject(
            "select sources::text from assessment.ai_suggestion_item where id = ?", String::class.java, second,
        )!!.trim('[', ']', '"')
        val acceptedSources = JsonPath.read<List<String>>(body, "$.items[0].sources")
        assertThat(rejected).isNotIn(acceptedSources)
        assertThat(JsonPath.read<List<String>>(body, "$.sources")).isEqualTo(acceptedSources)
    }

    @Test
    fun `after validation a client with nothing accepted gets status none and no items`() {
        val id = withSuggestion()
        val (first, second) = itemIds(id)
        decide(id, first, "rejected").andExpect { status { isOk() } }
        decide(id, second, "rejected").andExpect { status { isOk() } }
        validate(id)

        read(id, responsible).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("none") }
            jsonPath("$.items.length()") { value(0) }
            jsonPath("$.order") { value(deterministicOrder(id).map { it.toString() }) }
        }
    }

    @Test
    fun `an assessment without a suggestion reads as none`() {
        val id = evaluated()

        read(id).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("none") }
            jsonPath("$.items.length()") { value(0) }
            jsonPath("$.order") { value(deterministicOrder(id).map { it.toString() }) }
        }
    }

    @Test
    fun `the consultant sees every item with its decision`() {
        val id = withSuggestion()
        val (first, second, third) = itemIds(id)
        decide(id, first, "accepted").andExpect { status { isOk() } }
        decide(id, second, "rejected").andExpect { status { isOk() } }

        read(id).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("ready") }
            jsonPath("$.items.length()") { value(3) }
            jsonPath("$.items[?(@.id == '$first')].decision") { value(contains("accepted")) }
            jsonPath("$.items[?(@.id == '$second')].decision") { value(contains("rejected")) }
            jsonPath("$.items[?(@.id == '$third')].decision") { value(contains("pending")) }
        }
        // Still all of them once validated: the consultant's view does not depend on the status.
        validate(id)
        read(id).andExpect { status { isOk() }; jsonPath("$.items.length()") { value(3) } }
    }

    @Test
    fun `accepting and rejecting are each audited with the consultant as actor, ids and field names only`() {
        val id = withSuggestion()
        val item = itemIds(id).first()
        decide(id, item, "accepted").andExpect { status { isOk() } }
        decide(id, item, "rejected").andExpect { status { isOk() } }

        val entries = auditFor(item)
        assertThat(entries.map { it["action"] })
            .containsExactly("roadmap.ai_suggestion.accepted", "roadmap.ai_suggestion.rejected")
        assertThat(entries.map { it["actor"] }).containsOnly(consultantSub)
        assertThat(entries.first()["details"]).isEqualTo(
            """{"fields": ["decision"], "actionId": "${actionOf(item)}", "suggestionId": "${suggestionId(id)}"}""",
        )
        assertThat(decisionOf(item)).isEqualTo("REJECTED")
        // Both columns together, as the table's check requires.
        assertThat(deciderOf(item)["decided_by"]).isEqualTo(consultantSub)
        assertThat(deciderOf(item)["decided_at"]).isNotNull()
    }

    @Test
    fun `the response of a decision is the consultant's whole suggestion with the new decision`() {
        val id = withSuggestion()
        val item = itemIds(id).first()

        decide(id, item, "accepted").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("ready") }
            jsonPath("$.items.length()") { value(3) }
            jsonPath("$.items[?(@.id == '$item')].decision") { value(contains("accepted")) }
        }
    }

    @Test
    fun `deciding the same thing twice writes and audits once`() {
        val id = withSuggestion()
        val item = itemIds(id).first()
        decide(id, item, "accepted").andExpect { status { isOk() } }
        val decidedAt = deciderOf(item)["decided_at"]

        decide(id, item, "accepted").andExpect {
            status { isOk() }
            jsonPath("$.items[?(@.id == '$item')].decision") { value(contains("accepted")) }
        }

        assertThat(auditFor(item)).hasSize(1)
        assertThat(deciderOf(item)["decided_at"]).isEqualTo(decidedAt)
    }

    @Test
    fun `the final order uses only the accepted ranks`() {
        val id = withSuggestion()
        val ids = itemIds(id)
        // The first and the third items are accepted, the second is rejected: only the first and last places move.
        decide(id, ids[0], "accepted").andExpect { status { isOk() } }
        decide(id, ids[1], "rejected").andExpect { status { isOk() } }
        decide(id, ids[2], "accepted").andExpect { status { isOk() } }

        val deterministic = deterministicOrder(id)
        val expected = AiOrder.apply(deterministic, acceptedRanks(id))
        assertThat(acceptedRanks(id)).hasSize(2)
        // The fake ranks in reverse, so accepting the first and the last swaps them: the test is not trivially equal.
        assertThat(expected).isNotEqualTo(deterministic)
        assertThat(expected[1]).isEqualTo(deterministic[1])

        read(id).andExpect { jsonPath("$.order") { value(expected.map { it.toString() }) } }
    }

    @Test
    fun `after validation decisions are closed`() {
        val id = withSuggestion()
        val item = itemIds(id).first()
        validate(id)

        decide(id, item, "accepted").andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("AI_SUGGESTIONS_CLOSED") }
        }

        assertThat(decisionOf(item)).isEqualTo("PENDING")
        assertThat(auditFor(item)).isEmpty()
    }

    @Test
    fun `an item of another assessment is a 404`() {
        // One open assessment per framework: the other one is validated before this one is started.
        val other = withSuggestion()
        val foreignItem = itemIds(other).first()
        validate(other)
        val id = withSuggestion()

        decide(id, foreignItem, "accepted").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("AI_SUGGESTION_NOT_FOUND") }
        }
        decide(id, UUID.randomUUID(), "accepted").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("AI_SUGGESTION_NOT_FOUND") }
        }

        assertThat(decisionOf(foreignItem)).isEqualTo("PENDING")
        assertThat(auditFor(foreignItem)).isEmpty()
    }

    @Test
    fun `deciding on an assessment without a suggestion is a 404`() {
        val id = evaluated()

        decide(id, UUID.randomUUID(), "accepted").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("AI_SUGGESTION_NOT_FOUND") }
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            """{"decision": "pending"}""", """{"decision": ""}""", """{"decision": "ACCEPTED "}""",
            """{"decision": "Accepted"}""", """{"decision": null}""", """{}""", """{"decision": 1}""",
        ],
    )
    fun `a decision other than accepted or rejected is a 400 and changes nothing`(body: String) {
        val id = withSuggestion()
        val item = itemIds(id).first()

        decideRaw(id, item, body).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("VALIDATION_FAILED") }
            jsonPath("$.errors[0].field") { value("decision") }
        }

        assertThat(decisionOf(item)).isEqualTo("PENDING")
        assertThat(auditFor(item)).isEmpty()
    }

    @Test
    fun `each role without the permission gets 403`() {
        val id = withSuggestion()
        val item = itemIds(id).first()

        decide(id, item, "accepted", responsible).andExpect { status { isForbidden() } }
        decide(id, item, "accepted", analyst).andExpect { status { isForbidden() } }
        read(id, analyst).andExpect { status { isForbidden() } }
        read(id, "registrant.${UUID.randomUUID()}.$tenant").andExpect { status { isForbidden() } }

        assertThat(decisionOf(item)).isEqualTo("PENDING")
        assertThat(auditFor(item)).isEmpty()
    }

    @Test
    fun `another organization's ids are a 404, nothing read, written or audited`() {
        val id = withSuggestion()
        val item = itemIds(id).first()
        val otherTenant = UUID.randomUUID()
        val other = "consultant.${UUID.randomUUID()}.$otherTenant"

        read(id, other).andExpect { status { isNotFound() }; jsonPath("$.code") { value("ASSESSMENT_NOT_FOUND") } }
        decide(id, item, "accepted", other).andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_FOUND") }
        }

        assertThat(decisionOf(item)).isEqualTo("PENDING")
        assertThat(auditFor(item)).isEmpty()
        assertThat(auditCount(otherTenant)).isZero()
    }

    @Test
    fun `the consultant discards a suggestion with nothing accepted and asks for a new one`() {
        val id = withSuggestion()
        val first = suggestionId(id)
        decide(id, itemIds(id).first(), "rejected").andExpect { status { isOk() } }

        discard(id).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("none") }
            jsonPath("$.items.length()") { value(0) }
            jsonPath("$.order") { value(deterministicOrder(id).map { it.toString() }) }
        }

        val row = jdbc.queryForMap("select discarded_at, discarded_by from assessment.ai_suggestion where id = ?", first)
        assertThat(row["discarded_at"]).isNotNull()
        assertThat(row["discarded_by"]).isEqualTo(consultantSub)
        assertThat(discardAudit(first).map { it["actor"] }).containsExactly(consultantSub)
        read(id).andExpect { jsonPath("$.status") { value("none") } }

        mvc.post("$ASSESSMENTS/$id/ai-suggestions") {
            header("Authorization", "Bearer $consultant")
            header("X-Alinha-Tenant", tenant.toString())
        }.andExpect { status { isOk() }; jsonPath("$.status") { value("ready") } }

        assertThat(gateway.requests).hasSize(2)
        assertThat(suggestionId(id)).isNotEqualTo(first)
        assertThat(itemIds(id).map(::decisionOf)).containsOnly("PENDING")
    }

    @Test
    fun `a suggestion with an accepted item cannot be discarded`() {
        val id = withSuggestion()
        val suggestion = suggestionId(id)
        decide(id, itemIds(id).first(), "accepted").andExpect { status { isOk() } }

        discard(id).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("AI_SUGGESTION_HAS_ACCEPTED_ITEMS") }
        }

        assertThat(suggestionId(id)).isEqualTo(suggestion)
        assertThat(discardAudit(suggestion)).isEmpty()
    }

    @Test
    fun `an accepted item the consultant then rejects no longer blocks the discard`() {
        val id = withSuggestion()
        val suggestion = suggestionId(id)
        val item = itemIds(id).first()
        decide(id, item, "accepted").andExpect { status { isOk() } }
        decide(id, item, "rejected").andExpect { status { isOk() } }

        discard(id).andExpect { status { isOk() }; jsonPath("$.status") { value("none") } }

        assertThat(discardAudit(suggestion).map { it["actor"] }).containsExactly(consultantSub)
    }

    @Test
    fun `after validation a suggestion cannot be discarded`() {
        val id = withSuggestion()
        val suggestion = suggestionId(id)
        validate(id)

        discard(id).andExpect { status { isConflict() }; jsonPath("$.code") { value("AI_SUGGESTIONS_CLOSED") } }

        assertThat(suggestionId(id)).isEqualTo(suggestion)
        assertThat(discardAudit(suggestion)).isEmpty()
    }

    @Test
    fun `discarding when there is no suggestion is a 404`() {
        val id = evaluated()

        discard(id).andExpect { status { isNotFound() }; jsonPath("$.code") { value("AI_SUGGESTION_NOT_FOUND") } }
    }

    @Test
    fun `only the consultant of the organization discards`() {
        val id = withSuggestion()
        val suggestion = suggestionId(id)
        val otherTenant = UUID.randomUUID()

        discard(id, responsible).andExpect { status { isForbidden() } }
        discard(id, analyst).andExpect { status { isForbidden() } }
        discard(id, "consultant.${UUID.randomUUID()}.$otherTenant").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("ASSESSMENT_NOT_FOUND") }
        }

        assertThat(suggestionId(id)).isEqualTo(suggestion)
        assertThat(discardAudit(suggestion)).isEmpty()
        assertThat(auditCount(otherTenant)).isZero()
    }
}

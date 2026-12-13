package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.pluginapi.EvidenceCollected
import pt.alinha.pluginapi.EvidenceOutcome
import pt.alinha.pluginapi.EvidenceStrength
import pt.alinha.pluginapi.EvidenceWithdrawn
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.util.UUID

private const val BASE = "/api/assessment/assessments"

/** Important entity: nis2-qnrcs v2 cut to substantial, so CTRL-A, CTRL-B and CTRL-D (3 questions). */
internal const val THREE_CONTROLS_SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/** One organization's assessment driven through the real endpoints: start, answer, submit, validate. */
class AssessmentDriver(private val mvc: MockMvc, val tenant: UUID) {
    val officerSub = UUID.randomUUID().toString()
    val officer = "responsible.$officerSub.$tenant"
    val consultant = "consultant.${UUID.randomUUID()}.$tenant"

    fun answered(vararg answers: Pair<String, String> = arrayOf("A" to "yes", "B" to "yes", "D" to "yes")): String {
        val body = mvc.post(BASE) {
            header("Authorization", "Bearer $officer")
            contentType = MediaType.APPLICATION_JSON
            content = """{"framework": "nis2-qnrcs"}"""
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        val id: String = JsonPath.read(body, "$.id")
        answers.forEach { (control, value) ->
            mvc.put("$BASE/$id/answers/CTRL-$control-Q1") {
                header("Authorization", "Bearer $officer")
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer": "$value"}"""
            }.andExpect { status { isOk() } }
        }
        return id
    }

    fun submit(id: String) {
        mvc.post("$BASE/$id/submit") { header("Authorization", "Bearer $officer") }.andExpect { status { isOk() } }
    }

    fun validate(id: String) {
        mvc.post("$BASE/$id/validate") {
            header("Authorization", "Bearer $consultant")
            header("X-Alinha-Tenant", tenant.toString())
        }.andExpect { status { isOk() } }
    }

    fun results(id: String, token: String = consultant): String =
        mvc.get("$BASE/$id/results") {
            header("Authorization", "Bearer $token")
            if (token == consultant) header("X-Alinha-Tenant", tenant.toString())
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString
}

/** A provider's result, handled before it returns, outside any request, as the listener does. */
internal fun ProviderEvidenceRecorder.collected(
    tenant: UUID,
    at: Instant,
    outcome: EvidenceOutcome,
    vararg controls: String,
    provider: String = "code-repository",
    strength: EvidenceStrength = EvidenceStrength.TECHNICALLY_VERIFIED,
) {
    RequestContextHolder.resetRequestAttributes()
    record(
        EvidenceCollected(TenantId(tenant), UUID.randomUUID(), at, provider, UUID.randomUUID(), controls.toSet(), outcome, strength),
    )
}

internal fun ProviderEvidenceRecorder.withdrawn(tenant: UUID, at: Instant, provider: String = "code-repository") {
    RequestContextHolder.resetRequestAttributes()
    withdraw(EvidenceWithdrawn(TenantId(tenant), UUID.randomUUID(), at, provider))
}

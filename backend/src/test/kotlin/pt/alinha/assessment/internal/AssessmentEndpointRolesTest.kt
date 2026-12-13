package pt.alinha.assessment.internal

import com.jayway.jsonpath.JsonPath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import java.util.UUID

private const val ASSESSMENTS = "/api/assessment/assessments"

private const val IMPORTANT_SCOPE = """{"size": {"employees": 120, "annualTurnoverEur": 18500000},
    "nis2": {"entityTypes": ["MACHINERY_MANUFACTURING"]}, "gdpr": {"processesPersonalData": true}, "aiAct": {}}"""

/**
 * Every endpoint against every role (assessment#37): a role without the endpoint's permission gets 403, a role with
 * it gets anything else below 500 (the request itself may still be refused for another reason, e.g. 409 or 404).
 */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class AssessmentEndpointRolesTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)

        private const val ANSWER = """{"answer": "yes"}"""
        private const val START = """{"framework": "gdpr"}"""

        /** Method, path (`{id}` is a started assessment), body, and the roles allowed. */
        @JvmStatic
        fun endpoints(): List<Arguments> = listOf(
            endpoint(HttpMethod.POST, ASSESSMENTS, START, "responsible"),
            endpoint(HttpMethod.GET, ASSESSMENTS, null, "responsible", "consultant"),
            endpoint(HttpMethod.GET, "$ASSESSMENTS/{id}", null, "responsible", "consultant"),
            endpoint(HttpMethod.PUT, "$ASSESSMENTS/{id}/answers/CTRL-A-Q1", ANSWER, "responsible"),
            endpoint(HttpMethod.GET, "$ASSESSMENTS/{id}/assigned-questions/CTRL-A-Q1", null, "analyst"),
            endpoint(HttpMethod.PUT, "$ASSESSMENTS/{id}/assigned-questions/CTRL-A-Q1/answer", ANSWER, "analyst"),
            endpoint(HttpMethod.POST, "$ASSESSMENTS/{id}/submit", null, "responsible"),
            endpoint(HttpMethod.GET, "$ASSESSMENTS/{id}/results", null, "responsible", "consultant"),
            endpoint(HttpMethod.POST, "$ASSESSMENTS/{id}/validate", null, "consultant"),
            endpoint(HttpMethod.GET, "$ASSESSMENTS/{id}/triage", null, "consultant"),
            endpoint(HttpMethod.GET, "/api/assessment/roadmap/triage", null, "consultant"),
        ).flatMap { it }

        private fun endpoint(method: HttpMethod, path: String, body: String?, vararg allowed: String) =
            listOf("responsible", "analyst", "consultant", "registrant").map { role ->
                Arguments.of(method, path, body, role, role in allowed)
            }
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var scopes: FakeApplicabilityQuery

    @ParameterizedTest(name = "{0} {1} as {3}: allowed={4}")
    @MethodSource("endpoints")
    fun `each endpoint answers 403 exactly to the roles without its permission`(
        method: HttpMethod, path: String, body: String?, role: String, allowed: Boolean,
    ) {
        val tenant = UUID.randomUUID()
        scopes.declare(tenant, IMPORTANT_SCOPE)
        val id = start(tenant)
        val token = if (role == "registrant") "registrant.${UUID.randomUUID()}" else "$role.${UUID.randomUUID()}.$tenant"

        val status = mvc.perform(
            request(method, path.replace("{id}", id)).apply {
                header("Authorization", "Bearer $token")
                if (role == "consultant") header("X-Alinha-Tenant", tenant.toString())
                if (body != null) contentType(MediaType.APPLICATION_JSON).content(body)
            },
        ).andReturn().response.status

        if (allowed) assertThat(status).isNotEqualTo(HttpStatus.FORBIDDEN.value()).isLessThan(500)
        else assertThat(status).isEqualTo(HttpStatus.FORBIDDEN.value())
    }

    private fun start(tenant: UUID): String {
        val body = mvc.post(ASSESSMENTS) {
            header("Authorization", "Bearer responsible.${UUID.randomUUID()}.$tenant")
            contentType = MediaType.APPLICATION_JSON
            content = """{"framework": "nis2-qnrcs"}"""
        }.andReturn().response.contentAsString
        return JsonPath.read(body, "$.id")
    }
}

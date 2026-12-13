package pt.alinha.assessment.internal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import pt.alinha.core.aigateway.ClientData
import pt.alinha.core.aigateway.ClientDataKind
import pt.alinha.pluginapi.EvidenceOutcome.NOT_SATISFIED
import java.time.Instant
import java.util.UUID

/** The AI's roadmap suggestions get the organization's context: profile, risks and failed checks, no personal data. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class AiTenantContextTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var recorder: ProviderEvidenceRecorder
    @Autowired private lateinit var organizations: FakeOrganizationApi
    @Autowired private lateinit var risks: FakeRiskRegister
    @Autowired private lateinit var gateway: FakeAiGateway

    private lateinit var org: AssessmentDriver

    @BeforeEach
    fun organization() {
        gateway.reset()
        organizations.failing = false
        risks.failing = false
        org = AssessmentDriver(mvc, UUID.randomUUID())
        scopes.declare(org.tenant, THREE_CONTROLS_SCOPE)
    }

    private fun suggested(): List<ClientData> {
        val id = org.answered("A" to "no", "B" to "yes", "D" to "yes").also(org::submit)
        mvc.post("/api/assessment/assessments/$id/ai-suggestions") {
            header("Authorization", "Bearer ${org.consultant}")
            header("X-Alinha-Tenant", org.tenant.toString())
        }.andExpect {
            status { isOk() }
            jsonPath("$.status") { value("ready") }
        }
        return gateway.requests.single().clientData
    }

    private fun List<ClientData>.of(kind: ClientDataKind) = filter { it.kind == kind }.map { it.content }

    @Test
    fun `sector, size, NIS2 class, risk levels and failed checks go with the request`() {
        organizations.register(org.tenant, employees = 120, turnover = 18_500_000)
        risks.linkControl(org.tenant, "CTRL-A", pt.alinha.riskassets.api.RiskLevel.HIGH)
        recorder.collected(org.tenant, Instant.now(), NOT_SATISFIED, "CTRL-B")

        val data = suggested()

        assertThat(data).allMatch { it.tenantId.value == org.tenant }
        assertThat(data.of(ClientDataKind.PROFILE).single()).containsEntry("sector", "industria")
            .containsEntry("subsector", "metal").containsEntry("sizeClass", "medium")
            .containsEntry("nis2Classification", "important")
        assertThat(data.of(ClientDataKind.EVIDENCE))
            .containsExactly(mapOf("controlId" to "CTRL-B", "failedCheckProviders" to listOf("code-repository")))
        assertThat(data.of(ClientDataKind.RISK).single()["riskLevelByControl"])
            .isEqualTo(listOf(mapOf("controlId" to "CTRL-A", "level" to "high")))
        // Nothing that names a person or the company.
        assertThat(data.toString()).doesNotContain("Rui", "Águeda", "501234567", "geral@", "912345678", "Rua A")
    }

    @Test
    fun `without a profile, with the register down and without evidence the AI is still asked`() {
        organizations.failing = true
        risks.failing = true

        val data = suggested()

        assertThat(data.of(ClientDataKind.PROFILE).single().keys).containsExactly("nis2Classification")
        assertThat(data.of(ClientDataKind.EVIDENCE)).isEmpty()
        assertThat(data.of(ClientDataKind.RISK)).isEmpty()
    }
}

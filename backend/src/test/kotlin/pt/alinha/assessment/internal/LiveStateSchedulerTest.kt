package pt.alinha.assessment.internal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.EvidenceCollected
import pt.alinha.pluginapi.EvidenceOutcome
import pt.alinha.pluginapi.EvidenceStrength
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.util.UUID

private const val WAIT_MILLIS = 10_000L
private const val POLL_MILLIS = 50L

/** The wiring: a published `EvidenceCollected` re-evaluates the organization on its own, shortly after. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class LiveStateSchedulerTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) {
            AssessmentDatabase.register(registry)
            registry.add("alinha.assessment.live-state-delay") { "PT0.2S" }
        }
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var tx: TransactionTemplate
    @Autowired private lateinit var publisher: ApplicationEventPublisher

    @Test
    fun `evidence published by a provider updates the current state`() {
        val org = AssessmentDriver(mvc, UUID.randomUUID())
        scopes.declare(org.tenant, THREE_CONTROLS_SCOPE)
        val id = org.answered().also(org::submit)

        RequestContextHolder.resetRequestAttributes()
        val event = EvidenceCollected(
            TenantId(org.tenant), UUID.randomUUID(), Instant.now(), "code-repository", UUID.randomUUID(),
            setOf("CTRL-A"), EvidenceOutcome.NOT_SATISFIED, EvidenceStrength.TECHNICALLY_VERIFIED,
        )
        tenants.runAs(event.tenantId) { tx.executeWithoutResult { publisher.publishEvent(event) } }

        val deadline = System.currentTimeMillis() + WAIT_MILLIS
        fun failing() = jdbc.queryForList(
            "select control_id from assessment.control_state where assessment_id = ?::uuid and status = 'GAP'",
            String::class.java, id,
        )
        while (failing().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MILLIS)
        assertThat(failing()).containsExactly("CTRL-A")
    }
}

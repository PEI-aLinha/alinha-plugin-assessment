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
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.core.tenant.TenantContext
import pt.alinha.organization.api.TaskStatus
import pt.alinha.organization.api.TaskView
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** A validated assessment becomes the organization's task to redo it 12 months later, one per framework. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
class RenewalTasksTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var members: FakeTenantMembership
    @Autowired private lateinit var tasks: FakeTaskApi
    @Autowired private lateinit var renewals: RenewalTasks

    private lateinit var org: AssessmentDriver

    @BeforeEach
    fun organization() {
        org = AssessmentDriver(mvc, UUID.randomUUID())
        scopes.declare(org.tenant, THREE_CONTROLS_SCOPE)
        members.add(org.tenant, org.officerSub, "responsible")
    }

    private fun renewalTasks(tenant: UUID = org.tenant): List<TaskView> {
        // The test listener leaves a mock request on the thread, and runAs refuses to run inside one.
        RequestContextHolder.resetRequestAttributes()
        return tenants.runAs(TenantId(tenant)) { tasks.tasks(RENEWAL_TASK_TYPE) }
    }

    private fun validated() = org.answered().also { org.submit(it); org.validate(it) }

    @Test
    fun `validating gives the Designated Officer a task due twelve months later`() {
        val today = LocalDate.now(ZoneOffset.UTC)

        validated()

        val task = renewalTasks().single()
        assertThat(task.reference).isEqualTo("nis2-qnrcs")
        assertThat(task.title).startsWith("Refazer a avaliação ")
        assertThat(task.assigneeId).isEqualTo(org.officerSub)
        assertThat(task.status).isEqualTo(TaskStatus.OPEN)
        assertThat(task.dueDate).isIn(today.plusMonths(12), today.plusDays(1).plusMonths(12))
    }

    @Test
    fun `validating the framework again moves the same task instead of adding one`() {
        validated()
        val first = renewalTasks().single()
        RequestContextHolder.resetRequestAttributes()
        tenants.runAs(TenantId(org.tenant)) { tasks.complete(RENEWAL_TASK_TYPE, "nis2-qnrcs") }

        validated()

        val second = renewalTasks().single()
        assertThat(second.id).isEqualTo(first.id)
        assertThat(second.status).isEqualTo(TaskStatus.OPEN)
    }

    @Test
    fun `scheduling the same validation twice changes nothing`() {
        val at = Instant.parse("2026-01-31T10:00:00Z")
        RequestContextHolder.resetRequestAttributes()
        tenants.runAs(TenantId(org.tenant)) {
            renewals.schedule("nis2-qnrcs", "NIS2", at)
            renewals.schedule("nis2-qnrcs", "NIS2", at)
        }

        val task = renewalTasks().single()
        // Last day of the shorter month, like the calendar.
        assertThat(task.dueDate).isEqualTo(LocalDate.parse("2027-01-31"))
    }

    @Test
    fun `each framework has its own task`() {
        RequestContextHolder.resetRequestAttributes()
        tenants.runAs(TenantId(org.tenant)) {
            renewals.schedule("nis2-qnrcs", "NIS2", Instant.parse("2026-03-01T10:00:00Z"))
            renewals.schedule("gdpr", "RGPD", Instant.parse("2026-04-01T10:00:00Z"))
        }

        assertThat(renewalTasks().map { it.reference }).containsExactlyInAnyOrder("nis2-qnrcs", "gdpr")
    }

    @Test
    fun `an organization without a Designated Officer gets no task and validation still works`() {
        val other = AssessmentDriver(mvc, UUID.randomUUID())
        scopes.declare(other.tenant, THREE_CONTROLS_SCOPE)

        other.answered().also(other::submit).also(other::validate)

        assertThat(renewalTasks(other.tenant)).isEmpty()
    }

    @Test
    fun `another organization never sees the task`() {
        validated()

        assertThat(renewalTasks(UUID.randomUUID())).isEmpty()
        assertThat(renewalTasks()).hasSize(1)
    }

    @Test
    fun `a month with fewer days ends on its last day`() {
        assertThat(renewalDate(Instant.parse("2028-02-29T23:00:00Z"))).isEqualTo(LocalDate.parse("2029-02-28"))
    }
}

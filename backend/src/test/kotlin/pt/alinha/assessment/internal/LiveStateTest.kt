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
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.MockMvc
import org.springframework.web.context.request.RequestContextHolder
import pt.alinha.assessment.events.ComplianceStateChanged
import pt.alinha.core.tenant.TenantContext
import pt.alinha.organization.api.TaskStatus
import pt.alinha.organization.api.TaskView
import pt.alinha.pluginapi.EvidenceOutcome.NOT_SATISFIED
import pt.alinha.pluginapi.EvidenceOutcome.SATISFIED
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val FIX = "assessment-control-fix"

/** The live state: new evidence re-runs the engine; the stored result never changes. */
@SpringBootTest(classes = [AssessmentTestApplication::class])
@AutoConfigureMockMvc
@RecordApplicationEvents
class LiveStateTest {
    companion object {
        @DynamicPropertySource
        @JvmStatic
        fun properties(registry: DynamicPropertyRegistry) = AssessmentDatabase.register(registry)
    }

    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var events: ApplicationEvents
    @Autowired private lateinit var scopes: FakeApplicabilityQuery
    @Autowired private lateinit var recorder: ProviderEvidenceRecorder
    @Autowired private lateinit var liveState: LiveStateService
    @Autowired private lateinit var tenants: TenantContext
    @Autowired private lateinit var members: FakeTenantMembership
    @Autowired private lateinit var tasks: FakeTaskApi

    private lateinit var org: AssessmentDriver
    private val run = Instant.now().truncatedTo(ChronoUnit.MICROS)

    @BeforeEach
    fun organization() {
        org = AssessmentDriver(mvc, UUID.randomUUID())
        scopes.declare(org.tenant, THREE_CONTROLS_SCOPE)
        members.add(org.tenant, org.officerSub, "responsible")
    }

    private fun refresh() {
        RequestContextHolder.resetRequestAttributes()
        tenants.runAs(TenantId(org.tenant)) { liveState.refresh() }
    }

    private fun validated(): String = org.answered().also {
        org.submit(it)
        org.validate(it)
    }

    private fun changes() = events.stream(ComplianceStateChanged::class.java)
        .filter { it.tenantId.value == org.tenant }.toList()

    private fun fixTasks(): List<TaskView> = tenants.runAs(TenantId(org.tenant)) { tasks.tasks(FIX) }

    private fun live(id: String, token: String = org.officer): List<Map<String, Any?>> =
        JsonPath.read(org.results(id, token), "$.liveState.controls")

    private fun rows(): Long = jdbc.queryForObject(
        "select count(*) from assessment.control_state where tenant_id = ?", Long::class.java, org.tenant,
    )!!

    @Test
    fun `a validated control that new evidence fails shows as current state, with one event and one task`() {
        val id = validated()
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A", "CTRL-B")
        refresh()
        refresh()

        assertThat(live(id).map { Triple(it["controlId"], it["status"], it["reason"]) })
            .containsExactly(Triple("CTRL-A", "gap", "evidence-failed"), Triple("CTRL-B", "gap", "evidence-failed"))
        assertThat(live(id).first()["evidenceProviders"]).isEqualTo(listOf("code-repository"))
        assertThat(live(id).first()["title"]).isEqualTo("Basic control")
        // The stored result stays as it was validated.
        assertThat(JsonPath.read<List<String>>(org.results(id, org.officer), "$.controls[*].status"))
            .containsExactly("compliant", "compliant", "compliant")
        val change = changes().single()
        assertThat(change.assessmentId.toString()).isEqualTo(id)
        assertThat(change.framework).isEqualTo("nis2-qnrcs")
        assertThat(change.newlyFailing).containsExactlyInAnyOrder("CTRL-A", "CTRL-B")
        assertThat(change.recovered).isEmpty()
        assertThat(fixTasks().map { listOf(it.reference, it.assigneeId, it.status, it.link) }).containsExactlyInAnyOrder(
            listOf("nis2-qnrcs/CTRL-A", org.officerSub, TaskStatus.OPEN, "assessment/results"),
            listOf("nis2-qnrcs/CTRL-B", org.officerSub, TaskStatus.OPEN, "assessment/results"),
        )
        assertThat(
            jdbc.queryForObject(
                "select count(*) from audit.audit_event where entity_id = ? and action = 'assessment.live_state.updated'",
                Int::class.java, id,
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `a control that recovers completes its task, and a new failure reopens it`() {
        val id = validated()
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        refresh()
        recorder.collected(org.tenant, run.plusSeconds(60), SATISFIED, "CTRL-A")
        refresh()

        assertThat(live(id)).isEmpty()
        assertThat(changes().last().recovered).containsExactly("CTRL-A")
        assertThat(changes().last().newlyFailing).isEmpty()
        assertThat(fixTasks().single().status).isEqualTo(TaskStatus.DONE)

        // An older run arriving late changes nothing.
        recorder.collected(org.tenant, run.plusSeconds(30), NOT_SATISFIED, "CTRL-A")
        refresh()
        assertThat(changes()).hasSize(2)

        recorder.collected(org.tenant, run.plusSeconds(120), NOT_SATISFIED, "CTRL-A")
        refresh()
        assertThat(changes()).hasSize(3)
        assertThat(fixTasks().single().status).isEqualTo(TaskStatus.OPEN)
    }

    @Test
    fun `a newer run with no result for a failing control does not recover it`() {
        val id = validated()
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        refresh()

        // A partial run: the check of CTRL-A could not be read, so the provider reports CTRL-B only.
        recorder.collected(org.tenant, run.plusSeconds(60), SATISFIED, "CTRL-B")
        refresh()

        assertThat(live(id).map { it["controlId"] to it["reason"] }).containsExactly("CTRL-A" to "evidence-failed")
        assertThat(changes()).hasSize(1)
        assertThat(fixTasks().single().status).isEqualTo(TaskStatus.OPEN)

        recorder.collected(org.tenant, run.plusSeconds(120), SATISFIED, "CTRL-A")
        refresh()

        assertThat(live(id)).isEmpty()
        assertThat(changes().last().recovered).containsExactly("CTRL-A")
        assertThat(fixTasks().single().status).isEqualTo(TaskStatus.DONE)
    }

    @Test
    fun `a failure that arrives after a newer partial run still counts, and only a later pass answers it`() {
        val id = validated()
        recorder.collected(org.tenant, run.plusSeconds(60), SATISFIED, "CTRL-B")
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        refresh()

        assertThat(live(id).map { it["controlId"] }).containsExactly("CTRL-A")

        // A pass older than the failure, arriving late, answers nothing.
        recorder.collected(org.tenant, run.minusSeconds(60), SATISFIED, "CTRL-A")
        refresh()
        assertThat(live(id).map { it["controlId"] }).containsExactly("CTRL-A")

        recorder.collected(org.tenant, run.plusSeconds(30), SATISFIED, "CTRL-A")
        refresh()
        assertThat(live(id)).isEmpty()
        assertThat(changes().last().recovered).containsExactly("CTRL-A")
    }

    @Test
    fun `a pass that arrived before an older failure of the same control wins over it`() {
        val id = validated()
        recorder.collected(org.tenant, run.plusSeconds(30), SATISFIED, "CTRL-A")
        recorder.collected(org.tenant, run.plusSeconds(60), SATISFIED, "CTRL-B")
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        refresh()

        assertThat(live(id)).isEmpty()
        assertThat(changes()).isEmpty()
    }

    @Test
    fun `another provider's pass does not recover a control`() {
        val id = validated()
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        refresh()
        recorder.collected(org.tenant, run.plusSeconds(60), SATISFIED, "CTRL-A", provider = "external-surface")
        refresh()

        assertThat(live(id).map { it["controlId"] }).containsExactly("CTRL-A")
        assertThat(changes()).hasSize(1)
    }

    @Test
    fun `before validation only the consultant sees the current state, and validation then announces it`() {
        val id = org.answered().also(org::submit)
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        refresh()

        assertThat(live(id, org.consultant).map { it["controlId"] }).containsExactly("CTRL-A")
        assertThat(changes()).isEmpty()
        assertThat(fixTasks()).isEmpty()

        org.validate(id)
        refresh()

        assertThat(changes().single().newlyFailing).containsExactly("CTRL-A")
        assertThat(fixTasks().single().reference).isEqualTo("nis2-qnrcs/CTRL-A")
    }

    @Test
    fun `a control that was already a gap is not announced again`() {
        validatedWith("A" to "no")
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        refresh()

        assertThat(changes()).isEmpty()
        assertThat(fixTasks()).isEmpty()
    }

    @Test
    fun `a control that was a gap on submit, was fixed and broke again is announced`() {
        // The control already fails by evidence when the answers are submitted: the stored result has it as a gap.
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        val failingOnSubmit = validated()
        refresh()
        assertThat(changes()).isEmpty()

        recorder.collected(org.tenant, run.plusSeconds(60), SATISFIED, "CTRL-A")
        refresh()
        assertThat(live(failingOnSubmit).map { it["status"] }).containsExactly("compliant")

        recorder.collected(org.tenant, run.plusSeconds(120), NOT_SATISFIED, "CTRL-A")
        refresh()

        assertThat(changes().single().newlyFailing).containsExactly("CTRL-A")
        assertThat(fixTasks().single().status).isEqualTo(TaskStatus.OPEN)
    }

    @Test
    fun `withdrawn evidence stops counting, which is not a recovery, and takes the fix task back`() {
        val id = validated()
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        refresh()

        recorder.withdrawn(org.tenant, run.plusSeconds(60))
        refresh()

        assertThat(live(id)).isEmpty()
        assertThat(changes()).hasSize(1)
        assertThat(fixTasks()).isEmpty()

        // Collected before the withdrawal and delivered after it: still withdrawn.
        recorder.collected(org.tenant, run.plusSeconds(30), NOT_SATISFIED, "CTRL-A")
        refresh()
        assertThat(live(id)).isEmpty()
        assertThat(changes()).hasSize(1)

        // Connected again: what it finds now counts, and is told again.
        recorder.collected(org.tenant, run.plusSeconds(120), NOT_SATISFIED, "CTRL-A")
        refresh()
        assertThat(changes()).hasSize(2)
        assertThat(changes().last().newlyFailing).containsExactly("CTRL-A")
        assertThat(fixTasks().single().status).isEqualTo(TaskStatus.OPEN)
    }

    @Test
    fun `withdrawing one provider keeps the other's evidence, and an earlier withdrawal arriving late changes nothing`() {
        val id = validated()
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-B", provider = "external-surface")
        refresh()

        recorder.withdrawn(org.tenant, run.plusSeconds(60))
        recorder.withdrawn(org.tenant, run.minusSeconds(60))
        recorder.collected(org.tenant, run.plusSeconds(30), NOT_SATISFIED, "CTRL-A")
        refresh()

        assertThat(live(id).map { it["controlId"] }).containsExactly("CTRL-B")
        assertThat(changes()).hasSize(1)
        assertThat(fixTasks().map { it.reference }).containsExactly("nis2-qnrcs/CTRL-B")
    }

    private fun validatedWith(answer: Pair<String, String>) =
        org.answered(answer, "B" to "yes", "D" to "yes").also {
            org.submit(it)
            org.validate(it)
        }

    @Test
    fun `without evidence there is no current state and nothing is written`() {
        val id = validated()
        refresh()

        assertThat(rows()).isZero()
        assertThat(live(id)).isEmpty()
        assertThat(changes()).isEmpty()
    }

    @Test
    fun `without a responsible person the change is still announced, and the task is created later`() {
        val other = AssessmentDriver(mvc, UUID.randomUUID())
        org = other
        scopes.declare(org.tenant, THREE_CONTROLS_SCOPE)
        validated()
        recorder.collected(org.tenant, run, NOT_SATISFIED, "CTRL-A")
        refresh()
        assertThat(changes()).hasSize(1)
        assertThat(fixTasks()).isEmpty()

        members.add(org.tenant, org.officerSub, "responsible")
        refresh()
        assertThat(changes()).hasSize(1)
        assertThat(fixTasks().single().assigneeId).isEqualTo(org.officerSub)
    }

    @Test
    fun `another organization's evidence never changes this one`() {
        val id = validated()
        recorder.collected(UUID.randomUUID(), run, NOT_SATISFIED, "CTRL-A")
        refresh()

        assertThat(live(id)).isEmpty()
        assertThat(changes()).isEmpty()
    }
}

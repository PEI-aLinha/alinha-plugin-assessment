package pt.alinha.assessment.internal.domain

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import pt.alinha.core.compliance.Catalogue
import pt.alinha.core.compliance.Control
import pt.alinha.core.compliance.ControlEvaluation
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.compliance.ControlStatus.COMPLIANT
import pt.alinha.core.compliance.ControlStatus.GAP
import pt.alinha.core.compliance.ControlStatus.PARTIAL
import pt.alinha.core.compliance.Evaluation
import pt.alinha.core.compliance.Level
import pt.alinha.core.compliance.Requirement
import java.time.Instant
import java.time.LocalDate

class RoadmapRulesTest {
    private val evaluatedAt = Instant.parse("2026-11-26T10:00:00Z")

    private fun control(id: String, level: String, technical: Boolean = false) =
        Control(id, "Title $id", level, technical, listOf("Evidence $id."), emptyList())

    /** QNRCS scale (the v1 default): basic, substantial, high. */
    private val catalogue = Catalogue(
        framework = "nis2-qnrcs", version = 1, title = "Test", sources = emptyList(),
        requirements = listOf(
            Requirement("REQ-1", "Reference 1", "Requirement 1.", listOf("A", "B")),
            Requirement("REQ-2", "Reference 2", "Requirement 2.", listOf("A", "C")),
        ),
        controls = listOf(control("A", "basic"), control("B", "substantial"), control("C", "high", technical = true), control("D", "basic")),
    )

    private fun evaluation(catalogue: Catalogue, vararg controls: Pair<String, ControlStatus>) = Evaluation(
        engineVersion = "test", currentLevel = null, targetLevel = catalogue.levels.last().id, coverage = 0.0,
        controls = controls.map { (id, status) ->
            ControlEvaluation(id, catalogue.controls.single { it.id == id }.level, status, id, null)
        },
        framework = catalogue.framework, catalogueVersion = catalogue.version, domains = emptyList(), gaps = emptyList(),
    )

    private fun plan(vararg controls: Pair<String, ControlStatus>) =
        RoadmapRules.plan(catalogue, evaluation(catalogue, *controls), evaluatedAt)

    @Test
    fun `one action per gap or partial control, none for a compliant one`() {
        val actions = plan("A" to COMPLIANT, "B" to PARTIAL, "C" to GAP)

        assertThat(actions.map { it.controlId }).containsExactlyInAnyOrder("B", "C")
    }

    @Test
    fun `the deadline day follows the Lisbon calendar`() {
        // 23:30 UTC on 1 July is already 00:30 on 2 July in Lisbon (UTC+1): the deadline is 30 days after the 2nd.
        val action = RoadmapRules.plan(
            catalogue,
            evaluation(catalogue, "A" to GAP),
            Instant.parse("2026-07-01T23:30:00Z"),
        ).single()

        assertThat(action.dueOn).isEqualTo(LocalDate.parse("2026-08-01"))
    }

    @Test
    fun `no gaps, no actions`() {
        assertThat(plan("A" to COMPLIANT, "D" to COMPLIANT)).isEmpty()
    }

    @ParameterizedTest
    @CsvSource(
        "FOUNDATION,GAP,HIGH",
        "FOUNDATION,PARTIAL,MEDIUM",
        "UP_TO_TARGET,GAP,MEDIUM",
        "UP_TO_TARGET,PARTIAL,LOW",
    )
    fun `priority comes from the gap severity and the target tier`(
        tier: RoadmapRules.Tier, status: ControlStatus, expected: ActionPriority,
    ) {
        assertThat(RoadmapRules.priority(tier, status)).isEqualTo(expected)
    }

    @ParameterizedTest
    @CsvSource("FOUNDATION", "UP_TO_TARGET", "ABOVE_TARGET")
    fun `a compliant control has no priority`(tier: RoadmapRules.Tier) {
        assertThat(RoadmapRules.priority(tier, COMPLIANT)).isNull()
    }

    @ParameterizedTest
    @CsvSource("GAP", "PARTIAL")
    fun `a control above the target level has no priority`(status: ControlStatus) {
        assertThat(RoadmapRules.priority(RoadmapRules.Tier.ABOVE_TARGET, status)).isNull()
    }

    @ParameterizedTest
    @CsvSource(
        "basic,basic,FOUNDATION",
        "basic,high,FOUNDATION",
        "substantial,substantial,UP_TO_TARGET",
        "substantial,high,UP_TO_TARGET",
        "high,high,UP_TO_TARGET",
        "substantial,basic,ABOVE_TARGET",
        "high,substantial,ABOVE_TARGET",
        "unknown,basic,UP_TO_TARGET",
        "high,unknown,UP_TO_TARGET",
    )
    fun `the tier places the control's level against the target level`(
        level: String, target: String, expected: RoadmapRules.Tier,
    ) {
        assertThat(RoadmapRules.tier(catalogue, level, target)).isEqualTo(expected)
    }

    @Test
    fun `a basic gap comes before a substantial partial control`() {
        val actions = RoadmapRules.plan(
            catalogue, evaluation(catalogue, "B" to PARTIAL, "A" to GAP).copy(targetLevel = "substantial"), evaluatedAt,
        )

        assertThat(actions.map { it.controlId to it.priority })
            .containsExactly("A" to ActionPriority.HIGH, "B" to ActionPriority.LOW)
    }

    @Test
    fun `an assessment aiming at basic gets no actions for the levels above it`() {
        val actions = RoadmapRules.plan(
            catalogue, evaluation(catalogue, "A" to PARTIAL, "B" to GAP, "C" to GAP).copy(targetLevel = "basic"),
            evaluatedAt,
        )

        assertThat(actions.map { it.controlId }).containsExactly("A")
    }

    @Test
    fun `on the QNRCS scale, a gap on a basic control is high and one above basic is medium`() {
        val actions = plan("A" to GAP, "B" to GAP, "C" to GAP).associateBy { it.controlId }

        assertThat(actions.getValue("A").priority).isEqualTo(ActionPriority.HIGH)
        assertThat(actions.getValue("B").priority).isEqualTo(ActionPriority.MEDIUM)
        assertThat(actions.getValue("C").priority).isEqualTo(ActionPriority.MEDIUM)
    }

    @Test
    fun `on a scale whose lowest level has no controls, the first level with controls comes first`() {
        // SOC-CMM: level "0" (Inexistente) has no controls, so level "1" is the foundation.
        val socCmm = Catalogue(
            framework = "soc-cmm", version = 1, title = "Test", sources = emptyList(), requirements = emptyList(),
            controls = listOf(control("P1", "1"), control("P3", "3")),
            levels = listOf(Level("0", "Inexistente"), Level("1", "Inicial"), Level("2", "Gerido"), Level("3", "Definido")),
        )

        val actions = RoadmapRules.plan(socCmm, evaluation(socCmm, "P1" to GAP, "P3" to GAP), evaluatedAt)
            .associateBy { it.controlId }

        assertThat(actions.getValue("P1").priority).isEqualTo(ActionPriority.HIGH)
        assertThat(actions.getValue("P3").priority).isEqualTo(ActionPriority.MEDIUM)
    }

    @Test
    fun `a catalogue with no controls plans an empty roadmap instead of failing the submit`() {
        val empty = Catalogue(
            framework = "empty", version = 1, title = "Test", sources = emptyList(), requirements = emptyList(),
            controls = emptyList(),
        )

        assertThat(RoadmapRules.plan(empty, evaluation(empty), evaluatedAt)).isEmpty()
    }

    @Test
    fun `controls whose level is not on the scale get the lower priorities instead of failing the submit`() {
        val offScale = Catalogue(
            framework = "off-scale", version = 1, title = "Test", sources = emptyList(), requirements = emptyList(),
            controls = listOf(control("X", "unknown")),
        )

        val action = RoadmapRules.plan(offScale, evaluation(offScale, "X" to GAP), evaluatedAt).single()

        assertThat(action.priority).isEqualTo(ActionPriority.MEDIUM)
    }

    @Test
    fun `a gap on a control the catalogue does not have fails, rather than leaving it out of the roadmap`() {
        val unknown = evaluation(catalogue, "A" to GAP).let { it.copy(controls = it.controls.map { c -> c.copy(controlId = "Z") }) }

        assertThatThrownBy { RoadmapRules.plan(catalogue, unknown, evaluatedAt) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("control Z")
    }

    @Test
    fun `the deadline follows the priority, counted from the evaluation day`() {
        val actions = plan("A" to GAP, "D" to PARTIAL, "B" to PARTIAL).associateBy { it.controlId }

        assertThat(actions.getValue("A").dueOn).isEqualTo(LocalDate.parse("2026-12-26"))
        assertThat(actions.getValue("D").dueOn).isEqualTo(LocalDate.parse("2027-02-24"))
        assertThat(actions.getValue("B").dueOn).isEqualTo(LocalDate.parse("2027-05-25"))
    }

    @Test
    fun `technical controls go to the technical team, the others to the responsible person`() {
        val actions = plan("A" to GAP, "C" to GAP).associateBy { it.controlId }

        assertThat(actions.getValue("A").owner).isEqualTo(ActionOwner.RESPONSIBLE)
        assertThat(actions.getValue("C").owner).isEqualTo(ActionOwner.TECHNICAL)
    }

    @Test
    fun `each action carries the control's title, evidence and every legal reference that asks for it`() {
        val a = plan("A" to GAP).single()

        assertThat(a.title).isEqualTo("Title A")
        assertThat(a.evidence).containsExactly("Evidence A.")
        assertThat(a.legalReferences).containsExactly("Reference 1", "Reference 2")
    }

    @Test
    fun `most urgent first`() {
        val actions = plan("A" to PARTIAL, "B" to GAP, "C" to PARTIAL, "D" to GAP)

        assertThat(actions.map { it.priority })
            .containsExactly(ActionPriority.HIGH, ActionPriority.MEDIUM, ActionPriority.MEDIUM, ActionPriority.LOW)
    }

    @Test
    fun `within one priority, catalogue order, whatever order the evaluation lists the controls in`() {
        // A and D (basic gaps) tie on high; B and C (gaps above basic) tie on medium. The catalogue order is A, B, C, D.
        val actions = plan("D" to GAP, "C" to GAP, "B" to GAP, "A" to GAP)

        assertThat(actions.map { it.controlId }).containsExactly("A", "D", "B", "C")
    }
}

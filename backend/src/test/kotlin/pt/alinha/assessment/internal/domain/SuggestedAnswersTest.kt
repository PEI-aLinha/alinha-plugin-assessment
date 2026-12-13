package pt.alinha.assessment.internal.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import pt.alinha.assessment.internal.persistence.ProviderEvidenceEntity
import pt.alinha.core.compliance.Answer
import pt.alinha.pluginapi.EvidenceOutcome
import pt.alinha.pluginapi.EvidenceStrength
import java.time.Instant
import java.util.UUID

private val AT = Instant.parse("2026-12-11T10:00:00Z")

private fun row(
    provider: String, control: String, outcome: EvidenceOutcome,
    strength: EvidenceStrength = EvidenceStrength.TECHNICALLY_VERIFIED, at: Instant = AT,
) = ProviderEvidenceEntity(UUID.randomUUID(), provider, UUID.randomUUID(), control, outcome, strength, at)

class SuggestedAnswersTest {
    @Test
    fun `a passed check of the provider suggests partial, never more`() {
        val suggestion = SuggestedAnswers.suggest(
            "PR.SP-4-S-Q2", listOf(row("code-repository", "PR.SP-4-S", EvidenceOutcome.SATISFIED)), answered = null,
        )

        assertThat(suggestion).isEqualTo(SuggestedAnswer(Answer.PARTIAL, "code-repository", passed = true, basedOn = AT))
    }

    @Test
    fun `a failed check suggests no, whatever its strength`() {
        val suggestion = SuggestedAnswers.suggest(
            "PR.SD-2-B-Q1",
            listOf(
                row("external-surface", "PR.SD-2-B", EvidenceOutcome.SATISFIED),
                row("external-surface", "PR.SD-2-B", EvidenceOutcome.NOT_SATISFIED, EvidenceStrength.SELF_REPORTED),
            ),
            answered = null,
        )

        assertThat(suggestion?.answer).isEqualTo(Answer.NO)
        assertThat(suggestion?.passed).isFalse()
    }

    @Test
    fun `a pass that is only self declared suggests nothing`() {
        val rows = listOf(row("external-surface", "PR.SP-1-B", EvidenceOutcome.SATISFIED, EvidenceStrength.SELF_REPORTED))

        assertThat(SuggestedAnswers.suggest("PR.SP-1-B-Q1", rows, answered = null)).isNull()
    }

    @Test
    fun `nothing is suggested for a question without a rule, another provider or another control`() {
        val code = listOf(row("code-repository", "PR.SP-4-S", EvidenceOutcome.SATISFIED))

        assertThat(SuggestedAnswers.suggest("GR.CO-3-B-Q1", code, answered = null)).isNull()
        assertThat(SuggestedAnswers.suggest("PR.SD-2-B-Q1", code, answered = null)).isNull()
        assertThat(SuggestedAnswers.suggest("PR.SP-4-S-Q2", emptyList(), answered = null)).isNull()
    }

    @Test
    fun `nothing is suggested when the answer already is the suggestion`() {
        val rows = listOf(row("code-repository", "PR.SP-4-S", EvidenceOutcome.SATISFIED))

        assertThat(SuggestedAnswers.suggest("PR.SP-4-S-Q2", rows, answered = Answer.PARTIAL)).isNull()
        assertThat(SuggestedAnswers.suggest("PR.SP-4-S-Q2", rows, answered = Answer.YES)?.answer).isEqualTo(Answer.PARTIAL)
    }

    @Test
    fun `the date is the newest result that supports the suggestion`() {
        val newer = AT.plusSeconds(3600)
        val rows = listOf(
            row("code-repository", "PR.SP-4-S", EvidenceOutcome.SATISFIED, at = AT),
            row("code-repository", "PR.SP-4-S", EvidenceOutcome.SATISFIED, at = newer),
        )

        assertThat(SuggestedAnswers.suggest("PR.SP-4-S-Q2", rows, answered = null)?.basedOn).isEqualTo(newer)
    }

    @Test
    fun `a rule without a failure answer suggests nothing when its check fails`() {
        val rows = listOf(row("external-surface", "ID.AR-7-S", EvidenceOutcome.NOT_SATISFIED))

        assertThat(SuggestedAnswers.suggest("ID.AR-7-S-Q1", rows, answered = null)).isNull()
    }

    @Test
    fun `every rule names a control the evidence map of the framework maps for that provider`() {
        val map = java.nio.file.Files.readString(
            java.nio.file.Path.of(System.getProperty("user.dir")).let { dir ->
                generateSequence(dir) { it.parent }.map { it.resolve("frameworks/nis2-qnrcs/evidence-v1.yaml") }
                    .first { java.nio.file.Files.exists(it) }
            },
        )
        val byProvider = map.split("- provider: ").drop(1).associate { block ->
            block.lineSequence().first().trim() to block
        }
        SuggestedAnswers.RULES.forEach { (question, rule) ->
            assertThat(byProvider[rule.provider]).describedAs("provider of $question").contains(rule.controlId)
        }
    }
}

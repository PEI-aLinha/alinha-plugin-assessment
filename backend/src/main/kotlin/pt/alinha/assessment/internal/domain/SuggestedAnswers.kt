package pt.alinha.assessment.internal.domain

import pt.alinha.assessment.internal.persistence.ProviderEvidenceEntity
import pt.alinha.core.compliance.Answer
import pt.alinha.pluginapi.EvidenceOutcome
import pt.alinha.pluginapi.EvidenceStrength
import java.time.Instant

/**
 * A suggested answer to one question, from a provider's results for its control: the person confirms it or ignores it,
 * and nothing is ever answered for them. [passed] false means a check failed. [basedOn] is when the newest result that
 * supports it was collected.
 */
data class SuggestedAnswer(val answer: Answer, val provider: String, val passed: Boolean, val basedOn: Instant)

/**
 * Which questions a provider's technical results say something about, kept here in one place. Deterministic and
 * rule-based: no model is involved (RNF05). The Compliance Engine stays the source of control status; this only
 * pre-fills what a person would otherwise type.
 *
 * What a provider can see is narrower than what a question asks (a website's headers are not the whole network's
 * configuration), so a pass never suggests more than [Answer.PARTIAL]; a failed check suggests [Answer.NO] when the
 * rule says a failure settles the question, and nothing otherwise. The control ids are the ones the framework's evidence
 * map (`frameworks/<fw>/evidence-v<n>.yaml`) lists for the provider: read there, never changed from here
 * (`SuggestedAnswersTest` checks it).
 */
object SuggestedAnswers {
    data class Rule(val provider: String, val controlId: String, val onFail: Answer? = Answer.NO)

    val RULES: Map<String, Rule> = mapOf(
        // Changes reach production through review, with secrets and protected branches checked (code-repository).
        "PR.SP-4-S-Q1" to Rule("code-repository", "PR.SP-4-S"),
        "PR.SP-4-S-Q2" to Rule("code-repository", "PR.SP-4-S"),
        // Visitors reach the site over current, verified encryption (external-surface).
        "PR.SD-2-B-Q1" to Rule("external-surface", "PR.SD-2-B"),
        // Browser protections and e-mail that pretends to come from the organization is refused: SPF, DKIM, DMARC.
        "PR.SP-1-B-Q1" to Rule("external-surface", "PR.SP-1-B"),
        // A published way to report a vulnerability helps the process the question asks about, but its absence does not
        // say there is no process.
        "ID.AR-7-S-Q1" to Rule("external-surface", "ID.AR-7-S", onFail = null),
    )

    /**
     * The suggestion for [questionId] from the standing [rows] of its control, or null: no rule, no result of the
     * rule's provider that settles it, or the person already [answered] what it would suggest. A result counts as a pass
     * only when technically verified or stronger; a self-reported one never does (as in the questionnaire's
     * verification).
     */
    fun suggest(questionId: String, rows: List<ProviderEvidenceEntity>?, answered: Answer?): SuggestedAnswer? {
        val rule = RULES[questionId] ?: return null
        val own = rows.orEmpty().filter { it.provider == rule.provider && it.controlId == rule.controlId }
        val failed = own.filter { it.outcome == EvidenceOutcome.NOT_SATISFIED }
        val suggestion = if (failed.isNotEmpty()) {
            rule.onFail?.let { SuggestedAnswer(it, rule.provider, passed = false, basedOn = failed.maxOf { r -> r.collectedAt }) }
        } else {
            val passes = own.filter { it.strength.isAtLeast(EvidenceStrength.TECHNICALLY_VERIFIED) }
            if (passes.isEmpty()) null else SuggestedAnswer(Answer.PARTIAL, rule.provider, passed = true, basedOn = passes.maxOf { it.collectedAt })
        }
        return suggestion?.takeIf { it.answer != answered }
    }
}

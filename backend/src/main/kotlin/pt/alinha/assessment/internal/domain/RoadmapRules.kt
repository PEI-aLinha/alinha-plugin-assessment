package pt.alinha.assessment.internal.domain

import pt.alinha.core.compliance.Catalogue
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.compliance.Evaluation
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** How urgent an action is, with the days it gets to be done. The roadmap sorts by [days], never by enum order. */
enum class ActionPriority(val days: Long) { HIGH(30), MEDIUM(90), LOW(180) }

/** Who carries the action out, until the consultant reassigns it (assessment#8). */
enum class ActionOwner { RESPONSIBLE, TECHNICAL }

/** One remediation action, planned from one control the engine found [ControlStatus.PARTIAL] or a gap. */
data class PlannedAction(
    val controlId: String,
    val title: String,
    val priority: ActionPriority,
    val owner: ActionOwner,
    val dueOn: LocalDate,
    /** The legal references of every catalogue requirement the control satisfies, in catalogue order. */
    val legalReferences: List<String>,
    /** What proves the action is done: the control's verification criteria. */
    val evidence: List<String>,
)

/**
 * The deterministic baseline roadmap (assessment#6, FR13): one action per control that is not compliant. No LLM
 * involved (RNF05); the AI recommendations come on top of it (assessment#7) and the consultant validates the whole
 * (assessment#8). [VERSION] is stored with each roadmap, so a roadmap can always be explained.
 *
 * Not yet: raising the priority with the risk levels of Risk & Assets, whose public API has no risks yet.
 */
object RoadmapRules {
    const val VERSION = "roadmap-rules/1"

    /**
     * Gap severity x level. The first level of the catalogue's scale that has controls (`basic` for QNRCS, `1` for
     * SOC-CMM, ADR 0007) is needed for any level above it, since levels are cumulative (Regulamento 756/2026, art.
     * 30.º n.º 2), so its gaps come first; a gap outweighs a partial control. Null for a compliant control, which
     * needs no action.
     */
    fun priority(onFirstLevel: Boolean, status: ControlStatus): ActionPriority? = when (status) {
        ControlStatus.GAP -> if (onFirstLevel) ActionPriority.HIGH else ActionPriority.MEDIUM
        ControlStatus.PARTIAL -> if (onFirstLevel) ActionPriority.MEDIUM else ActionPriority.LOW
        ControlStatus.COMPLIANT -> null
    }

    /**
     * The actions for [evaluation] of [catalogue]: most urgent first, then in catalogue order. Never throws on the
     * scale: plan runs inside submit, so a catalogue with no controls on its scale (or none at all) must not roll the
     * submission back. Without a first level, every action gets the lower priority of its status.
     *
     * A control the catalogue does not have is different: the engine evaluated this very catalogue, so that is an
     * engine fault, and failing is better than a roadmap that silently drops a gap.
     */
    fun plan(catalogue: Catalogue, evaluation: Evaluation, evaluatedAt: Instant): List<PlannedAction> {
        val controls = catalogue.controls.associateBy { it.id }
        val catalogueOrder = catalogue.controls.withIndex().associate { (index, control) -> control.id to index }
        val firstLevel = catalogue.levels.firstOrNull { level -> catalogue.controls.any { it.level == level.id } }?.id
        val evaluationDay = LocalDate.ofInstant(evaluatedAt, ZoneOffset.UTC)
        return evaluation.controls
            .filter { it.status != ControlStatus.COMPLIANT }
            .mapNotNull { evaluated ->
                val control = checkNotNull(controls[evaluated.controlId]) {
                    "The evaluation has control ${evaluated.controlId}, which is not in " +
                        "${catalogue.framework} v${catalogue.version}"
                }
                val priority = priority(control.level == firstLevel, evaluated.status) ?: return@mapNotNull null
                PlannedAction(
                    controlId = control.id,
                    title = control.title,
                    priority = priority,
                    owner = if (control.technical) ActionOwner.TECHNICAL else ActionOwner.RESPONSIBLE,
                    dueOn = evaluationDay.plusDays(priority.days),
                    legalReferences = catalogue.requirements.filter { control.id in it.controls }.map { it.reference },
                    evidence = control.evidence,
                )
            }
            .sortedWith(compareBy({ it.priority.days }, { catalogueOrder.getValue(it.controlId) }))
    }
}

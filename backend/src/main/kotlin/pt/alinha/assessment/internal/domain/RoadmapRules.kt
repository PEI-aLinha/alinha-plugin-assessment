package pt.alinha.assessment.internal.domain

import pt.alinha.core.compliance.Catalogue
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.compliance.Evaluation
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Deadlines are the client's calendar days, not UTC: a submission at 00:30 in Lisbon is already the next day. */
private val LISBON: ZoneId = ZoneId.of("Europe/Lisbon")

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
 * The risk register raises actions on top of this order when the roadmap is read ([RoadmapRanking]).
 */
object RoadmapRules {
    const val VERSION = "roadmap-rules/1"

    /**
     * Where a control sits against the assessment's target level, the "target tier" of the priority. Levels are
     * cumulative (Regulamento 756/2026, art. 30.º n.º 2), so the first level of the catalogue's scale that has
     * controls (`basic` for QNRCS, `1` for SOC-CMM, ADR 0007) is the [FOUNDATION] of every level above it.
     */
    enum class Tier {
        /** On the first level with controls: needed for any target. */
        FOUNDATION,

        /** Above the foundation, up to and including the target level. */
        UP_TO_TARGET,

        /** Above the target level: not asked of this assessment, so it gets no action. */
        ABOVE_TARGET,
    }

    /**
     * Gap severity x target tier: foundation gaps come first and a gap outweighs a partial control, so a basic gap
     * comes before a substantial partial one. Null when the control needs no action: compliant, or above the target.
     */
    fun priority(tier: Tier, status: ControlStatus): ActionPriority? = when {
        status == ControlStatus.COMPLIANT || tier == Tier.ABOVE_TARGET -> null
        status == ControlStatus.GAP -> if (tier == Tier.FOUNDATION) ActionPriority.HIGH else ActionPriority.MEDIUM
        else -> if (tier == Tier.FOUNDATION) ActionPriority.MEDIUM else ActionPriority.LOW
    }

    /**
     * The tier of a control on [level] in [catalogue], for an assessment aiming at [targetLevel]. A level that is not
     * on the scale (or a target that is not) is never above the target: the engine decides what it evaluates, so such
     * a control still gets an action, with the lower priorities.
     */
    fun tier(catalogue: Catalogue, level: String, targetLevel: String): Tier {
        val scale = catalogue.levels.map { it.id }
        val foundation = scale.firstOrNull { id -> catalogue.controls.any { it.level == id } }
        val position = scale.indexOf(level)
        val target = scale.indexOf(targetLevel)
        return when {
            level == foundation -> Tier.FOUNDATION
            position >= 0 && target >= 0 && position > target -> Tier.ABOVE_TARGET
            else -> Tier.UP_TO_TARGET
        }
    }

    /**
     * The actions for [evaluation] of [catalogue]: most urgent first, then in catalogue order. Never throws on the
     * scale: plan runs inside submit, so a catalogue with no controls on its scale (or none at all) must not roll the
     * submission back. Without a first level, every action gets the lower priority of its status. Controls above the
     * evaluation's target level get no action, whatever their status.
     *
     * A control the catalogue does not have is different: the engine evaluated this very catalogue, so that is an
     * engine fault, and failing is better than a roadmap that silently drops a gap.
     */
    fun plan(catalogue: Catalogue, evaluation: Evaluation, evaluatedAt: Instant): List<PlannedAction> {
        val controls = catalogue.controls.associateBy { it.id }
        val catalogueOrder = catalogue.controls.withIndex().associate { (index, control) -> control.id to index }
        val evaluationDay = LocalDate.ofInstant(evaluatedAt, LISBON)
        return evaluation.controls
            .mapNotNull { evaluated ->
                val control = checkNotNull(controls[evaluated.controlId]) {
                    "The evaluation has control ${evaluated.controlId}, which is not in " +
                        "${catalogue.framework} v${catalogue.version}"
                }
                val tier = tier(catalogue, control.level, evaluation.targetLevel)
                val priority = priority(tier, evaluated.status) ?: return@mapNotNull null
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

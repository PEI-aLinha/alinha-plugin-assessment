package pt.alinha.assessment.internal

import org.springframework.stereotype.Component
import pt.alinha.assessment.internal.persistence.AssessmentEntity
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.RoadmapEntity
import pt.alinha.assessment.internal.persistence.RoadmapRepository

/** The roadmap read when no framework is asked for, if the organization has one (the regulation aLinha is built on). */
const val DEFAULT_ROADMAP_FRAMEWORK = "nis2-qnrcs"

/**
 * The current roadmap of each framework. There is one roadmap per assessment (`roadmap_assessment_uq`), and each
 * assessment has one framework, so the current roadmap of a framework is the newest roadmap of that framework's
 * assessments: a SOC-CMM submit never hides the NIS2/QNRCS roadmap (ADR 0007, maturity and compliance are never
 * compared). The framework is read from the assessment, so the roadmap table needs no copy of it.
 *
 * Reads every roadmap of the organization: one per submitted assessment, a handful per organization. Both
 * repositories filter by the current tenant (TenantOwnedEntity). Callers run it inside their own transaction.
 */
@Component
class CurrentRoadmaps(
    private val roadmaps: RoadmapRepository,
    private val assessments: AssessmentRepository,
) {
    /** One per framework with a roadmap: the default framework first, then by framework id. */
    fun all(): List<CurrentRoadmap> {
        val stored = roadmaps.findAllBy()
        if (stored.isEmpty()) return emptyList()
        val byId = assessments.findAllByIdIn(stored.map { it.assessmentId }.toSet()).associateBy { it.id }
        return stored
            .filter { it.assessmentId in byId }
            .groupBy { byId.getValue(it.assessmentId).framework }
            .map { (framework, ofFramework) ->
                val newest = ofFramework.maxWith(NEWEST)
                CurrentRoadmap(framework, newest, byId.getValue(newest.assessmentId), ofFramework)
            }
            .sortedWith(compareBy({ it.framework != DEFAULT_ROADMAP_FRAMEWORK }, { it.framework }))
    }

    /**
     * The current roadmap of [framework], or null when it has none. Without a framework: the
     * [DEFAULT_ROADMAP_FRAMEWORK] roadmap if there is one, else the newest roadmap of any framework (what
     * `GET /roadmap` answered before roadmaps were per framework).
     */
    fun of(framework: String?): CurrentRoadmap? {
        val all = all()
        if (framework != null) return all.find { it.framework == framework }
        return all.find { it.framework == DEFAULT_ROADMAP_FRAMEWORK }
            ?: all.maxWithOrNull(compareBy(NEWEST) { it.roadmap })
    }

    private companion object {
        /** As `order by generated_at, id` in PostgreSQL, which compares uuids as unsigned bytes, like their text. */
        val NEWEST = compareBy<RoadmapEntity>({ it.generatedAt }, { it.id.toString() })
    }
}

/**
 * The current [roadmap] of [framework], planned for [assessment]. [ofFramework] holds every roadmap of the framework,
 * this one included: their proposals still show on the current one, since a proposal outlives the next submit.
 */
data class CurrentRoadmap(
    val framework: String,
    val roadmap: RoadmapEntity,
    val assessment: AssessmentEntity,
    val ofFramework: List<RoadmapEntity>,
)

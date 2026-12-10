package pt.alinha.assessment

import org.springframework.stereotype.Component
import pt.alinha.pluginapi.AlinhaPlugin
import pt.alinha.pluginapi.PluginKind
import pt.alinha.pluginapi.PluginManifest

/** Registers the plugin in the core's Module Registry. Keep in sync with plugin.yaml. */
@Component
class AssessmentPlugin : AlinhaPlugin {
    override val manifest = PluginManifest(
        id = "assessment",
        name = "Assessment",
        kind = PluginKind.FEATURE,
        version = "0.1.0",
        publishes = setOf("AssessmentSubmitted", "AssessmentEvaluated", "RoadmapValidated"),
        consumes = setOf("EvidenceCollected"),
        permissions = setOf(READ, START, ANSWER, ANSWER_ASSIGNED, DELEGATE, SUBMIT, REVIEW, ROADMAP_READ, ROADMAP_EDIT),
        rolePermissions = mapOf(
            // The roadmap only once validated (RF22): RoadmapReader refuses an unvalidated one to anyone without roadmap:edit.
            "responsible" to setOf(READ, START, ANSWER, DELEGATE, SUBMIT, ROADMAP_READ),
            // Analysts never open the whole assessment: they read and answer only the questions the Designated
            // Officer delegated to them as tasks (assessment#37, PRODUCT.md "sees only the tasks assigned to him").
            "analyst" to setOf(ANSWER_ASSIGNED),
            // The consultant sees the computed results before the client does (assessment#5, #8).
            // The consultant reads and extends the roadmap; the client reads it once validated (assessment#8).
            "consultant" to setOf(READ, REVIEW, ROADMAP_READ, ROADMAP_EDIT),
        ),
    )

    companion object {
        const val READ = "assessment:read"
        const val START = "assessment:start"
        const val ANSWER = "assessment:answer"
        /** Read and answer one question delegated to the caller (an open `assessment-question` task). */
        const val ANSWER_ASSIGNED = "assessment:answer-assigned"
        /** Delegate questions to the organization's analysts and take them back (as#4). */
        const val DELEGATE = "assessment:delegate"
        const val SUBMIT = "assessment:submit"
        const val REVIEW = "assessment:review"
        const val ROADMAP_READ = "roadmap:read"
        const val ROADMAP_EDIT = "roadmap:edit"
    }
}
package pt.alinha.assessment

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AssessmentPluginTest {
    @Test
    fun `manifest has the plugin id`() {
        assertEquals("assessment", AssessmentPlugin().manifest.id)
    }

    @Test
    fun `roles get least privilege`() {
        val m = AssessmentPlugin().manifest
        assertThat(m.permissions).containsExactlyInAnyOrder(
            "assessment:read", "assessment:start", "assessment:answer", "assessment:submit", "assessment:review",
            "assessment:answer-assigned", "assessment:delegate", "roadmap:read", "roadmap:edit", "roadmap:progress",
            "assessment:return", "assessment:comment", "roadmap:assign",
        )
        assertThat(m.rolePermissions).isEqualTo(
            mapOf(
                "responsible" to setOf(
                    "assessment:read", "assessment:start", "assessment:answer", "assessment:delegate", "assessment:submit",
                    "roadmap:read", "roadmap:progress", "assessment:comment",
                ),
                // assessment#37: never the whole assessment, only the questions delegated to them.
                "analyst" to setOf("assessment:answer-assigned"),
                "consultant" to setOf(
                    "assessment:read", "assessment:review", "assessment:return", "assessment:comment", "roadmap:read",
                    "roadmap:edit", "roadmap:assign",
                ),
            ),
        )
    }

    @Test
    fun `consumes the providers' withdrawal of evidence`() {
        assertThat(AssessmentPlugin().manifest.consumes).contains("EvidenceCollected", "EvidenceWithdrawn")
    }

    @Test
    fun `publishes the submit, evaluation and validation events`() {
        assertThat(AssessmentPlugin().manifest.publishes)
            .containsExactlyInAnyOrder(
                "AssessmentSubmitted", "AssessmentEvaluated", "RoadmapValidated", "ComplianceStateChanged", "AssessmentReturned",
            )
    }
}
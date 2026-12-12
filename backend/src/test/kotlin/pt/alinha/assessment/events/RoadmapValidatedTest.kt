package pt.alinha.assessment.events

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import pt.alinha.pluginapi.DomainEvent
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.util.UUID

class RoadmapValidatedTest {
    @Test
    fun `carries the fields docs-events lists, ids only`() {
        // Arrange
        val tenant = TenantId(UUID.randomUUID())
        val correlationId = UUID.randomUUID()
        val assessmentId = UUID.randomUUID()
        val roadmapId = UUID.randomUUID()
        val occurredAt = Instant.parse("2026-12-02T10:00:00Z")

        // Act
        val event = RoadmapValidated(tenant, correlationId, assessmentId, roadmapId, "consultant-sub", occurredAt)

        // Assert: docs/events.md (main repo): assessmentId, roadmapId, validatedBy, plus the DomainEvent fields.
        val published: DomainEvent = event
        assertThat(published.tenantId).isEqualTo(tenant)
        assertThat(published.correlationId).isEqualTo(correlationId)
        assertThat(published.occurredAt).isEqualTo(occurredAt)
        assertThat(event.assessmentId).isEqualTo(assessmentId)
        assertThat(event.roadmapId).isEqualTo(roadmapId)
        assertThat(event.validatedBy).isEqualTo("consultant-sub")
    }

    @Test
    fun `says only whether a note came with the validation, never its text`() {
        val tenant = TenantId(UUID.randomUUID())
        val plain = RoadmapValidated(tenant, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "c")
        val withNote = plain.copy(hasNote = true)

        assertThat(plain.hasNote).isFalse()
        assertThat(withNote.hasNote).isTrue()
    }
}

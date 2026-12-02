package pt.alinha.assessment.events

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import pt.alinha.pluginapi.DomainEvent
import pt.alinha.pluginapi.TenantId
import java.util.UUID

class RoadmapValidatedTest {
    @Test
    fun `carries the fields docs-events lists, ids only`() {
        // Arrange
        val tenant = TenantId(UUID.randomUUID())
        val event = RoadmapValidated(tenant, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "consultant-sub")

        // Act
        val fields = RoadmapValidated::class.java.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }

        // Assert: docs/events.md (main repo): assessmentId, roadmapId, validatedBy, plus the DomainEvent fields.
        assertThat(event).isInstanceOf(DomainEvent::class.java)
        assertThat(event.tenantId).isEqualTo(tenant)
        assertThat(fields).containsExactlyInAnyOrder(
            "tenantId", "correlationId", "assessmentId", "roadmapId", "validatedBy", "occurredAt",
        )
    }
}

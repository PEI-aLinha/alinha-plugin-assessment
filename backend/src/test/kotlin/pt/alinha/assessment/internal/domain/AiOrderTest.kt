package pt.alinha.assessment.internal.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

class AiOrderTest {
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val c = UUID.randomUUID()
    private val d = UUID.randomUUID()

    @Test
    fun `nothing accepted keeps the deterministic order`() {
        assertThat(AiOrder.apply(listOf(a, b, c, d), emptyMap())).containsExactly(a, b, c, d)
    }

    @Test
    fun `an id not in the roadmap is ignored`() {
        assertThat(AiOrder.apply(listOf(a, b), mapOf(UUID.randomUUID() to 1, b to 2))).containsExactly(a, b)
    }
}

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
    fun `everything accepted is the AI order`() {
        assertThat(AiOrder.apply(listOf(a, b, c, d), mapOf(a to 4, b to 3, c to 2, d to 1)))
            .containsExactly(d, c, b, a)
    }

    @Test
    fun `accepted actions swap only among their own places`() {
        assertThat(AiOrder.apply(listOf(a, b, c, d), mapOf(b to 3, d to 1))).containsExactly(a, d, c, b)
    }

    @Test
    fun `accepted actions with the same rank keep their deterministic order`() {
        assertThat(AiOrder.apply(listOf(a, b, c, d), mapOf(a to 2, b to 1, d to 2))).containsExactly(b, a, c, d)
    }

    @Test
    fun `an id not in the roadmap is ignored`() {
        assertThat(AiOrder.apply(listOf(a, b), mapOf(UUID.randomUUID() to 1, b to 2))).containsExactly(a, b)
    }
}

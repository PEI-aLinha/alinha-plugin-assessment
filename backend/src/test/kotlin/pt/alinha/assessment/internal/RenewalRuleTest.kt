package pt.alinha.assessment.internal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** "12 months" is one rule: this constant and the calendar's `RENEWAL_MONTHS` must say the same. */
class RenewalRuleTest {
    private fun calendar(): Path? = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
        .map { it.resolve("frontend/packages/plugin-sdk/src/calendar.ts") }
        .firstOrNull(Files::exists)

    @Test
    fun `the renewal period is the calendar's`() {
        val file = calendar()
        assumeTrue(file != null, "built outside the main repo")
        val months = Regex("""export const RENEWAL_MONTHS = (\d+)""").find(Files.readString(file!!))?.groupValues?.get(1)
        assertThat(months?.toLong()).isEqualTo(RENEWAL_MONTHS)
    }
}

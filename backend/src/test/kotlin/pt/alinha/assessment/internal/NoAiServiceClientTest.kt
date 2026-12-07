package pt.alinha.assessment.internal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** RNF11: only the core's AI Gateway talks to the AI Service. The plugin has no HTTP client and no URL for it. */
class NoAiServiceClientTest {
    private val forbidden = listOf(
        "RestClient", "WebClient", "RestTemplate", "java.net.http", "HttpURLConnection", "/v1/drafts", "ai-service",
    )

    @Test
    fun `the plugin has no HTTP client and no AI Service address`() {
        val root = Path.of("src/main/kotlin")
        assertThat(root).isDirectory()
        val offending = Files.walk(root).use { files ->
            files.filter { it.toString().endsWith(".kt") }.toList().flatMap { file ->
                val text = Files.readString(file)
                forbidden.filter { it in text }.map { "$file: $it" }
            }
        }
        assertThat(offending).isEmpty()
    }
}

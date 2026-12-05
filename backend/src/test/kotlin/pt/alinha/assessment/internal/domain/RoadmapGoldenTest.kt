package pt.alinha.assessment.internal.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.fail
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.context.ApplicationEventPublisher
import org.springframework.transaction.support.TransactionOperations
import pt.alinha.core.compliance.CatalogueRegistry
import pt.alinha.core.compliance.Evaluation
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import tools.jackson.module.kotlin.readValue
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Golden tests (assessment#6): a stored evaluation of the published catalogue gives exactly the stored roadmap, in
 * the same order (RNF05). The evaluations are the core's own golden results and the catalogue is the main repo's,
 * both read from the checkout this plugin is built in. On a mismatch the actual roadmap is written to
 * build/golden-actual-<name>.txt: review it and, when the change is intended, copy it over the stored one (and bump
 * RoadmapRules.VERSION once main has the old one).
 */
class RoadmapGoldenTest {
    // Tests run from the plugin's backend folder, four levels below the main repo's root.
    private val root = Path.of("../../../..")
    private val mapper = JsonMapper.builder().addModule(kotlinModule()).build()
    private val catalogues = CatalogueRegistry(
        root.resolve("frameworks").toString(), ApplicationEventPublisher {}, TransactionOperations.withoutTransaction(),
    ).apply { onStartup() }

    @ParameterizedTest
    @ValueSource(strings = ["nis2-qnrcs-v1-rui", "nis2-qnrcs-v1-basic-gap"])
    fun `a stored evaluation gives the stored roadmap`(name: String) {
        val evaluation: Evaluation = mapper.readValue(
            root.resolve("backend/core/src/test/resources/compliance/golden/$name.result.json").readText(),
        )
        val catalogue = checkNotNull(catalogues.get(evaluation.framework, evaluation.catalogueVersion))

        val actions = RoadmapRules.plan(catalogue, evaluation, Instant.parse("2026-11-26T10:00:00Z"))

        assertThat(actions).isNotEmpty
        val actual = actions.joinToString("") { "${it.controlId} ${it.priority} ${it.owner} ${it.dueOn}\n" }
        val expected = javaClass.getResource("/golden/$name.roadmap.txt")?.readText()
        if (expected != actual) {
            val file = Path.of("build/golden-actual-$name.txt")
            file.parent.createDirectories()
            file.writeText(actual)
            fail("Roadmap differs from golden/$name.roadmap.txt; actual written to ${file.toAbsolutePath()}")
        }
    }
}

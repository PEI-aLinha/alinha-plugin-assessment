package pt.alinha.assessment.internal.domain

import pt.alinha.core.compliance.Catalogue
import pt.alinha.core.compliance.Control
import pt.alinha.core.compliance.Level
import pt.alinha.core.compliance.Question

/**
 * The questions of one assessment: the catalogue's controls up to [maxLevel] (a level id of the catalogue's own scale,
 * compared by position), in catalogue order. A null [maxLevel] means every level (legacy non-NIS2 assessments, which
 * stored an enum placeholder instead of a level id).
 */
class Questionnaire(
    val catalogue: Catalogue,
    val maxLevel: String?,
) {
    private val maxIndex = maxLevel?.let { level ->
        catalogue.levelIndex(level).also {
            require(it >= 0) { "Level '$level' is not in the scale of ${catalogue.framework} v${catalogue.version}" }
        }
    } ?: catalogue.levels.lastIndex

    val controls: List<Control> = catalogue.controls.also { controls ->
        val offScale = controls.filter { catalogue.levelIndex(it.level) < 0 }.map { it.id }
        require(offScale.isEmpty()) { "Controls $offScale have a level outside the scale of ${catalogue.framework}" }
    }.filter { catalogue.levelIndex(it.level) <= maxIndex }

    /** The [maxLevel] with its label. */
    val maxScaleLevel: Level = catalogue.levels[maxIndex]

    private val questionsById: Map<String, Question> = controls.flatMap { it.questions }.associateBy { it.id }

    val questionCount: Int = controls.sumOf { it.questions.size }

    /** Null when the question is not part of this questionnaire (above [maxLevel], or not in the catalogue). */
    fun question(id: String): Question? = questionsById[id]
}
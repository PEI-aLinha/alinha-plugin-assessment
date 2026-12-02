package pt.alinha.assessment.internal

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.ResultRepository
import pt.alinha.core.compliance.Evaluation
import pt.alinha.core.compliance.EvaluationResults
import tools.jackson.databind.json.JsonMapper

/**
 * The core's [EvaluationResults] (assessment#27, alinha#235): the whole evaluation most recently computed among the
 * evaluated or validated assessments of a framework, for the current tenant only (the repositories filter by
 * TenantContext). A result stored before the whole evaluation was kept is not served: null, as when there is none.
 */
@Component
class AssessmentEvaluationResults(
    private val assessments: AssessmentRepository,
    private val results: ResultRepository,
    private val json: JsonMapper,
) : EvaluationResults {

    @Transactional(readOnly = true)
    override fun latest(framework: String): Evaluation? {
        val evaluated = assessments.findAllByFrameworkAndStatusIn(framework, EVALUATED)
        if (evaluated.isEmpty()) return null
        val result = results.findFirstByAssessmentIdInOrderByEvaluatedAtDescIdDesc(evaluated.map { it.id }) ?: return null
        return result.evaluation?.let { json.readValue(it, Evaluation::class.java) }
    }

    private companion object {
        val EVALUATED = listOf(AssessmentStatus.EVALUATED, AssessmentStatus.VALIDATED)
    }
}

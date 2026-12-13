package pt.alinha.assessment.internal

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.ResultRepository
import pt.alinha.core.compliance.Evaluation
import pt.alinha.core.compliance.EvaluationResults
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/**
 * The core's [EvaluationResults] (assessment#27, alinha#235): the whole evaluation most recently computed among the
 * evaluated or validated assessments of a framework, for the current tenant only (the repositories filter by
 * TenantContext). A result stored before the whole evaluation was kept, or one that can no longer be read, is not
 * served: null, as when there is none.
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
        return result.evaluation?.let { read(it, result.assessmentId) }
    }

    @Transactional(readOnly = true)
    override fun of(framework: String, assessmentId: UUID): Evaluation? {
        // Through the tenant-filtered query, so another organization's assessment id is simply not found.
        if (assessments.findAllByFrameworkAndStatusIn(framework, EVALUATED).none { it.id == assessmentId }) return null
        val result = results.findFirstByAssessmentIdInOrderByEvaluatedAtDescIdDesc(listOf(assessmentId)) ?: return null
        return result.evaluation?.let { read(it, assessmentId) }
    }

    /** Null when the stored JSON no longer matches [Evaluation], so a consumer never fails on an old row. */
    private fun read(stored: String, assessmentId: UUID): Evaluation? = try {
        json.readValue(stored, Evaluation::class.java)
    } catch (e: JacksonException) {
        log.error("The stored evaluation of assessment {} cannot be read", assessmentId, e)
        null
    }

    private companion object {
        val log = LoggerFactory.getLogger(AssessmentEvaluationResults::class.java)
        val EVALUATED = listOf(AssessmentStatus.EVALUATED, AssessmentStatus.VALIDATED)
    }
}

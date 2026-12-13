package pt.alinha.assessment.internal

import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import pt.alinha.assessment.events.AssessmentEvaluated
import pt.alinha.assessment.events.AssessmentSubmitted
import pt.alinha.assessment.events.RoadmapValidated
import pt.alinha.assessment.internal.domain.AssessmentStatus
import pt.alinha.assessment.internal.domain.Questionnaire
import pt.alinha.assessment.internal.domain.ScopeRules
import pt.alinha.assessment.internal.persistence.AnswerEntity
import pt.alinha.assessment.internal.persistence.AnswerRepository
import pt.alinha.assessment.internal.persistence.AssessmentEntity
import pt.alinha.assessment.internal.persistence.AssessmentRepository
import pt.alinha.assessment.internal.persistence.ControlStateRepository
import pt.alinha.assessment.internal.persistence.StoredEvidence
import pt.alinha.assessment.internal.persistence.ResultEntity
import pt.alinha.assessment.internal.persistence.ResultRepository
import pt.alinha.assessment.internal.persistence.StoredControl
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.compliance.Answer
import pt.alinha.core.compliance.ApplicabilityQuery
import pt.alinha.core.compliance.CatalogueRegistry
import pt.alinha.core.compliance.ComplianceEngine
import pt.alinha.core.compliance.ControlStatus
import pt.alinha.core.compliance.Evaluation
import pt.alinha.core.compliance.GapReason
import pt.alinha.core.compliance.IncompleteAnswersException
import pt.alinha.core.tenant.CorrelationContext
import pt.alinha.core.tenant.TenantContext
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val ENTITY_TYPE = "assessment"

/** ADR 0003: at most 100 items per page. */
private const val MAX_PAGE_SIZE = 100

/** PostgreSQL keeps microseconds: a response must show the same instant a later read returns. */
private fun now(): Instant = Instant.now().truncatedTo(ChronoUnit.MICROS)

/** Same pattern as the core's CatalogueLoader and the contract's StartAssessmentRequest.framework. */
private val FRAMEWORK_ID = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")

/**
 * Assessments of the current organization (assessment#2). Every query goes through the repositories, so it only
 * sees the current tenant; every write is audited in the same transaction (RNF04).
 */
@Service
class AssessmentService(
    private val assessments: AssessmentRepository,
    private val answers: AnswerRepository,
    private val catalogues: CatalogueRegistry,
    private val applicability: ApplicabilityQuery,
    private val audit: AuditTrail,
    private val json: JsonMapper,
    private val results: ResultRepository,
    private val engine: ComplianceEngine,
    private val tenants: TenantContext,
    private val correlation: CorrelationContext,
    private val events: ApplicationEventPublisher,
    private val roadmaps: RoadmapService,
    private val currentEvidence: CurrentEvidence,
    private val controlStates: ControlStateRepository,
    private val renewals: RenewalTasks,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(AssessmentService::class.java)

    /** Reads the winner of a concurrent start: the current transaction is already broken by then. */
    private val freshRead = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        isReadOnly = true
    }

    /**
     * Starts a draft assessment of [framework] on its newest catalogue, cut to the scope the organization answered in
     * the organization plugin (with the official CNCS qualification when registered). That applicability result is
     * stored with the assessment; the audit entry has the outcome only (no company figures).
     */
    @Transactional
    fun start(framework: String): AssessmentDetail {
        if (!FRAMEWORK_ID.matches(framework)) throw InvalidFrameworkException(framework)
        val scope = applicability.current() ?: throw ScopeNotAnsweredException()
        val resolved = ScopeRules.resolve(framework, scope)
        val catalogue = catalogues.latest(framework) ?: throw CatalogueNotFoundException(framework)
        openAssessment(framework)?.let { throw AssessmentAlreadyOpenException(it) }
        val maxLevel = resolved.maxLevel ?: catalogue.levels.last().id
        if (catalogue.levelIndex(maxLevel) < 0) {
            log.error(
                "Resolved ceiling level '{}' is not in the scale of framework '{}' v{}: valid scale levels are {}",
                maxLevel, framework, catalogue.version, catalogue.levels.map { it.id },
            )
            error("Level '$maxLevel' is not in the scale of $framework v${catalogue.version}")
        }

        val scopeJson = (json.valueToTree(scope) as ObjectNode).put("kind", "result.v1")
        val entity = AssessmentEntity(
            id = UUID.randomUUID(),
            framework = framework,
            catalogueVersion = catalogue.version,
            maxLevel = maxLevel,
            nis2Classification = resolved.nis2Classification,
            nis2ClassificationOfficial = resolved.nis2ClassificationOfficial,
            rulesVersion = resolved.rulesVersion,
            scopeInput = json.writeValueAsString(scopeJson),
            createdAt = now(),
        )
        val saved = try {
            assessments.saveAndFlush(entity)
        } catch (e: DataIntegrityViolationException) {
            // Another start of the same framework committed first (assessment_open_uq).
            val winner = freshRead.execute { openAssessment(framework) } ?: throw e
            throw AssessmentAlreadyOpenException(winner)
        }

        audit.record(
            "assessment.started", ENTITY_TYPE, saved.id.toString(),
            mapOf(
                "framework" to framework,
                "catalogueVersion" to catalogue.version,
                "maxLevel" to maxLevel,
                "nis2Classification" to resolved.nis2Classification.name,
                "nis2ClassificationOfficial" to resolved.nis2ClassificationOfficial,
                "rulesVersion" to resolved.rulesVersion,
            ),
        )
        return toDetail(saved)
    }

    /** The assessment with its questions and the answers saved so far. */
    @Transactional(readOnly = true)
    fun detail(id: UUID): AssessmentDetail =
        toDetail(assessments.findOneById(id) ?: throw AssessmentNotFoundException())

    /** The assessment as the list shows it. */
    @Transactional(readOnly = true)
    fun summary(id: UUID): AssessmentSummary {
        val assessment = assessments.findOneById(id) ?: throw AssessmentNotFoundException()
        return toSummary(assessment, progress(answers.findAllByAssessmentId(id).map { it.questionId }, questionnaire(assessment)))
    }

    /** The questions of [assessment], rebuilt from its pinned catalogue version (never copied to the database). */
    internal fun questionnaire(assessment: AssessmentEntity): Questionnaire {
        val catalogue = catalogues.get(assessment.framework, assessment.catalogueVersion)
            ?: error(
                "Catalogue ${assessment.framework} v${assessment.catalogueVersion} is missing: " +
                    "a published version must never be removed (RNF18)",
            )
        return Questionnaire(catalogue, assessment.maxLevel)
    }

    /** The organization's assessments, the most recently worked on first, so the user can resume where they stopped. */
    @Transactional(readOnly = true)
    fun list(page: Int, pageSize: Int): AssessmentPage {
        if (page < 0) throw InvalidPageException("page")
        if (pageSize !in 1..MAX_PAGE_SIZE) throw InvalidPageException("pageSize")
        val request = PageRequest.of(page, pageSize, Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.asc("id")))
        val result = assessments.findAllBy(request)
        // One query for the answers of the whole page, and one questionnaire per catalogue version and level.
        val answered = answers.findAllByAssessmentIdIn(result.content.map { it.id }).groupBy({ it.assessmentId }, { it.questionId })
        val questionnaires = mutableMapOf<Triple<String, Int, String?>, Questionnaire>()
        val items = result.content.map { assessment ->
            val questionnaire = questionnaires.getOrPut(
                Triple(assessment.framework, assessment.catalogueVersion, assessment.maxLevel),
            ) { questionnaire(assessment) }
            toSummary(assessment, progress(answered[assessment.id].orEmpty(), questionnaire))
        }
        return AssessmentPage(items, request.pageNumber, request.pageSize, result.totalElements)
    }

    /**
     * Freezes the answers and has the Compliance Engine compute the results (assessment#5, FR10): draft -> submitted
     * -> evaluated in this one transaction, each step audited (RNF04) and published as an event. The remediation
     * roadmap is planned in the same transaction (assessment#6). The row lock makes a concurrent answer or second
     * submit wait, and then fail on the status.
     */
    @Transactional
    fun submit(id: UUID): AssessmentSummary {
        val assessment = assessments.findForUpdateById(id) ?: throw AssessmentNotFoundException()
        if (!assessment.status.acceptsAnswers) throw AssessmentNotEditableException(assessment.status)
        val questionnaire = questionnaire(assessment)
        val saved = answers.findAllByAssessmentId(id).associate { it.questionId to it.value }
        val targetLevel = assessment.maxLevel ?: questionnaire.maxScaleLevel.id
        // assessment#70: the providers' latest results count too, and are kept with the result they produced.
        val used = currentEvidence.of(questionnaire.controls.map { it.id })
        val evaluation = try {
            engine.evaluate(questionnaire.catalogue, targetLevel, saved, used.map { it.forEngine() })
        } catch (e: IncompleteAnswersException) {
            throw AssessmentIncompleteException(e.unanswered)
        }

        val now = now()
        val tenant = tenants.current()
        val progress = progress(saved.keys, questionnaire)
        assessment.moveTo(AssessmentStatus.SUBMITTED, now)
        audit.record(
            "assessment.submitted", ENTITY_TYPE, id.toString(),
            mapOf("answered" to progress.answered, "questions" to progress.total),
        )
        events.publishEvent(AssessmentSubmitted(tenant, correlation.current(), id, now))

        results.save(
            ResultEntity(
                id = UUID.randomUUID(),
                assessmentId = id,
                engineVersion = evaluation.engineVersion,
                currentLevel = evaluation.currentLevel,
                targetLevel = evaluation.targetLevel,
                coverage = evaluation.coverage,
                controls = json.writeValueAsString(
                    evaluation.controls.map { StoredControl(it.controlId, it.level, it.status.name) },
                ),
                evaluatedAt = now,
                evaluation = json.writeValueAsString(evaluation),
                evidence = json.writeValueAsString(used),
            ),
        )
        assessment.moveTo(AssessmentStatus.EVALUATED, now)
        audit.record(
            "assessment.evaluated", ENTITY_TYPE, id.toString(),
            // No levels or coverage: the Designated Officer reads this history before the consultant validates the
            // results (assessment#8). They are stored in the results table.
            mapOf("engineVersion" to evaluation.engineVersion),
        )
        roadmaps.plan(id, questionnaire.catalogue, evaluation, now)
        events.publishEvent(
            AssessmentEvaluated(
                tenant, correlation.current(), id, assessment.framework, assessment.catalogueVersion, now,
                coverage = evaluation.coverage,
                openGaps = evaluation.gaps.size,
                engineVersion = evaluation.engineVersion,
                evaluatedControls = evaluation.controls.size,
            ),
        )
        return toSummary(assessment, progress)
    }

    /**
     * The consultant validates the results and the roadmap (assessment#8, FR11/FR14): evaluated -> validated, once.
     * Audited with the consultant as actor and the roadmap id only (RNF04), and published as [RoadmapValidated] so the
     * client is told. [validatedBy] is the token's subject, the same id the audit trail records. The row lock makes a
     * second, concurrent validation wait and then fail on the status. The optional [note] to the client is trimmed
     * (blank = none) and stored with the roadmap; audit and event say only whether there is one.
     */
    @Transactional
    fun validate(id: UUID, validatedBy: String, note: String? = null): AssessmentSummary {
        val text = note?.trim()?.ifEmpty { null }
        if (text != null && text.length > VALIDATION_NOTE_MAX) throw InvalidValidationNoteException()
        val assessment = assessments.findForUpdateById(id) ?: throw AssessmentNotFoundException()
        if (assessment.status != AssessmentStatus.EVALUATED) throw AssessmentNotValidatableException(assessment.status)
        val roadmap = roadmaps.plannedFor(id) ?: throw RoadmapNotPlannedException()

        val now = now()
        assessment.moveTo(AssessmentStatus.VALIDATED, now)
        roadmap.validationNote = text
        audit.record(
            "assessment.validate", ENTITY_TYPE, id.toString(),
            mapOf("roadmapId" to roadmap.id.toString(), "hasNote" to (text != null)),
        )
        events.publishEvent(
            RoadmapValidated(tenants.current(), correlation.current(), id, roadmap.id, validatedBy, now, hasNote = text != null),
        )
        val questionnaire = questionnaire(assessment)
        renewals.schedule(assessment.framework, questionnaire.catalogue.title, now)
        return toSummary(assessment, progress(answers.findAllByAssessmentId(id).map { it.questionId }, questionnaire))
    }

    /**
     * The stored results, with the control titles from the assessment's pinned catalogue version. A stored control
     * that is not in the questionnaire keeps its id as the title, rather than failing the whole page.
     *
     * Who reviews them ([reviewer], the consultant) reads them as soon as they exist; the client's people only once
     * they are validated (assessment#8): enforced here, not only in the UI.
     */
    @Transactional(readOnly = true)
    fun results(id: UUID, reviewer: Boolean): AssessmentResults {
        val assessment = assessments.findOneById(id) ?: throw AssessmentNotFoundException()
        val result = results.findOneByAssessmentId(id) ?: throw ResultsNotAvailableException()
        if (!reviewer && assessment.status != AssessmentStatus.VALIDATED) throw ResultsUnderReviewException()
        val questionnaire = questionnaire(assessment)
        val titles = questionnaire.controls.associate { it.id to it.title }
        // Results stored before the whole evaluation or the evidence were kept have no reasons and no providers.
        val reasons = result.evaluation?.let { json.readValue(it, Evaluation::class.java) }
            ?.controls?.associate { it.controlId to it.reason }.orEmpty()
        val used = result.evidence?.let { json.readValue(it, Array<StoredEvidence>::class.java).toList() }.orEmpty()
        val controls = json.readValue(result.controls, Array<StoredControl>::class.java).map {
            val reason = reasons[it.controlId]
            ControlResult(
                controlId = it.controlId,
                title = titles[it.controlId] ?: it.controlId,
                level = it.level,
                status = ControlStatus.valueOf(it.status),
                reason = reason?.wire(),
                evidenceProviders = if (reason == GapReason.EVIDENCE_FAILED) used.failingProviders(it.controlId) else emptyList(),
            )
        }
        return AssessmentResults(
            assessmentId = id,
            evaluatedAt = result.evaluatedAt,
            engineVersion = result.engineVersion,
            currentLevel = result.currentLevel,
            targetLevel = result.targetLevel,
            coverage = result.coverage,
            controls = controls,
            liveState = liveState(id, questionnaire, controls),
        )
    }

    /** The controls whose state today differs from the stored result, in catalogue order. */
    private fun liveState(id: UUID, questionnaire: Questionnaire, stored: List<ControlResult>): LiveStateView {
        val states = controlStates.findAllByAssessmentId(id).associateBy { it.controlId }
        val results = stored.associateBy { it.controlId }
        val differing = questionnaire.controls.mapNotNull { control ->
            val state = states[control.id] ?: return@mapNotNull null
            val result = results[control.id] ?: return@mapNotNull null
            if (state.status == result.status && state.reason?.wire() == result.reason) return@mapNotNull null
            LiveControlState(
                controlId = control.id,
                title = control.title,
                status = state.status,
                reason = state.reason?.wire(),
                evidenceProviders = json.readValue(state.providers, Array<String>::class.java).toList(),
                changedAt = state.changedAt,
            )
        }
        return LiveStateView(differing)
    }

    private fun toSummary(assessment: AssessmentEntity, progress: ProgressView) = AssessmentSummary(
        id = assessment.id,
        framework = assessment.framework,
        catalogueVersion = assessment.catalogueVersion,
        status = assessment.status.apiValue(),
        progress = progress,
        createdAt = assessment.createdAt,
        updatedAt = assessment.updatedAt,
    )

    /**
     * Saves one answer (autosave). Sending the value already saved changes nothing and writes no audit entry; every
     * real change is audited with the previous and the new value (RNF04). With [seenVersion] (the version the client
     * last saw, 0 for none) a save over a different answer that changed since is refused with
     * [AnswerChangedException] (as#38); null skips the check (older clients).
     */
    @Transactional
    fun saveAnswer(
        id: UUID,
        questionId: String,
        answer: Answer,
        seenVersion: Int?,
        /** Who saves it: the token's `sub`, kept with the answer (as#4). */
        answeredBy: String,
        /** Runs once the row lock is held, before anything is read or written: a caller's last authorization check. */
        whileLocked: () -> Unit = {},
    ): SavedAnswer {
        // The row lock makes answers (and, later, the submit) of one assessment run one at a time.
        val assessment = assessments.findForUpdateById(id) ?: throw AssessmentNotFoundException()
        whileLocked()
        if (!assessment.status.acceptsAnswers) throw AssessmentNotEditableException(assessment.status)
        val questionnaire = questionnaire(assessment)
        val question = questionnaire.question(questionId) ?: throw QuestionNotInAssessmentException(questionId)
        if (answer !in question.answers) throw AnswerNotOfferedException(questionId, answer)

        val now = now()
        val existing = answers.findOneByAssessmentIdAndQuestionId(id, questionId)
        if (existing != null && seenVersion != null && seenVersion != existing.version && existing.value != answer) {
            throw AnswerChangedException(questionId, existing.value, existing.answeredAt, existing.version)
        }
        val current = if (existing == null) {
            answers.save(AnswerEntity(UUID.randomUUID(), id, questionId, answer, now, answeredBy))
                .also { changed(assessment, questionId, previous = null, answer, now) }
        } else {
            existing.change(answer, now, answeredBy)?.let { previous -> changed(assessment, questionId, previous, answer, now) }
            existing
        }
        val progress = progress(answers.findAllByAssessmentId(id).map { it.questionId }, questionnaire)
        return SavedAnswer(questionId, current.value, current.answeredAt, current.version, progress)
    }

    /** Audit details hold the question id and status codes only, never free text (AuditTrail rule). */
    private fun changed(assessment: AssessmentEntity, questionId: String, previous: Answer?, answer: Answer, now: Instant) {
        assessment.touch(now)
        audit.record(
            "assessment.answer.saved", ENTITY_TYPE, assessment.id.toString(),
            mapOf("questionId" to questionId, "from" to previous?.name, "to" to answer.name),
        )
    }

    /** Only answers to questions of this questionnaire count. */
    private fun progress(answeredQuestionIds: Collection<String>, questionnaire: Questionnaire) =
        ProgressView(answeredQuestionIds.count { questionnaire.question(it) != null }, questionnaire.questionCount)

    private fun openAssessment(framework: String): UUID? =
        assessments.findFirstByFrameworkAndStatusNot(framework, AssessmentStatus.VALIDATED)?.id

    private fun toDetail(assessment: AssessmentEntity): AssessmentDetail {
        val questionnaire = questionnaire(assessment)
        val saved = answers.findAllByAssessmentId(assessment.id).associateBy { it.questionId }
        // Only this questionnaire's controls: evidence for a control of another catalogue version is not shown (as#10).
        val evidenceByControl = currentEvidence.rows(questionnaire.controls.map { it.id }).groupBy { it.controlId }
        val controls = questionnaire.controls.map { control ->
            ControlView(
                id = control.id,
                title = control.title,
                level = control.level,
                scaleLevel = LevelView(
                    questionnaire.catalogue.levels[questionnaire.catalogue.levelIndex(control.level)],
                ),
                technical = control.technical,
                questions = control.questions.map { question ->
                    question.toView(saved[question.id], evidenceByControl[control.id], suggest = assessment.status.acceptsAnswers)
                },
            )
        }
        return AssessmentDetail(
            id = assessment.id,
            framework = assessment.framework,
            catalogueVersion = assessment.catalogueVersion,
            catalogueTitle = questionnaire.catalogue.title,
            status = assessment.status.apiValue(),
            nis2Classification = assessment.nis2Classification.apiValue(),
            nis2ClassificationOfficial = assessment.nis2ClassificationOfficial,
            maxLevel = questionnaire.maxScaleLevel.id,
            maxScaleLevel = LevelView(questionnaire.maxScaleLevel),
            rulesVersion = assessment.rulesVersion,
            progress = progress(saved.keys, questionnaire),
            createdAt = assessment.createdAt,
            updatedAt = assessment.updatedAt,
            controls = controls,
        )
    }
}

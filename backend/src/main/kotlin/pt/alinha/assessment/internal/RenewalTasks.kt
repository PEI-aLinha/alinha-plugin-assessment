package pt.alinha.assessment.internal

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import pt.alinha.core.tenant.TenantMember
import pt.alinha.core.tenant.TenantMembership
import pt.alinha.organization.api.TaskApi
import pt.alinha.organization.api.TaskAssignment
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Task type of the yearly renewal of a framework's assessment: prefixed with this plugin, as [TaskAssignment.type] asks. */
internal const val RENEWAL_TASK_TYPE = "assessment-renewal"
private const val RENEWAL_TASK_LABEL = "Renovação da avaliação"
private const val MAX_TITLE = 200

/**
 * Months after a validation when the assessment should be redone. The same rule as `RENEWAL_MONTHS` and `renewalDate`
 * in `frontend/packages/plugin-sdk/src/calendar.ts` (the calendar); `RenewalRuleTest` fails when they drift apart.
 */
internal const val RENEWAL_MONTHS = 12L

/** The day an assessment validated at [validatedAt] is due again: the last day of a shorter month. */
internal fun renewalDate(validatedAt: Instant): LocalDate =
    validatedAt.atZone(ZoneOffset.UTC).toLocalDate().plusMonths(RENEWAL_MONTHS)

/**
 * The validated assessment's yearly renewal as a task of the organization plugin (TaskApi), so the task list, the
 * calendar and the deadline reminders (notifications) treat it like any task. One task per framework, keyed by the
 * framework id: validating the framework again moves the same task to the new date (and reopens it if it was done),
 * so the newer validation supersedes the earlier one, and delivering the same validation twice changes nothing.
 * Joins the validation's transaction. Without a Designated Officer there is nobody to give it to.
 */
@Service
class RenewalTasks(
    private val tasks: TaskApi,
    private val members: TenantMembership,
) {
    private val log = LoggerFactory.getLogger(RenewalTasks::class.java)

    fun schedule(framework: String, frameworkTitle: String, validatedAt: Instant) {
        val responsible = responsible() ?: return
        tasks.assign(
            TaskAssignment(
                type = RENEWAL_TASK_TYPE,
                typeLabel = RENEWAL_TASK_LABEL,
                reference = framework,
                title = "Refazer a avaliação $frameworkTitle".take(MAX_TITLE),
                assigneeId = responsible.subject,
                dueDate = renewalDate(validatedAt),
                link = "assessment",
            ),
        )
    }

    /** A members lookup that fails (identity provider down) must not undo the validation. */
    private fun responsible(): TenantMember? = try {
        members.members().firstOrNull { it.role == "responsible" }
    } catch (e: RuntimeException) {
        log.error("could not schedule the renewal task: members unavailable", e)
        null
    }
}

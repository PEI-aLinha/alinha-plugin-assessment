package pt.alinha.assessment.internal

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import pt.alinha.assessment.internal.domain.ActionOwner
import pt.alinha.core.aigateway.AssistantCaller
import pt.alinha.core.aigateway.AssistantEntity
import pt.alinha.core.aigateway.AssistantFact
import pt.alinha.core.aigateway.AssistantParamSpec
import pt.alinha.core.aigateway.AssistantParamType
import pt.alinha.core.aigateway.AssistantPermissionSpec
import pt.alinha.core.aigateway.AssistantTool
import pt.alinha.core.aigateway.AssistantToolResult
import pt.alinha.core.aigateway.AssistantToolSpec
import pt.alinha.core.tenant.TenantMember
import pt.alinha.core.tenant.TenantMembership

/** The entity type the roadmap action cards name their action by. */
internal const val ROADMAP_ACTION_ENTITY = "roadmap_action"

private const val MAX_ACTIONS = 20
private const val FRAMEWORK_LENGTH = 100
private val ROADMAP_READ_PERMISSION = AssistantPermissionSpec("roadmap", "read")
private val ROADMAP_EDIT_PERMISSION = AssistantPermissionSpec("roadmap", "edit")
private val ROADMAP_ASSIGN_PERMISSION = AssistantPermissionSpec("roadmap", "assign")
private val ASSIGNEE_ROLES = setOf("responsible", "analyst")
private val STATUS_LABELS = mapOf("todo" to "por fazer", "in-progress" to "em curso", "done" to "concluída")

/** The first word of the name, never the e-mail; null when the account has no usable name. */
private fun firstNameOf(name: String?): String? =
    name?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() && '@' !in it }

/** [base], numbered when another record of the same list already has it, so a card can name a record by its label. */
private fun unique(seen: MutableMap<String, Int>, base: String): String {
    val count = seen.merge(base, 1, Int::plus)!!
    return if (count == 1) base else "$base $count"
}

/**
 * The actions of the current roadmap, as `GET /api/assessment/roadmap` shows them to this caller (`roadmap:read`): the
 * client's people only once the consultant validated the roadmap, whoever edits it also before (RNF12). Per action its
 * title, state, who does it (role), due date and assignee by first name only (RNF13). Named as `roadmap_action`
 * entities, which is what `assign-roadmap-action`, `update-roadmap-progress` and `remind-roadmap-action` may refer to.
 */
@Component
internal class ListRoadmapActionsTool(
    private val reader: AssessmentAssistantReader,
    private val roadmaps: RoadmapReader,
    private val members: TenantMembership,
) : AssistantTool {
    private val log = LoggerFactory.getLogger(javaClass)

    override val spec = AssistantToolSpec(
        name = "list_roadmap_actions",
        label = "Ações do roteiro",
        description = "Lists the actions of the roadmap, up to $MAX_ACTIONS: title, state, role, due date and who has " +
            "them (first name). Use it before proposing to assign an action, change its state or remind its assignee.",
        permission = ROADMAP_READ_PERMISSION,
        params = listOf(
            AssistantParamSpec(
                "framework", AssistantParamType.STRING, maxLength = FRAMEWORK_LENGTH,
                description = "Catalogue id of the framework, e.g. nis2-qnrcs; the default roadmap when absent.",
            ),
        ),
        progress = "A ver as ações do roteiro…",
    )

    @Transactional(readOnly = true)
    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.can("roadmap", "read") || !reader.isCurrentTenant(caller)) return null
        val reviewer = caller.can(ROADMAP_EDIT_PERMISSION.resource, ROADMAP_EDIT_PERMISSION.action)
        val roadmap = roadmaps.visibleTo(reviewer, args["framework"] as String?) ?: return null
        if (roadmap.actions.isEmpty()) return null
        val names = nameOfEach()
        val seen = HashMap<String, Int>()
        val shown = roadmap.actions.sortedBy { it.rank }.take(MAX_ACTIONS)
        val entities = shown.map { AssistantEntity(ROADMAP_ACTION_ENTITY, it.id.toString(), unique(seen, shortLabel(it.title))) }
        val summary = AssistantFact(
            "Roteiro — ${roadmap.framework}",
            "${if (roadmap.validated) "validado" else "por validar"}; ${roadmap.actions.size} ações; a mostrar ${shown.size}",
        )
        val facts = shown.zip(entities).map { (action, entity) ->
            val owner = if (action.owner == ActionOwner.TECHNICAL.name.lowercase()) "responsável técnico" else "responsável da organização"
            val assignee = action.assigneeId?.let { names[it] ?: "alguém da equipa" } ?: "ninguém"
            AssistantFact(
                entity.label,
                "estado: ${STATUS_LABELS[action.status] ?: action.status}; a cargo de: $owner; " +
                    "prazo: ${action.dueOn ?: "sem prazo"}; atribuída a: $assignee; id=${action.id}",
            )
        }
        return AssistantToolResult(listOf(summary) + facts, entities)
    }

    /** First name by account id; the team that cannot be read gives nobody, never a failure. */
    private fun nameOfEach(): Map<String, String> =
        runCatching { members.members() }
            .onFailure { log.warn("Roadmap assignees not named: {}", it.javaClass.simpleName) }
            .getOrNull().orEmpty()
            .mapNotNull { member -> firstNameOf(member.name)?.let { member.subject to it } }
            .toMap()
}

/**
 * The people of the organization an action can be given to (`assign-roadmap-action`): who `PUT
 * .../actions/{id}/assignment` accepts, its Designated Officer and analysts, by first name and role only (RNF13). For
 * who may assign (`roadmap:assign`, the consultant), who has not `assessment:delegate`.
 */
@Component
internal class ListRoadmapAssigneesTool(
    private val reader: AssessmentAssistantReader,
    private val members: TenantMembership,
) : AssistantTool {
    private val log = LoggerFactory.getLogger(javaClass)

    override val spec = AssistantToolSpec(
        name = "list_roadmap_assignees",
        label = "Pessoas para atribuir ações",
        description = "Lists the people of the organization a roadmap action can be given to (first name and role only). " +
            "Use it before proposing to assign an action.",
        permission = ROADMAP_ASSIGN_PERMISSION,
        progress = "A ver as pessoas da organização…",
    )

    override fun call(caller: AssistantCaller, args: Map<String, Any?>): AssistantToolResult? {
        if (!caller.can(ROADMAP_ASSIGN_PERMISSION.resource, ROADMAP_ASSIGN_PERMISSION.action) || !reader.isCurrentTenant(caller)) return null
        val people = runCatching { members.members() }
            .onFailure { log.warn("Roadmap assignees not listed: {}", it.javaClass.simpleName) }
            .getOrNull().orEmpty().filter { it.role in ASSIGNEE_ROLES }
        if (people.isEmpty()) return null
        val seen = HashMap<String, Int>()
        val entities = people.map { AssistantEntity(ANALYST_ENTITY, it.subject, unique(seen, labelOf(it))) }
        val facts = listOf(AssistantFact("Pessoas", entities.size.toString())) +
            entities.zip(people).map { (entity, member) -> AssistantFact(entity.label, "${roleLabel(member.role)}; id=${member.subject}") }
        return AssistantToolResult(facts, entities)
    }

    private fun roleLabel(role: String) = if (role == "responsible") "responsável" else "analista"

    private fun labelOf(member: TenantMember): String =
        firstNameOf(member.name)?.let { "$it (${roleLabel(member.role)})" } ?: roleLabel(member.role).replaceFirstChar { it.uppercase() }
}

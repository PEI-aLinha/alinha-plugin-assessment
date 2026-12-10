package pt.alinha.assessment.internal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestMapping
import pt.alinha.assessment.AssessmentPlugin
import pt.alinha.assessment.internal.web.AssessmentController
import pt.alinha.core.access.RequiresPermission
import pt.alinha.core.aigateway.AssistantActionKind
import pt.alinha.core.aigateway.AssistantParamType
import java.lang.reflect.Method

/** The assistant's proposals for assessments (ADR 0019): the specs must describe the endpoints they call, exactly. */
class AssessmentAssistantActionsTest {
    private val specs = AssessmentAssistantActions().actions()

    /** The `/api` prefix is the shell's: a spec's path is relative to it. */
    private data class Endpoint(val method: Method, val verb: String, val path: String, val permission: String)

    private val endpoints: List<Endpoint> = AssessmentController::class.java.methods.mapNotNull { method ->
        val required = method.getAnnotation(RequiresPermission::class.java) ?: return@mapNotNull null
        val base = AssessmentController::class.java.getAnnotation(RequestMapping::class.java).value.single().removePrefix("/api")
        val (verb, path) = listOf(
            method.getAnnotation(GetMapping::class.java)?.let { "GET" to it.value.single() },
            method.getAnnotation(PostMapping::class.java)?.let { "POST" to it.value.single() },
            method.getAnnotation(PutMapping::class.java)?.let { "PUT" to it.value.single() },
            method.getAnnotation(PatchMapping::class.java)?.let { "PATCH" to it.value.single() },
            method.getAnnotation(DeleteMapping::class.java)?.let { "DELETE" to it.value.single() },
        ).firstNotNullOfOrNull { it } ?: return@mapNotNull null
        Endpoint(method, verb, base + path, "${required.resource}:${required.action}")
    }

    @Test
    fun `the actions are answer-question and submit-assessment, both writes`() {
        assertThat(specs.map { it.id }).containsExactly("answer-question", "submit-assessment")
        assertThat(specs.map { it.kind }).containsOnly(AssistantActionKind.WRITE)
    }

    @Test
    fun `ids follow the core's rule and do not clash with the shared catalogue`() {
        assertThat(specs.map { it.id }).allMatch { Regex("^[a-z][a-z0-9-]{0,63}$").matches(it) }.doesNotHaveDuplicates()
        // contracts/assistant/actions.v1.yaml of the main repo
        val catalogue = setOf(
            "open-page", "create-asset", "create-service", "create-risk", "start-assessment", "invite-analyst",
            "mark-notifications-read",
        )
        assertThat(specs.map { it.id }).doesNotContainAnyElementsOf(catalogue)
    }

    @Test
    fun `every spec calls an existing endpoint and asks for the permission that endpoint requires`() {
        specs.forEach { spec ->
            val request = spec.request!!
            val endpoint = endpoints.singleOrNull { it.verb == request.method && it.path == request.path }
            assertThat(endpoint).describedAs("an endpoint for ${request.method} ${request.path}").isNotNull
            assertThat("${spec.permission!!.resource}:${spec.permission!!.action}")
                .describedAs(spec.id).isEqualTo(endpoint!!.permission)
        }
        assertThat(specs.map { it.permission!!.let { p -> "${p.resource}:${p.action}" } })
            .containsExactly(AssessmentPlugin.ANSWER, AssessmentPlugin.SUBMIT)
    }

    @Test
    fun `path placeholders are required params named like the endpoint's path variables`() {
        specs.forEach { spec ->
            val request = spec.request!!
            val placeholders = Regex("\\{([A-Za-z]+)}").findAll(request.path).map { it.groupValues[1] }.toSet()
            val endpoint = endpoints.single { it.verb == request.method && it.path == request.path }
            val variables = endpoint.method.parameters.mapNotNull { it.getAnnotation(PathVariable::class.java)?.value }.toSet()
            assertThat(variables).describedAs(spec.id).isEqualTo(placeholders)
            placeholders.forEach { name ->
                val param = spec.params.single { it.name == name }
                assertThat(param.required).isTrue()
                assertThat(param.personal).isFalse()
                assertThat(param.maxLength).isNotNull
            }
        }
    }

    @Test
    fun `the answer is one of the engine's answers, and the version is pinned to 0 so an existing answer is never overwritten silently`() {
        val answer = specs.single { it.id == "answer-question" }.params.single { it.name == "answer" }
        assertThat(answer.type).isEqualTo(AssistantParamType.ENUM)
        assertThat(answer.values).containsExactlyInAnyOrder("yes", "partial", "no", "unknown")
        assertThat(answer.valueLabels.keys).isEqualTo(answer.values.toSet())

        val version = specs.single { it.id == "answer-question" }.params.single { it.name == "version" }
        assertThat(version.type).isEqualTo(AssistantParamType.INTEGER)
        assertThat(version.required).isTrue()
        assertThat(version.minimum).isEqualTo(0)
        assertThat(version.maximum).isEqualTo(0)
    }

    @Test
    fun `submit has the id as its only param, so it sends no body`() {
        assertThat(specs.single { it.id == "submit-assessment" }.params.map { it.name }).containsExactly("assessmentId")
    }

    @Test
    fun `limits of the core's validation hold, summaries only use known placeholders, nothing validates for a consultant`() {
        specs.forEach { spec ->
            assertThat(spec.label).isNotBlank.hasSizeLessThanOrEqualTo(120)
            assertThat(spec.description.length).isLessThanOrEqualTo(400)
            assertThat(spec.params.size).isLessThanOrEqualTo(12)
            assertThat(spec.params.map { it.name }).doesNotHaveDuplicates()
            spec.params.forEach { param ->
                assertThat(param.description.length).describedAs("${spec.id}.${param.name}").isLessThanOrEqualTo(200)
                assertThat(param.label!!.length).isLessThanOrEqualTo(80)
                assertThat(param.values.size).isLessThanOrEqualTo(30)
                assertThat(param.values).allSatisfy { assertThat(it.length).isLessThanOrEqualTo(60) }
                assertThat(param.valueLabels.keys).isSubsetOf(param.values)
            }
            val placeholders = Regex("\\{([A-Za-z]+)}").findAll(spec.summary!!).map { it.groupValues[1] }
            assertThat(placeholders.toList()).isSubsetOf(spec.params.map { it.name })
            assertThat(spec.request!!.path).doesNotContain("validate")
            assertThat(spec.permission!!.action).isNotEqualTo("review")
        }
    }

    @Test
    fun `labels and summaries are Portuguese, descriptions English for the model`() {
        specs.forEach { spec ->
            assertThat(spec.label).matches("[A-ZÁÉÍÓÚÂÊÔÃÕÇ].*")
            assertThat(spec.summary).contains("avaliação")
            assertThat(spec.description).contains("assessment")
        }
    }
}

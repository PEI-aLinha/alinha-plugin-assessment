package pt.alinha.assessment.internal

import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.persistence.autoconfigure.EntityScan
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.core.io.ClassPathResource
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import pt.alinha.assessment.AssessmentPlugin
import pt.alinha.assessment.internal.web.AiSuggestionController
import pt.alinha.assessment.internal.web.AssessmentController
import pt.alinha.assessment.internal.web.AssessmentProblems
import pt.alinha.assessment.internal.web.ReviewController
import pt.alinha.assessment.internal.web.TriageController
import pt.alinha.assessment.internal.web.RoadmapController
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import pt.alinha.riskassets.api.LinkedRisk
import pt.alinha.riskassets.api.RiskAssetsApi
import pt.alinha.riskassets.api.RiskLevel
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import pt.alinha.core.access.internal.AccessWebConfig
import pt.alinha.core.access.internal.RequiresPermissionInterceptor
import pt.alinha.core.access.internal.RolePermissionRegistry
import pt.alinha.core.access.internal.SecurityConfig
import pt.alinha.core.audit.AuditTrail
import pt.alinha.core.audit.internal.AuditActor
import pt.alinha.core.audit.internal.JpaAuditTrail
import pt.alinha.core.compliance.ApplicabilityRules
import pt.alinha.core.compliance.CatalogueRegistry
import pt.alinha.core.compliance.ControlRules
import pt.alinha.core.registry.PluginRegistry
import pt.alinha.core.tenant.internal.AsyncListenersConfig
import pt.alinha.core.tenant.internal.CorrelationIdFilter
import pt.alinha.core.tenant.internal.HibernateTenantResolver
import pt.alinha.core.tenant.internal.JwtTenantContext
import pt.alinha.core.tenant.internal.ScopedCorrelationContext
import pt.alinha.core.tenant.internal.TenantResolutionInterceptor
import pt.alinha.core.tenant.internal.TenantWebConfig
import pt.alinha.core.web.internal.ProblemWebConfig
import tools.jackson.databind.json.JsonMapper

/**
 * The plugin with the core's real RBAC, tenant resolution, audit trail and catalogues on PostgreSQL. Only the JWT
 * decoder, the organization's applicability ([FakeApplicabilityQuery]) and tasks ([FakeTaskApi]) and the core's members
 * ([FakeTenantMembership]) are fakes, and the catalogues are the test ones (src/test/resources/frameworks, see its README).
 * Token value: `<role>.<sub>.<tenant>` (a colon is not allowed in a Bearer token); a consultant's tenant goes to
 * `tenants`, a client user's to `tenant_id`.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@EntityScan(basePackages = ["pt.alinha.assessment", "pt.alinha.core.audit"])
@EnableJpaRepositories(basePackages = ["pt.alinha.assessment"])
@Import(
    SecurityConfig::class, AccessWebConfig::class, RequiresPermissionInterceptor::class,
    RolePermissionRegistry::class, PluginRegistry::class,
    TenantWebConfig::class, TenantResolutionInterceptor::class, JwtTenantContext::class,
    HibernateTenantResolver::class, CorrelationIdFilter::class, ScopedCorrelationContext::class,
    AuditActor::class, JpaAuditTrail::class, ProblemWebConfig::class,
    CatalogueRegistry::class, ApplicabilityRules::class, ControlRules::class,
    AssessmentPlugin::class, AssessmentService::class, AssignedQuestionService::class, DelegationService::class, RoadmapService::class,
    AssessmentController::class, AssessmentProblems::class, ReviewService::class, ReviewController::class, RoadmapReader::class, CurrentRoadmaps::class,
    AssessmentAssistantReader::class, GetAssessmentStatusTool::class, ListAssessmentResultsTool::class, GetRoadmapTool::class,
    ListQuestionnaireTool::class, ListAssignableAnalystsTool::class, AssessmentChatActions::class, AssessmentAssistantActions::class,
    AssignedQuestionReader::class, ListAssignedQuestionsTool::class, ExplainAssignedQuestionTool::class, GetControlTool::class,
    RoadmapController::class, AssessmentEvaluationResults::class, AssessmentAssistantContext::class, AssessmentBriefing::class,
    AiSuggestionService::class, AiSuggestionController::class,
    ProviderEvidenceListener::class, ProviderEvidenceRecorder::class, AsyncListenersConfig::class,
    LiveStateService::class, LiveStateScheduler::class, RoadmapProgressService::class, RenewalTasks::class, AiTenantContext::class, CurrentEvidence::class,
    RoadmapDeadlinesService::class, ListRoadmapActionsTool::class, ListRoadmapAssigneesTool::class,
    ReviewTriageService::class, TriageController::class, TriageAssessmentTool::class, TriageRoadmapTool::class,
)
class AssessmentTestApplication {
    @Bean
    fun fakeRiskRegister(tenants: TenantContext) = FakeRiskRegister(tenants)

    @Bean
    fun fakeApplicabilityQuery(rules: ApplicabilityRules, json: JsonMapper, tenants: TenantContext) =
        FakeApplicabilityQuery(rules, json, tenants)

    /** The organization plugin's tasks (TaskApi), which say which questions an analyst may answer. */
    @Bean
    fun fakeTaskApi(tenants: TenantContext) = FakeTaskApi(tenants)

    /** The core's members (TenantMembership), which say who is an analyst a question may be delegated to. */
    @Bean
    fun fakeTenantMembership(tenants: TenantContext) = FakeTenantMembership(tenants)

    /** The organization plugin's profile (OrganizationApi), which the AI suggestions' context reads. */
    @Bean
    fun fakeOrganizationApi(tenants: TenantContext) = FakeOrganizationApi(tenants)

    /** The AI Gateway without the AI Service, so a test chooses what the AI answers. */
    @Bean
    @Primary
    fun fakeAiGateway(audit: AuditTrail) = FakeAiGateway(audit)

    @Bean
    @Primary
    fun testJwtDecoder(): JwtDecoder = JwtDecoder { token ->
        val (role, sub, tenant) = (token.split(".") + listOf("", "")).take(3)
        val builder = Jwt.withTokenValue(token).header("alg", "none").subject(sub).claim("email_verified", true)
            .claim("realm_access", mapOf("roles" to listOf(role)))
        when {
            tenant.isEmpty() -> Unit
            role == "consultant" -> builder.claim("tenants", listOf(tenant))
            else -> builder.claim("tenant_id", tenant)
        }
        builder.build()
    }
}

object AssessmentDatabase {
    // max_connections raised above the default 100: every test class has its own context and pool (see register), and the
    // number of classes keeps growing.
    val postgres: PostgreSQLContainer =
        PostgreSQLContainer("postgres:17").withCommand("postgres", "-c", "max_connections=300").apply { start() }

    fun register(registry: DynamicPropertyRegistry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl)
        registry.add("spring.datasource.username", postgres::getUsername)
        registry.add("spring.datasource.password", postgres::getPassword)
        // Each test class registers these properties itself, so each gets its own context and connection pool, all on
        // this one container (max_connections 300, see above): a small pool keeps every class well under that limit.
        registry.add("spring.datasource.hikari.maximum-pool-size") { "4" }
        registry.add("spring.jpa.hibernate.ddl-auto") { "validate" }
        // As in the application: a session opened before the tenant is known would keep "no tenant".
        registry.add("spring.jpa.open-in-view") { "false" }
        registry.add("spring.flyway.locations") { "classpath:db/migration" }
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri") { "https://keycloak.test/realms/alinha" }
        registry.add("spring.security.oauth2.resourceserver.jwt.audiences") { "alinha-api" }
        // No background re-evaluation unless a test asks for it: tests call LiveStateService.refresh() themselves.
        registry.add("alinha.assessment.live-state-delay") { "PT1H" }
        // The test catalogues, not the main repo's frameworks/ folder.
        registry.add("alinha.frameworks.dir") { ClassPathResource("frameworks").file.absolutePath }
    }
}
/**
 * Risk & Assets' public API without Risk & Assets: tests link risks to actions with [link]. Answers for the current
 * tenant only, like the real one; [failing] makes it throw, [crashing] with an Error. Read-only transactional like RiskAssetsApiService, so
 * a failure would mark a caller's transaction rollback-only the same way.
 */
@Transactional(readOnly = true)
class FakeRiskRegister(private val tenants: TenantContext) : RiskAssetsApi {
    private val byAction = ConcurrentHashMap<TenantId, Map<UUID, List<LinkedRisk>>>()
    private val byControl = ConcurrentHashMap<TenantId, Map<String, RiskLevel>>()
    @Volatile var failing = false
    @Volatile var crashing = false

    fun link(tenant: UUID, action: UUID, level: RiskLevel, title: String = "Ransomware"): UUID {
        val risk = LinkedRisk(UUID.randomUUID(), level, title, null)
        byAction.merge(TenantId(tenant), mapOf(action to listOf(risk))) { a, b ->
            a + b.mapValues { (id, risks) -> a[id].orEmpty() + risks }
        }
        return risk.riskId
    }

    fun linkControl(tenant: UUID, controlId: String, level: RiskLevel) {
        byControl.merge(TenantId(tenant), mapOf(controlId to level)) { a, b -> a + b }
    }

    fun reset(tenant: UUID) {
        byAction.remove(TenantId(tenant))
        byControl.remove(TenantId(tenant))
    }

    override fun risksByAction(): Map<UUID, List<LinkedRisk>> {
        if (crashing) throw AssertionError("not a failure of the register")
        check(!failing) { "risk register down" }
        return byAction[tenants.current()].orEmpty()
    }

    override fun levelsByControl(): Map<String, RiskLevel> {
        check(!failing) { "risk register down" }
        return byControl[tenants.current()].orEmpty()
    }

    override fun levelsByAsset(): Map<UUID, RiskLevel> = emptyMap()
}

package pt.alinha.assessment.internal

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component
import pt.alinha.assessment.internal.persistence.StoredEvidence
import pt.alinha.core.aigateway.ClientData
import pt.alinha.core.aigateway.ClientDataKind
import pt.alinha.core.compliance.Nis2Classification
import pt.alinha.core.tenant.TenantContext
import pt.alinha.organization.api.OrganizationApi
import pt.alinha.organization.api.OrganizationProfileView
import pt.alinha.riskassets.api.RiskAssetsApi

private const val MICRO_EMPLOYEES = 10
private const val SMALL_EMPLOYEES = 50
private const val MEDIUM_EMPLOYEES = 250
private const val MICRO_TURNOVER = 2_000_000L
private const val SMALL_TURNOVER = 10_000_000L
private const val MEDIUM_TURNOVER = 50_000_000L

/**
 * What the AI's roadmap suggestions know about the organization, beyond the gaps: sector, size class, NIS2 class, the
 * risk levels of its register and the controls whose automatic checks fail. Codes, ids and levels only, no free text
 * and no personal data; the AI Gateway still redacts it (RNF13) and sends it as untrusted data.
 *
 * Everything but the classification is optional: without the organization or Risk & Assets plugins, or when one
 * fails, the AI is asked without that part.
 */
@Component
class AiTenantContext(
    private val tenants: TenantContext,
    private val organizations: ObjectProvider<OrganizationApi>,
    private val risks: ObjectProvider<RiskAssetsApi>,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Call it outside a transaction: a failing plugin must not mark the caller's one rollback-only. */
    fun build(classification: Nis2Classification, controlIds: Set<String>, evidence: List<StoredEvidence>): List<ClientData> {
        val tenant = tenants.current()
        fun data(kind: ClientDataKind, content: Map<String, Any?>) = ClientData(tenant, kind, content)

        val profile = optional("organization profile") { organizations.getIfAvailable()?.currentProfile() }
        val failed = evidence.map { it.controlId }.distinct().filter { it in controlIds }
            .map { it to evidence.failingProviders(it) }
            .filter { (_, providers) -> providers.isNotEmpty() }
        return listOf(data(ClientDataKind.PROFILE, profileOf(profile, classification))) +
            failed.map { (controlId, providers) ->
                data(ClientDataKind.EVIDENCE, mapOf("controlId" to controlId, "failedCheckProviders" to providers))
            } +
            listOfNotNull(riskSummary(controlIds)?.let { data(ClientDataKind.RISK, it) })
    }

    private fun profileOf(profile: OrganizationProfileView?, classification: Nis2Classification): Map<String, Any?> =
        buildMap {
            if (profile != null) {
                put("sector", profile.sector)
                profile.subsector?.let { put("subsector", it) }
                put("sizeClass", sizeClass(profile.employees, profile.turnover))
            }
            put("nis2Classification", classification.apiValue())
        }

    /** The EU SME classes (Recommendation 2003/361), from head count and turnover. */
    private fun sizeClass(employees: Int, turnover: Long): String = when {
        employees < MICRO_EMPLOYEES && turnover <= MICRO_TURNOVER -> "micro"
        employees < SMALL_EMPLOYEES && turnover <= SMALL_TURNOVER -> "small"
        employees < MEDIUM_EMPLOYEES && turnover <= MEDIUM_TURNOVER -> "medium"
        else -> "large"
    }

    /** How many assets sit at each risk level, and the risk level of the controls being ranked. Null when none. */
    private fun riskSummary(controlIds: Set<String>): Map<String, Any?>? = optional("risk register") {
        val api = risks.getIfAvailable() ?: return@optional null
        val assets = api.levelsByAsset().values.groupingBy { it.name.lowercase() }.eachCount()
        val controls = api.levelsByControl().filterKeys { it in controlIds }.toSortedMap()
            .map { (controlId, level) -> mapOf("controlId" to controlId, "level" to level.name.lowercase()) }
        if (assets.isEmpty() && controls.isEmpty()) null
        else mapOf("assetsByRiskLevel" to assets, "riskLevelByControl" to controls)
    }

    private fun <T> optional(what: String, read: () -> T?): T? = try {
        read()
    } catch (e: Exception) {
        log.warn("The AI context goes without the {}", what, e)
        null
    }
}

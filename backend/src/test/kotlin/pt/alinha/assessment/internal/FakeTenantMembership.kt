package pt.alinha.assessment.internal

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.ErrorResponseException
import pt.alinha.core.tenant.IssuedInvitation
import pt.alinha.core.tenant.PendingInvitation
import pt.alinha.core.tenant.TenantContext
import pt.alinha.core.tenant.TenantMember
import pt.alinha.core.tenant.TenantMembership
import pt.alinha.pluginapi.TenantId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** The core's members without Keycloak: tests add people with [add]. Only [members] is used by the plugin. */
class FakeTenantMembership(private val tenants: TenantContext) : TenantMembership {
    private val byTenant = ConcurrentHashMap<TenantId, List<TenantMember>>()

    fun add(tenant: UUID, subject: String, role: String) {
        byTenant.merge(TenantId(tenant), listOf(TenantMember(subject, null, null, role))) { a, b -> a + b }
    }

    /** Makes [members] answer like the core when Keycloak does not: 503 `IDENTITY_UNAVAILABLE` with `Retry-After`. */
    @Volatile var unavailable = false

    override fun members(): List<TenantMember> {
        if (unavailable) {
            throw ErrorResponseException(
                HttpStatus.SERVICE_UNAVAILABLE,
                ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Identity provider unavailable")
                    .apply { setProperty("code", "IDENTITY_UNAVAILABLE") },
                null,
            ).apply { headers.set(HttpHeaders.RETRY_AFTER, "30") }
        }
        return byTenant[tenants.current()].orEmpty()
    }

    override fun invite(email: String): IssuedInvitation = unused()
    override fun pendingInvitations(): List<PendingInvitation> = unused()
    override fun revokeInvitation(invitationId: UUID) = unused()
    override fun acceptForCurrentUser(token: String): TenantId = unused()
    override fun removeAnalyst(subject: String) = unused()

    private fun unused(): Nothing = throw UnsupportedOperationException("not used by the assessment plugin")
}

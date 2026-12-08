package pt.alinha.assessment.internal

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

    override fun members(): List<TenantMember> = byTenant[tenants.current()].orEmpty()

    override fun invite(email: String): IssuedInvitation = unused()
    override fun pendingInvitations(): List<PendingInvitation> = unused()
    override fun revokeInvitation(invitationId: UUID) = unused()
    override fun acceptForCurrentUser(token: String): TenantId = unused()
    override fun removeAnalyst(subject: String) = unused()

    private fun unused(): Nothing = throw UnsupportedOperationException("not used by the assessment plugin")
}

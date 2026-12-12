package pt.alinha.assessment.internal

import pt.alinha.core.tenant.TenantContext
import pt.alinha.organization.api.AddressView
import pt.alinha.organization.api.ContactsView
import pt.alinha.organization.api.OrganizationApi
import pt.alinha.organization.api.OrganizationProfileView
import pt.alinha.organization.api.PermanentContactView
import pt.alinha.pluginapi.TenantId
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Stands in for the organization plugin's profile: a test registers one with [register]. */
class FakeOrganizationApi(private val tenants: TenantContext) : OrganizationApi {
    private val profiles = ConcurrentHashMap<TenantId, OrganizationProfileView>()
    @Volatile var failing = false

    /** A profile with personal data in it, so a test can check none of it leaves. */
    fun register(tenant: UUID, employees: Int, turnover: Long, sector: String = "industria") {
        profiles[TenantId(tenant)] = OrganizationProfileView(
            id = tenant, version = 1, name = "Componentes Águeda", nif = "501234567", cae = "25620",
            sector = sector, subsector = "metal", sectorAnnex = "II", services = "Peças metálicas do Rui Santos",
            employees = employees, turnover = turnover, address = AddressView("Rua A", "3750-000", "Águeda"),
            contacts = ContactsView("234000000", "geral@aguedaparts.pt"),
            permanentContact = PermanentContactView("Rui Santos", "912345678"), domain = "aguedaparts.pt",
            registeredAt = Instant.now(), updatedAt = Instant.now(),
        )
    }

    override fun currentProfile(): OrganizationProfileView? {
        check(!failing) { "organization down" }
        return profiles[tenants.current()]
    }
}

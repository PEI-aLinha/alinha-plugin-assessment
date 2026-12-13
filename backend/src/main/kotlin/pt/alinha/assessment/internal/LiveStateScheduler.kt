package pt.alinha.assessment.internal

import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener
import pt.alinha.assessment.events.RoadmapValidated
import pt.alinha.core.tenant.TenantContext
import pt.alinha.pluginapi.TenantId
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Re-evaluates an organization shortly after something changed. A provider's run publishes one event per result, all
 * at once: waiting [delay] after the first one evaluates the whole run together, so a control is not seen as recovered
 * between two events and the client is told once per run.
 *
 * shortcut: the pending re-evaluations are in memory, so a restart within [delay] loses them until the provider's
 * next run (or the next validation) evaluates the organization again. Persist them if that is ever too long.
 */
@Component
class LiveStateScheduler(
    private val tenants: TenantContext,
    private val liveState: LiveStateService,
    @Value("\${alinha.assessment.live-state-delay:PT5S}") private val delay: Duration,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val pending: MutableSet<TenantId> = ConcurrentHashMap.newKeySet()
    private val executor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "assessment-live-state").apply { isDaemon = true }
    }

    fun request(tenant: TenantId) {
        if (pending.add(tenant)) executor.schedule({ run(tenant) }, delay.toMillis(), TimeUnit.MILLISECONDS)
    }

    /** A validation shows the client what already differs from the validated result. */
    @TransactionalEventListener(fallbackExecution = true)
    fun on(event: RoadmapValidated) = request(event.tenantId)

    private fun run(tenant: TenantId) {
        // Removed first: what arrives while this runs asks for another one.
        pending.remove(tenant)
        try {
            tenants.runAs(tenant) { liveState.refresh() }
        } catch (e: Exception) {
            log.error("The live state of organization {} could not be updated", tenant.value, e)
        }
    }

    @PreDestroy
    fun stop() {
        executor.shutdownNow()
    }
}

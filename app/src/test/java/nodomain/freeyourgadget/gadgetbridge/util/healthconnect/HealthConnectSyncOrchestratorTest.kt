package nodomain.freeyourgadget.gadgetbridge.util.healthconnect

import androidx.health.connect.client.HealthConnectClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class HealthConnectSyncOrchestratorTest {
    @Test
    fun `cancellation before device processing propagates through structured concurrency`() = runBlocking {
        val settings = TestHealthConnectSettings()
        val services = testHealthConnectSyncServices(settings = settings)
        val repository = TestHealthConnectSyncStateRepository()
        val orchestrator = HealthConnectSyncOrchestrator(
            repository,
            services,
            androidHealthConnectDataTypeExecutionFactory(repository, services)
        )

        val result = async {
            currentCoroutineContext().cancel()
            orchestrator.sync(
                selectedDevices = linkedSetOf("device-1", "device-2"),
                healthConnectClient = Mockito.mock(HealthConnectClient::class.java),
                statusReporter = statusReporter(settings),
                grantedPermissions = emptySet(),
                runContext = runContext(services)
            )
        }

        try {
            result.await()
            fail("Expected cancellation to propagate")
        } catch (_: CancellationException) {
            assertTrue(result.isCancelled)
        }
    }

    @Test
    fun `missing device is reported as a skip for every category`() = runBlocking {
        val settings = TestHealthConnectSettings()
        val services = testHealthConnectSyncServices(settings = settings)
        val repository = TestHealthConnectSyncStateRepository()
        val orchestrator = HealthConnectSyncOrchestrator(
            repository,
            services,
            androidHealthConnectDataTypeExecutionFactory(repository, services)
        )

        val result = orchestrator.sync(
            selectedDevices = setOf("missing-device"),
            healthConnectClient = Mockito.mock(HealthConnectClient::class.java),
            statusReporter = statusReporter(settings),
            grantedPermissions = emptySet(),
            runContext = runContext(services)
        )

        assertEquals(HealthConnectDataType.entries.size, result.results.size)
        assertTrue(result.results.all {
            it.status == DataTypeRunStatus.Skipped(DataTypeSkipReason.DEVICE_NOT_FOUND)
        })
        assertEquals(SyncRunStatus.NO_DATA, result.status)
    }

    private fun statusReporter(settings: HealthConnectSyncStatusStore): HealthConnectSyncStatusReporter {
        val zoneId = ZoneId.of("UTC")
        return HealthConnectSyncStatusReporter(
            statusStore = settings,
            clock = Clock.fixed(Instant.EPOCH, zoneId),
            zoneId = zoneId
        )
    }

    private fun runContext(services: HealthConnectSyncServices): SyncRunContext {
        val zoneId = ZoneId.of("UTC")
        return SyncRunContext.create(zoneId, services.recordWriter, Clock.fixed(Instant.EPOCH, zoneId))
    }
}
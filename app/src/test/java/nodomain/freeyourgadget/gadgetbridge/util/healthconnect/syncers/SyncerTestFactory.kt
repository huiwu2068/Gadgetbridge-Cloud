package nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Metadata
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.RecordWriter
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.SyncRunContext
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

internal object SyncerTestFactory {
    private val testInstant = Instant.parse("2024-01-01T00:00:00Z")
    val stringProvider = nodomain.freeyourgadget.gadgetbridge.util.healthconnect.testHealthConnectStringProvider

    fun slice(
        client: HealthConnectClient,
        device: GBDevice,
        metadata: Metadata,
        zoneId: ZoneId,
        start: Instant,
        end: Instant,
        permissions: Set<String>
    ): SyncSliceContext {
        val clock = Clock.fixed(testInstant, zoneId)
        val recordWriter = RecordWriter { records, healthConnectClient -> healthConnectClient.insertRecords(records) }
        val runContext = SyncRunContext(
            syncVersion = clock.millis(),
            clock = clock,
            zoneId = zoneId,
            recordWriter = recordWriter
        )
        return SyncSliceContext(
            healthConnectClient = client,
            gbDevice = device,
            metadata = metadata,
            sliceStartBoundary = start,
            sliceEndBoundary = end,
            grantedPermissions = permissions,
            runContext = runContext
        )
    }
}
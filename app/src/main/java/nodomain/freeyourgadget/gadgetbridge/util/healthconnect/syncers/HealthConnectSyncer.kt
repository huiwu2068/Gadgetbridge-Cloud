/*  Copyright (C) 2025-2026 Gideon Zenz, Thomas Kuehne

    This file is part of Gadgetbridge.

    Gadgetbridge is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    Gadgetbridge is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Affero General Public License for more details.

    You should have received a copy of the GNU Affero General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>. */
package nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.ActivitySample
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.HealthConnectSampleReader
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.RecordType
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.ReportCategory
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.SyncRunContext
import java.time.Instant

// Deterministic clientRecordId so re-emitting an overlapping window upserts instead of duplicating.
// version is the clientRecordVersion; HC keeps the highest on conflict (newVersion >= existing
// overwrites). Callers pass the sync run's wall-clock so a later run always outranks the value it
// previously wrote. It must never be the metric value: a downward correction would then carry a
// lower version and be silently ignored, freezing the record at its stale maximum.
internal fun clientRecordMetadata(
    base: Metadata,
    kind: RecordType,
    idKey: Long,
    version: Long
): Metadata {
    val device = base.device ?: return base
    val id = clientRecordId(device, kind, idKey)
    return metadataWithClientRecord(device, id, version, base.recordingMethod)
}

internal fun genericMetricClientRecordMetadata(
    base: Metadata,
    kind: RecordType,
    idKey: Long,
    syncVersion: Long
): Metadata = clientRecordMetadata(base, kind, idKey, genericMetricRecordVersion(syncVersion))

internal fun genericMetricRecordVersion(syncVersion: Long): Long =
    syncVersion.coerceAtMost(Long.MAX_VALUE - 1L) + 1L

internal fun clientRecordId(device: Device, kind: RecordType, idKey: Long): String =
    "gb-${kind.idPrefix}-${device.manufacturer ?: "unknown"}-${device.model ?: "unknown"}-$idKey"

internal fun metadataWithClientRecord(
    device: Device,
    id: String,
    version: Long,
    recordingMethod: Int
): Metadata = when (recordingMethod) {
    Metadata.RECORDING_METHOD_ACTIVELY_RECORDED -> Metadata.activelyRecorded(device, id, version)
    Metadata.RECORDING_METHOD_MANUAL_ENTRY -> Metadata.manualEntry(id, version, device)
    Metadata.RECORDING_METHOD_UNKNOWN -> Metadata.unknownRecordingMethod(id, version, device)
    else -> Metadata.autoRecorded(device, id, version)
}

/** clientRecordId of the per-minute DistanceRecord [DistanceSyncer] writes for the minute ending at [endEpochSecond]. */
internal fun distanceClientRecordId(device: Device, endEpochSecond: Long): String =
    clientRecordId(device, RecordType.DISTANCE, endEpochSecond)

/** clientRecordId of the workout DistanceRecord ending at an activity point timestamp in epoch milliseconds. */
internal fun distanceActivityPointClientRecordId(device: Device, timestampEpochMilli: Long): String =
    clientRecordId(device, RecordType.DISTANCE, timestampEpochMilli)

internal fun isWithinSliceWriteRange(
    timestamp: Instant,
    sliceStartBoundary: Instant,
    sliceEndBoundary: Instant
): Boolean = timestamp.isAfter(sliceStartBoundary) && !timestamp.isAfter(sliceEndBoundary)

/**
 * Statistics returned by a syncer after processing a slice.
 */
internal data class SyncerStatistics(
    val recordsSynced: Int = 0,
    val recordsSkipped: Int = 0,
    val recordKind: RecordType? = null,
    val reportCategory: ReportCategory? = null,
    val checkpoint: Instant? = null,
    val failures: List<Throwable> = emptyList(),
    val skippedReason: String? = null
)

/** Common, immutable inputs for processing one Health Connect sync slice. */
internal data class SyncSliceContext(
    val healthConnectClient: HealthConnectClient,
    val gbDevice: GBDevice,
    val metadata: Metadata,
    val sliceStartBoundary: Instant,
    val sliceEndBoundary: Instant,
    val grantedPermissions: Set<String>,
    val runContext: SyncRunContext
)

/**
 * Base interface for synchronizing specific data types from Gadgetbridge to Health Connect.
 * This interface defines the common parameters that all syncers need.
 */
internal sealed interface HealthConnectSyncer {
    suspend fun sync(slice: SyncSliceContext, sampleReader: HealthConnectSampleReader): SyncerStatistics
}

/**
 * Interface for syncers that require pre-fetched ActivitySample data.
 * Used by syncers that process activity-based data like steps and heart rate.
 */
internal interface ActivitySampleSyncer {
    suspend fun sync(slice: SyncSliceContext, deviceSamples: List<ActivitySample>): SyncerStatistics
}

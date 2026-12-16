/*  Copyright (C) 2025-2026 LLan, Gideon Zenz, Thomas Kuehne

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
package nodomain.freeyourgadget.gadgetbridge.util.healthconnect

import androidx.annotation.VisibleForTesting
import nodomain.freeyourgadget.gadgetbridge.devices.DeviceCoordinator
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import org.slf4j.LoggerFactory
import java.time.Instant

internal data class SyncRange(val startExclusive: Instant, val endInclusive: Instant)

internal sealed interface SyncRangeResolution {
    data class Available(val range: SyncRange) : SyncRangeResolution
    data class Failed(val cause: Throwable) : SyncRangeResolution
    data object UnsupportedDevice : SyncRangeResolution
    data object MissingStart : SyncRangeResolution
    data object MissingEnd : SyncRangeResolution
    data object DataUnavailable : SyncRangeResolution
}

internal object HealthConnectSyncRange {
    private val LOG = LoggerFactory.getLogger(HealthConnectSyncRange::class.java)

    // Floor the sync-start at 2015 (Gadgetbridge predates it). A bogus near-epoch sample
    // timestamp otherwise resolves the start to ~1970 and triggers a full historical resync.
    internal const val MIN_VALID_SAMPLE_SECONDS = 1420070400L // 2015-01-01T00:00:00Z
    internal const val MIN_VALID_SAMPLE_MILLIS = MIN_VALID_SAMPLE_SECONDS * 1000


    @VisibleForTesting
    internal suspend fun getSyncTimestampRange(
        gbDevice: GBDevice,
        deviceCoordinator: DeviceCoordinator,
        dataType: HealthConnectDataType,
        sampleReader: HealthConnectSampleReader,
        stateRepository: HealthConnectSyncStateRepository,
        settings: HealthConnectUserSettings,
        now: Instant
    ): SyncRangeResolution {
        if (!HealthConnectDataTypeRegistry.definition(dataType).supportsDevice(deviceCoordinator, gbDevice)) {
            LOG.info(
                "$HC_SYNC_TAG Skipping unsupported data type {} for device {} before resolving its sync range",
                dataType.name,
                gbDevice.aliasOrName
            )
            return SyncRangeResolution.UnsupportedDevice
        }

        val bounds = sampleReader.timestampBounds(deviceCoordinator, gbDevice, dataType, now)
            ?: return SyncRangeResolution.DataUnavailable
        val initialSyncStart = settings.initialSyncStartEpochSecond()?.let(Instant::ofEpochSecond)?.minusSeconds(1)
        val start = stateRepository.loadCursor(gbDevice, dataType)
            ?: initialSyncStart
            ?: bounds.first?.also {
                LOG.info(
                    "$HC_SYNC_TAG Using first sample timestamp for {}({}): {}",
                    gbDevice.aliasOrName,
                    dataType.name,
                    it
                )
            }?.minusSeconds(1)

        if (start == null) {
            LOG.info(
                "$HC_SYNC_TAG No starting point for sync for {} on device {}. Skipping.",
                dataType.name,
                gbDevice.aliasOrName
            )
            return SyncRangeResolution.MissingStart
        }

        val lastSampleTimestamp = bounds.last
        if (lastSampleTimestamp == null) {
            LOG.info("$HC_SYNC_TAG No ending point for {} on device {}. Skipping.", dataType.name, gbDevice.aliasOrName)
            return SyncRangeResolution.MissingEnd
        }

        val end = lastSampleTimestamp.coerceAtMost(now)
        if (end != lastSampleTimestamp) {
            LOG.warn(
                "$HC_SYNC_TAG Latest sample for {}({}) is in the future ({}), limiting sync range end to {}",
                gbDevice.aliasOrName,
                dataType.name,
                lastSampleTimestamp,
                end
            )
        }
        LOG.info(
            "$HC_SYNC_TAG Determined sync range for {}({}): {} to {}",
            gbDevice.aliasOrName,
            dataType.name,
            start,
            end
        )
        return SyncRangeResolution.Available(SyncRange(start, end))
    }
}

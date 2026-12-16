/*  Copyright (C) 2026 José Rebelo, Thomas Kuehne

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
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Volume
import kotlinx.coroutines.CancellationException
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.*
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Syncs the daily hydration totals to Health Connect, as one [HydrationRecord] for each day.
 */
internal object HydrationSyncer : HealthConnectSyncer {
    private val LOG: Logger = LoggerFactory.getLogger(HydrationSyncer::class.java)

    private val recordType = RecordType.HYDRATION
    private const val MAX_VOLUME_ML = 100_000.0

    private data class DayTotal(
        val day: Int,
        val totalMl: Double,
        val lastEntryTimestamp: Long
    )

    override suspend fun sync(slice: SyncSliceContext, sampleReader: HealthConnectSampleReader): SyncerStatistics =
        syncWithRunContext(
            slice.healthConnectClient,
            slice.gbDevice,
            slice.metadata,
            slice.runContext.zoneId,
            slice.sliceStartBoundary,
            slice.sliceEndBoundary,
            slice.grantedPermissions,
            slice.runContext,
            sampleReader
        )

    private suspend fun syncWithRunContext(
        healthConnectClient: HealthConnectClient,
        gbDevice: GBDevice,
        metadata: Metadata,
        offset: ZoneId,
        sliceStartBoundary: Instant,
        sliceEndBoundary: Instant,
        grantedPermissions: Set<String>,
        runContext: SyncRunContext,
        sampleReader: HealthConnectSampleReader
    ): SyncerStatistics {
        val deviceName = gbDevice.aliasOrName

        if (recordType.writePermissions.none { it in grantedPermissions }) {
            LOG.info("Skipping ${recordType.displayName} sync for device '$deviceName'; ${recordType.displayName} permission not granted.")
            return SyncerStatistics(recordKind = recordType)
        }

        // An entry in the slice changes the total of its day, so all the entries of that day are read.
        val sampleWindow = try {
            sampleReader.hydrationDayTotals(
                gbDevice,
                sliceStartBoundary.toEpochMilli(),
                sliceEndBoundary.toEpochMilli()
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SyncException(
                kind = SyncFailureKind.DATA_UNAVAILABLE,
                message = "Error fetching ${recordType.displayName} samples for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.",
                cause = e
            )
        }
        val latestEntryTimestamp = sampleWindow.latestEntryTimestamp
        val dayTotals = sampleWindow.dayTotals.map { DayTotal(it.day, it.totalMl, it.lastEntryTimestamp) }

        if (dayTotals.isEmpty()) {
            LOG.info("No ${recordType.displayName} samples found by provider for device '$deviceName' in slice $sliceStartBoundary to $sliceEndBoundary.")
            return SyncerStatistics(recordKind = recordType)
        }

        val recordVersion = runContext.syncVersion
        val recordsToInsert = mutableListOf<Record>()
        val clientRecordIdsToDelete = mutableListOf<String>()
        var skippedCount = 0

        for (dayTotal in dayTotals) {
            val date = LocalDate.of(dayTotal.day / 10000, dayTotal.day / 100 % 100, dayTotal.day % 100)
            val dayStart = date.atStartOfDay(offset).toInstant()
            val dayEnd = date.plusDays(1).atStartOfDay(offset).toInstant().minusMillis(1)
            val recordMetadata = clientRecordMetadata(metadata, recordType, dayTotal.day.toLong(), recordVersion)

            if (dayTotal.totalMl <= 0) {
                val clientRecordId = recordMetadata.clientRecordId
                if (clientRecordId == null) {
                    skippedCount++
                } else {
                    clientRecordIdsToDelete.add(clientRecordId)
                }
                continue
            }

            if (dayTotal.totalMl > MAX_VOLUME_ML || !dayTotal.totalMl.isFinite()) {
                LOG.skipOutOfRange(deviceName, "Hydration", dayTotal.totalMl, "0..$MAX_VOLUME_ML mL")
                skippedCount++
                continue
            }

            val endTime = Instant.ofEpochMilli(dayTotal.lastEntryTimestamp)
                .coerceIn(dayStart.plusSeconds(1), dayEnd)

            recordsToInsert.add(
                HydrationRecord(
                    startTime = dayStart,
                    startZoneOffset = offset.rules.getOffset(dayStart),
                    endTime = endTime,
                    endZoneOffset = offset.rules.getOffset(endTime),
                    volume = Volume.milliliters(dayTotal.totalMl),
                    metadata = recordMetadata
                )
            )
        }

        if (clientRecordIdsToDelete.isNotEmpty()) {
            LOG.info("Attempting to delete ${clientRecordIdsToDelete.size} ${recordType.displayName}(s) for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
            try {
                healthConnectClient.deleteRecords(
                    HydrationRecord::class,
                    recordIdsList = emptyList(),
                    clientRecordIdsList = clientRecordIdsToDelete
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw SyncException(
                    kind = SyncFailureKind.WRITE_REJECTED,
                    message = "Error deleting ${recordType.displayName}(s) for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.",
                    cause = e
                )
            }
        }

        if (recordsToInsert.isNotEmpty()) {
            LOG.info("Attempting to insert ${recordsToInsert.size} ${recordType.displayName}(s) for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
            runContext.recordWriter.insertRecords(recordsToInsert, healthConnectClient)
        }

        LOG.info("Synced ${recordsToInsert.size} and deleted ${clientRecordIdsToDelete.size} ${recordType.displayName}(s) for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
        return SyncerStatistics(
            recordsSynced = recordsToInsert.size + clientRecordIdsToDelete.size,
            recordsSkipped = skippedCount,
            recordKind = recordType,
            checkpoint = latestEntryTimestamp?.let { Instant.ofEpochMilli(it) }
        )
    }
}

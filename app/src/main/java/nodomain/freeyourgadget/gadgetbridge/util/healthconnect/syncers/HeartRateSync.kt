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
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Metadata
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.ActivitySample
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.HC_SYNC_TAG
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.RecordType
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.SyncRunContext
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

private val LOG = LoggerFactory.getLogger(HeartRateSyncer::class.java)

private const val MAX_SAMPLES_PER_HEART_RATE_RECORD = 1000

internal object HeartRateSyncer : ActivitySampleSyncer {
    override suspend fun sync(slice: SyncSliceContext, deviceSamples: List<ActivitySample>): SyncerStatistics =
        syncWithRunContext(
            slice.healthConnectClient,
            slice.gbDevice,
            slice.metadata,
            slice.runContext.zoneId,
            slice.sliceStartBoundary,
            slice.sliceEndBoundary,
            slice.grantedPermissions,
            deviceSamples,
            slice.runContext
        )

    private suspend fun syncWithRunContext(
        healthConnectClient: HealthConnectClient,
        gbDevice: GBDevice,
        metadata: Metadata,
        offset: ZoneId,
        sliceStartBoundary: Instant,
        sliceEndBoundary: Instant,
        grantedPermissions: Set<String>,
        deviceSamples: List<ActivitySample>,
        runContext: SyncRunContext
    ): SyncerStatistics {

        val deviceName = gbDevice.aliasOrName // Use Gadgetbridge device name for logging

        // 1. Permission Check
        if (HealthPermission.getWritePermission(HeartRateRecord::class) !in grantedPermissions) {
            LOG.info("Skipping Heart Rate sync for device '$deviceName'; HeartRateRecord permission not granted.")
            return SyncerStatistics(
                recordKind = RecordType.HEART_RATE,
                skippedReason = "Missing write permission for HeartRateRecord"
            )
        }

        // 2. Relevant Input Data Check. HC enforces 1..300 bpm; 255 is GB's documented
        // "illegal value" sentinel (ActivitySample.getHeartRate) and lands inside that range.
        var droppedOutOfRange = 0
        val validHRSamples = deviceSamples
            .filter {
                val inRange = it.heartRate in 1..300 && it.heartRate != 255
                // 0 means "not measured" - common, don't count as out-of-range
                if (!inRange && it.heartRate != 0) {
                    droppedOutOfRange++
                }
                inRange
            }
            .sortedBy { it.timestamp }
        if (droppedOutOfRange > 0) {
            LOG.info(
                "$HC_SYNC_TAG Dropped {} out-of-range HeartRate sample(s) for device '{}' in slice {} to {} (HC requires 1..300 bpm, 255 excluded as bad-measurement sentinel).",
                droppedOutOfRange, deviceName, sliceStartBoundary, sliceEndBoundary
            )
        }

        if (validHRSamples.isEmpty()) {
            LOG.info("No valid heart rate samples found for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
            return SyncerStatistics(recordKind = RecordType.HEART_RATE)
        }

        LOG.info("Processing ${validHRSamples.size} valid heart rate samples for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")

        val heartRateRecordList = mutableListOf<Record>()
        val currentHcSamples = mutableListOf<HeartRateRecord.Sample>()
        val recordVersion = runContext.syncVersion
        var previousSampleTimestamp: Instant? = null

        for (gbSample in validHRSamples) {
            val currentSampleTimestamp = Instant.ofEpochSecond(gbSample.timestamp.toLong())

            if (!isWithinSliceWriteRange(currentSampleTimestamp, sliceStartBoundary, sliceEndBoundary)) {
                continue
            }

            previousSampleTimestamp?.let { prevTs ->
                val newDay = ZonedDateTime.ofInstant(prevTs, offset).toLocalDate() != ZonedDateTime.ofInstant(
                    currentSampleTimestamp,
                    offset
                ).toLocalDate()
                val gapTooLong = currentSampleTimestamp.epochSecond - prevTs.epochSecond > 15 * 60 // 15 min gap
                val samplesFull = currentHcSamples.size >= MAX_SAMPLES_PER_HEART_RATE_RECORD

                if (newDay || gapTooLong || samplesFull) {
                    if (currentHcSamples.isNotEmpty()) {
                        val recordStartTime = currentHcSamples.first().time
                        var recordEndTime = currentHcSamples.last().time

                        if (recordEndTime == recordStartTime) { // Ensure duration is positive for HC
                            recordEndTime = recordEndTime.plusSeconds(1)
                        }

                        if (recordEndTime.isAfter(recordStartTime)) { // Should always be true after adjustment if currentHcSamples is not empty
                            LOG.debug(
                                "Creating HeartRateRecord for device '{}' from {} to {} with {} samples.",
                                deviceName,
                                recordStartTime,
                                recordEndTime,
                                currentHcSamples.size
                            )
                            heartRateRecordList.add(
                                HeartRateRecord(
                                    recordStartTime,
                                    offset.rules.getOffset(recordStartTime),
                                    recordEndTime,
                                    offset.rules.getOffset(recordEndTime),
                                    ArrayList(currentHcSamples),
                                    clientRecordMetadata(
                                        metadata,
                                        RecordType.HEART_RATE,
                                        recordStartTime.epochSecond,
                                        recordVersion
                                    )
                                )
                            )
                        } else {
                            LOG.warn("Skipping HeartRateRecord for device '$deviceName' from $recordStartTime to $recordEndTime due to invalid duration even after adjustment.")
                        }
                    }
                    currentHcSamples.clear()
                }
            }
            currentHcSamples.add(HeartRateRecord.Sample(currentSampleTimestamp, gbSample.heartRate.toLong()))
            previousSampleTimestamp = currentSampleTimestamp
        }

        if (currentHcSamples.isNotEmpty()) {
            val recordStartTime = currentHcSamples.first().time
            var recordEndTime = currentHcSamples.last().time
            if (recordEndTime == recordStartTime) { // Ensure duration is positive for HC
                recordEndTime = recordEndTime.plusSeconds(1)
            }

            if (recordEndTime.isAfter(recordStartTime)) {
                LOG.debug(
                    "Creating final HeartRateRecord for device '{}' from {} to {} with {} samples.",
                    deviceName,
                    recordStartTime,
                    recordEndTime,
                    currentHcSamples.size
                )
                heartRateRecordList.add(
                    HeartRateRecord(
                        recordStartTime,
                        offset.rules.getOffset(recordStartTime),
                        recordEndTime,
                        offset.rules.getOffset(recordEndTime),
                        ArrayList(currentHcSamples),
                        clientRecordMetadata(
                            metadata,
                            RecordType.HEART_RATE,
                            recordStartTime.epochSecond,
                            recordVersion
                        )
                    )
                )
            } else {
                LOG.warn("Skipping final HeartRateRecord for device '$deviceName' from $recordStartTime to $recordEndTime due to invalid duration even after adjustment.")
            }
        }

        if (heartRateRecordList.isEmpty()) {
            LOG.info("No valid HeartRateRecord(s) created for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary after processing ${validHRSamples.size} samples.")
            return SyncerStatistics(recordKind = RecordType.HEART_RATE)
        }

        LOG.info("Attempting to insert ${heartRateRecordList.size} HeartRateRecord(s) for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
        runContext.recordWriter.insertRecords(heartRateRecordList, healthConnectClient)

        LOG.info("Successfully inserted ${heartRateRecordList.size} HeartRateRecord(s) for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
        return SyncerStatistics(
            recordsSynced = heartRateRecordList.size,
            recordKind = RecordType.HEART_RATE,
            checkpoint = previousSampleTimestamp
        )
    }
}

/*  Copyright (C) 2025 Gideon Zenz, Thomas Kuehne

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
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Temperature
import androidx.health.connect.client.units.TemperatureDelta
import kotlinx.coroutines.CancellationException
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.TemperatureSample
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.*
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.ZoneId

private val LOG = LoggerFactory.getLogger(TemperatureSyncer::class.java)

private const val MIN_PLAUSIBLE_BODY_TEMP_C = 25.0
private const val MAX_PLAUSIBLE_BODY_TEMP_C = 45.0
private const val MIN_PLAUSIBLE_SKIN_TEMP_C = 15.0
private const val MAX_PLAUSIBLE_SKIN_TEMP_C = 45.0
private const val DEFAULT_SKIN_BASELINE_C = 33.0

internal object TemperatureSyncer {
    internal fun bodyTemperatureRecordMetadata(base: Metadata, timestamp: Long, version: Long): Metadata =
        clientRecordMetadata(
            Metadata.activelyRecorded(requireNotNull(base.device)),
            RecordType.BODY_TEMPERATURE,
            timestamp,
            version
        )

    internal fun skinTemperatureRecordMetadata(base: Metadata, startTimestamp: Long, version: Long): Metadata =
        clientRecordMetadata(base, RecordType.SKIN_TEMPERATURE, startTimestamp, version)

    internal suspend fun sync(
        slice: SyncSliceContext,
        baselineStore: TemperatureBaselineStore<SkinBaselineCalculator>,
        deviceLookup: HealthConnectDeviceLookup?,
        sampleReader: HealthConnectSampleReader
    ): SyncerStatistics = syncWithRunContext(
        slice.healthConnectClient,
        slice.gbDevice,
        slice.metadata,
        slice.runContext.zoneId,
        slice.sliceStartBoundary,
        slice.sliceEndBoundary,
        slice.grantedPermissions,
        slice.runContext,
        sampleReader,
        deviceLookup,
        baselineStore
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
        sampleReader: HealthConnectSampleReader,
        deviceLookup: HealthConnectDeviceLookup?,
        baselineStore: TemperatureBaselineStore<SkinBaselineCalculator>
    ): SyncerStatistics {
        val deviceName = gbDevice.aliasOrName
        val deviceAddress = gbDevice.address

        // Clean up cache for devices that no longer exist
        deviceLookup?.let { lookup ->
            cleanupStaleBaselines(baselineStore, lookup.allDevices().map { it.address }.toSet())
        }

        val canWriteBodyTemp = RecordType.BODY_TEMPERATURE.writePermissions.any { it in grantedPermissions }
        val canWriteSkinTemp = RecordType.SKIN_TEMPERATURE.writePermissions.any { it in grantedPermissions }

        if (!canWriteBodyTemp && !canWriteSkinTemp) {
            LOG.info("Skipping Temperature sync for device '$deviceName'; relevant permissions (Body, Skin) not granted.")
            return SyncerStatistics(recordsSynced = 0, recordsSkipped = 0, recordKind = RecordType.BODY_TEMPERATURE)
        }

        val samples: List<TemperatureSample> = try {
            sampleReader.temperatureSamples(
                gbDevice,
                sliceStartBoundary.toEpochMilli(),
                sliceEndBoundary.toEpochMilli()
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SyncException(
                kind = SyncFailureKind.DATA_UNAVAILABLE,
                message = "Error fetching temperature samples for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.",
                cause = e
            )
        }

        if (samples.isEmpty()) {
            LOG.info("No temperature samples found for device '$deviceName' in slice $sliceStartBoundary to $sliceEndBoundary.")
            return SyncerStatistics(recordsSynced = 0, recordsSkipped = 0, recordKind = RecordType.BODY_TEMPERATURE)
        }

        val bodySamples = samples.filter { it.temperatureType == TemperatureSample.TYPE_BODY }
        val skinSamples = samples.filter { it.temperatureType == TemperatureSample.TYPE_SKIN }
        LOG.info("Found ${samples.size} temperature samples for '$deviceName': ${bodySamples.size} body, ${skinSamples.size} skin, in slice $sliceStartBoundary to $sliceEndBoundary.")

        val recordsToInsert = mutableListOf<Record>()
        val recordVersion = runContext.syncVersion

        if (canWriteBodyTemp && bodySamples.isNotEmpty()) {
            LOG.info("Processing ${bodySamples.size} body temperature samples for '$deviceName'.")
            for (sample in bodySamples) {
                val sampleTemp = sample.temperature.toDouble()
                if (sampleTemp !in MIN_PLAUSIBLE_BODY_TEMP_C..MAX_PLAUSIBLE_BODY_TEMP_C || !sampleTemp.isFinite()) {
                    LOG.skipOutOfRange(
                        deviceName,
                        "BodyTemperature",
                        "${sample.temperature}°C",
                        "$MIN_PLAUSIBLE_BODY_TEMP_C..$MAX_PLAUSIBLE_BODY_TEMP_C °C"
                    )
                    continue
                }
                val timestamp = Instant.ofEpochMilli(sample.timestamp)
                if (isWithinSliceWriteRange(timestamp, sliceStartBoundary, sliceEndBoundary)) {
                    recordsToInsert.add(
                        BodyTemperatureRecord(
                            time = timestamp,
                            zoneOffset = offset.rules.getOffset(timestamp),
                            temperature = Temperature.celsius(sampleTemp),
                            measurementLocation = sample.temperatureLocation,
                            metadata = bodyTemperatureRecordMetadata(metadata, sample.timestamp, recordVersion)
                        )
                    )
                } else {
                    LOG.trace(
                        "Skipping Body Temperature sample for device '{}' at {} (value: {}°C) as it's outside the write range ({} - {}].",
                        deviceName,
                        timestamp,
                        sample.temperature,
                        sliceStartBoundary,
                        sliceEndBoundary
                    )
                }
            }
        } else if (bodySamples.isNotEmpty()) {
            LOG.info("Skipping BodyTemperatureRecord sync for ${bodySamples.size} samples for '$deviceName'; specific permission not granted.")
        }

        var totalRecordsSynced = 0
        val totalRecordsSkipped = 0

        if (canWriteSkinTemp && skinSamples.isNotEmpty()) {
            LOG.info("Processing ${skinSamples.size} skin temperature samples for '$deviceName'.")

            val baselineHelper = baselineStore.getOrPut(deviceAddress) {
                LOG.info("Creating new SkinBaselineHelper for device '$deviceName' ($deviceAddress).")
                SkinBaselineCalculator(deviceAddress, gbDevice, sampleReader)
            }
            val baselineForCurrentRecord = baselineHelper.baselineForDay(sliceStartBoundary)

            val validSkinSamplesInSlice = skinSamples.filter {
                val ts = Instant.ofEpochMilli(it.timestamp)
                val tempC = it.temperature.toDouble()
                (tempC in MIN_PLAUSIBLE_SKIN_TEMP_C..MAX_PLAUSIBLE_SKIN_TEMP_C) &&
                    isWithinSliceWriteRange(ts, sliceStartBoundary, sliceEndBoundary)
            }.sortedBy { it.timestamp }

            if (validSkinSamplesInSlice.isNotEmpty()) {
                val recordStartTime = Instant.ofEpochMilli(validSkinSamplesInSlice.first().timestamp)
                val recordEndTime = Instant.ofEpochMilli(validSkinSamplesInSlice.last().timestamp).plusSeconds(1)

                val deltas = skinDeltas(validSkinSamplesInSlice, baselineForCurrentRecord, deviceName)

                if (deltas.isNotEmpty()) {
                    recordsToInsert.add(
                        SkinTemperatureRecord(
                            startTime = recordStartTime,
                            startZoneOffset = offset.rules.getOffset(recordStartTime),
                            endTime = recordEndTime,
                            endZoneOffset = offset.rules.getOffset(recordEndTime),
                            deltas = deltas,
                            baseline = Temperature.celsius(baselineForCurrentRecord),
                            metadata = skinTemperatureRecordMetadata(
                                metadata,
                                recordStartTime.toEpochMilli(),
                                recordVersion
                            )
                        )
                    )
                }
            } else {
                LOG.info("No valid skin temperature samples (plausible and within slice) found for '$deviceName' in slice $sliceStartBoundary - $sliceEndBoundary.")
            }
        } else if (skinSamples.isNotEmpty()) {
            LOG.info("Skipping SkinTemperatureRecord sync for ${skinSamples.size} samples for '$deviceName'; specific permission not granted.")
        }

        if (recordsToInsert.isEmpty()) {
            LOG.info("No temperature records (Body/Skin) to insert for '$deviceName' in slice $sliceStartBoundary to $sliceEndBoundary after filtering and permission checks.")
            return SyncerStatistics(recordsSynced = 0, recordsSkipped = 0, recordKind = RecordType.BODY_TEMPERATURE)
        }

        LOG.info("Attempting to insert ${recordsToInsert.size} TemperatureRecord(s) (Body/Skin) for '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
        runContext.recordWriter.insertRecords(recordsToInsert, healthConnectClient)

        totalRecordsSynced += recordsToInsert.size

        LOG.info("Successfully inserted TemperatureRecord(s) (Body/Skin) for '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
        LOG.info("Temperature sync completed for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary. Total synced: $totalRecordsSynced")
        return buildStatistics(recordsToInsert, totalRecordsSkipped)
    }

    // Builds the slice result, including the checkpoint. The orchestrator only advances the
    // persisted sync cursor from that field; omitting it freezes the cursor and re-inserts the whole
    // span every run. Body records are point-in-time, skin records are intervals, so the cursor takes
    // the furthest forward edge of either kind.
    internal fun buildStatistics(insertedRecords: List<Record>, recordsSkipped: Int): SyncerStatistics {
        val latest = insertedRecords.mapNotNull {
            when (it) {
                is BodyTemperatureRecord -> it.time
                is SkinTemperatureRecord -> it.deltas.lastOrNull()?.time
                else -> null
            }
        }.maxOrNull()
        return SyncerStatistics(
            recordsSynced = insertedRecords.size,
            recordsSkipped = recordsSkipped,
            recordKind = RecordType.BODY_TEMPERATURE,
            checkpoint = latest
        )
    }

    /**
     * Health Connect stores each skin temperature as its difference from the record's baseline,
     * so readers get the temperature back as baseline + delta.
     */
    internal fun skinDeltas(
        samples: List<TemperatureSample>,
        baselineC: Double,
        deviceName: String
    ): List<SkinTemperatureRecord.Delta> {
        val deltas = mutableListOf<SkinTemperatureRecord.Delta>()
        for (sample in samples) {
            val deltaValue = sample.temperature.toDouble() - baselineC
            if (deltaValue !in -30.0..30.0 || !deltaValue.isFinite()) {
                LOG.skipOutOfRange(deviceName, "SkinTemperatureDelta", deltaValue, "-30..30 °C")
                continue
            }
            deltas.add(
                SkinTemperatureRecord.Delta(
                    time = Instant.ofEpochMilli(sample.timestamp),
                    delta = TemperatureDelta.celsius(deltaValue)
                )
            )
        }
        return deltas
    }


    /**
     * Cleans up baseline cache entries for devices that no longer exist.
     * This prevents memory leaks from accumulating helpers for removed devices.
     */
    private fun cleanupStaleBaselines(
        baselineStore: TemperatureBaselineStore<SkinBaselineCalculator>,
        currentDeviceAddresses: Set<String>
    ) {
        baselineStore.removeStale(currentDeviceAddresses).forEach { cachedAddress ->
            LOG.debug("Cleaned up baseline cache for removed device: {}", cachedAddress)
        }
    }
}

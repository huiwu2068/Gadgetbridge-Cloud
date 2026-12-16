/*  Copyright (C) 2026 Gadgetbridge contributors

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
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Length
import kotlinx.coroutines.CancellationException
import nodomain.freeyourgadget.gadgetbridge.entities.BaseActivitySummary
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.ActivityPoint
import nodomain.freeyourgadget.gadgetbridge.model.ActivitySample
import nodomain.freeyourgadget.gadgetbridge.model.ActivitySummaryData
import nodomain.freeyourgadget.gadgetbridge.model.ActivitySummaryEntries
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.*
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Owns per-workout distance IDs, stale-record removal, and the distance journal. */
internal object WorkoutDistanceService {
    private val log = LoggerFactory.getLogger(WorkoutDistanceService::class.java)
    private const val MAX_WORKOUT_DISTANCE_METERS = 1_000_000.0

    internal fun distanceWindows(
        workouts: List<BaseActivitySummary>,
        hasActivityPointDistance: (BaseActivitySummary) -> Boolean = { false }
    ): List<WorkoutWindow> = workouts
        .filter {
            WorkoutSyncPlanner.isSyncedWorkout(it) &&
                (isValidSummaryDistanceMeters(summaryDistanceMeters(it)) || hasActivityPointDistance(it))
        }
        .map { WorkoutWindow(it.startTime.toInstant(), it.endTime.toInstant()) }

    internal fun activityPointDistanceRecordIdsToReplace(
        device: Device,
        activityPoints: List<ActivityPoint>,
        window: WorkoutWindow
    ): List<String> = activityPoints.flatMap { point ->
        val pointTime = point.time?.toInstant() ?: return@flatMap emptyList()
        if (pointTime.isBefore(window.start) || pointTime.isAfter(window.end)) return@flatMap emptyList()
        listOf(
            distanceClientRecordId(device, minuteBucketEnd(pointTime.epochSecond)),
            distanceActivityPointClientRecordId(device, pointTime.toEpochMilli())
        )
    }.plus(distanceActivityPointClientRecordId(device, window.end.toEpochMilli())).distinct()

    internal fun workoutDistanceRecordIdsToReplace(
        device: Device,
        activityPoints: List<ActivityPoint>,
        window: WorkoutWindow,
        workoutId: Long,
        replaceSummaryRecord: Boolean,
        previouslyExportedPointRecordIds: Collection<String> = emptyList()
    ): List<String> {
        val summaryRecordIds = if (replaceSummaryRecord) {
            listOf(WorkoutSyncerUtils.workoutClientRecordId(WorkoutSyncerUtils.RECORD_TYPE_DISTANCE, workoutId))
        } else {
            emptyList()
        }
        return (activityPointDistanceRecordIdsToReplace(device, activityPoints, window) +
            previouslyExportedPointRecordIds + summaryRecordIds).distinct()
    }

    internal suspend fun addWorkoutDistanceRecord(
        healthConnectClient: HealthConnectClient,
        device: GBDevice,
        workout: BaseActivitySummary,
        window: WorkoutWindow,
        activityPoints: List<ActivityPoint>,
        zoneId: ZoneId,
        startOffset: ZoneOffset,
        endOffset: ZoneOffset,
        metadata: Metadata,
        workoutId: Long,
        recordVersion: Long,
        grantedPermissions: Set<String>,
        recordsToInsert: MutableList<Record>,
        sampleReader: HealthConnectSampleReader,
        distanceJournal: WorkoutDistanceRecordJournal
    ) {
        val deviceName = device.aliasOrName
        if (RecordType.WORKOUT_DISTANCE.writePermissions.none { it in grantedPermissions } || !window.end.isAfter(window.start)) return

        val pointDistanceRecords = DistanceSyncer.buildActivityPointRecords(
            activityPoints, window, zoneId, metadata, deviceName, recordVersion
        )
        val distanceMeters = summaryDistanceMeters(workout)
        val hasValidSummaryDistance = isValidSummaryDistanceMeters(distanceMeters)
        val samples = if (device.deviceCoordinator.supportsActivityDistance(device)) {
            try {
                sampleReader.activitySamples(device, window.start.epochSecond.toInt(), window.end.epochSecond.toInt())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw SyncException(
                    kind = SyncFailureKind.DATA_UNAVAILABLE,
                    message = "Error loading activity samples for workout at ${window.start} on device '$deviceName'.",
                    cause = e
                )
            }
        } else {
            emptyList()
        }

        metadata.device?.let { healthConnectDevice ->
            val previouslyExportedPointRecordIds = distanceJournal.workoutDistanceRecordIds(workoutId)
            val staleIds = (
                samplesInWindow(samples, window).map {
                    distanceClientRecordId(
                        healthConnectDevice,
                        minuteBucketEnd(it.timestamp.toLong())
                    )
                } +
                    workoutDistanceRecordIdsToReplace(
                        healthConnectDevice,
                        activityPoints,
                        window,
                        workoutId,
                        replaceSummaryRecord = pointDistanceRecords.isNotEmpty() || !hasValidSummaryDistance,
                        previouslyExportedPointRecordIds = previouslyExportedPointRecordIds
                    )
                ).distinct()
            val deletionSucceeded = WorkoutPublisher.deleteStaleDistanceRecords(
                healthConnectClient,
                staleIds,
                window.start,
                deviceName
            )
            val currentPointRecordIds = pointDistanceRecords.mapNotNullTo(HashSet()) { it.metadata.clientRecordId }
            val pointRecordIdsToKeep = if (deletionSucceeded) {
                currentPointRecordIds
            } else {
                previouslyExportedPointRecordIds + currentPointRecordIds
            }
            distanceJournal.storeWorkoutDistanceRecordIds(workoutId, pointRecordIdsToKeep)
        }

        if (pointDistanceRecords.isNotEmpty()) {
            recordsToInsert.addAll(pointDistanceRecords)
            log.debug(
                "Added {} DistanceRecord(s) from activity-point distance changes for workout at {} for device '{}'.",
                pointDistanceRecords.size,
                window.start,
                deviceName
            )
            return
        }
        if (!hasValidSummaryDistance) return

        recordsToInsert.add(
            DistanceRecord(
                startTime = window.start,
                startZoneOffset = startOffset,
                endTime = window.end,
                endZoneOffset = endOffset,
                distance = Length.meters(distanceMeters),
                metadata = WorkoutSyncerUtils.workoutRecordMetadata(
                    metadata,
                    WorkoutSyncerUtils.RECORD_TYPE_DISTANCE,
                    workoutId,
                    recordVersion
                )
            )
        )
        log.debug(
            "Added DistanceRecord ({} meters) for workout at {} for device '{}'.",
            distanceMeters,
            window.start,
            deviceName
        )
    }

    private fun samplesInWindow(samples: List<ActivitySample>, window: WorkoutWindow): List<ActivitySample> =
        samples.filter { window.overlapsMinuteEndingAt(Instant.ofEpochSecond(minuteBucketEnd(it.timestamp.toLong()))) }

    private fun summaryDistanceMeters(workout: BaseActivitySummary): Double =
        summaryDistanceMeters(workout.summaryData?.let {
            try {
                ActivitySummaryData.fromJson(it)
            } catch (e: Exception) {
                log.warn("Failed to parse summary distance for workout {}.", workout.id, e)
                null
            }
        })

    internal fun summaryDistanceMeters(summaryData: ActivitySummaryData?): Double =
        try {
            summaryData
                ?.getNumber(ActivitySummaryEntries.DISTANCE_METERS, 0.0)
                ?.toDouble() ?: 0.0
        } catch (e: Exception) {
            log.warn("Failed to read summary distance.", e)
            0.0
        }

    private fun isValidSummaryDistanceMeters(distanceMeters: Double): Boolean =
        distanceMeters.isFinite() && distanceMeters > 0.0 && distanceMeters <= MAX_WORKOUT_DISTANCE_METERS
}

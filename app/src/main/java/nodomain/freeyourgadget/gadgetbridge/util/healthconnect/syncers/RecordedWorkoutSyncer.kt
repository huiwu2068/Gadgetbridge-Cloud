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

import android.annotation.SuppressLint
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.Record
import kotlinx.coroutines.CancellationException
import nodomain.freeyourgadget.gadgetbridge.entities.BaseActivitySummary
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.ActivityKind
import nodomain.freeyourgadget.gadgetbridge.model.ActivityPoint
import nodomain.freeyourgadget.gadgetbridge.model.ActivityTrack
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.*
import org.slf4j.LoggerFactory
import java.time.Instant

private val LOG = LoggerFactory.getLogger(RecordedWorkoutSyncer::class.java)

/** Time span of a recorded workout whose summary distance is written as one session-wide DistanceRecord. */
internal data class WorkoutWindow(val start: Instant, val end: Instant) {
    /** Whether the one-minute activity sample ending at [endTs] overlaps this workout. */
    fun overlapsMinuteEndingAt(endTs: Instant): Boolean =
        endTs.isAfter(start) && endTs.minusSeconds(60).isBefore(end)
}

/**
 * Syncs workouts from BaseActivitySummary for devices that support activity tracks.
 * This provides accurate workout data with GPS, detailed metrics, etc.
 *
 * Use this syncer for devices where coordinator.supportsActivityTracks() returns true.
 */
@SuppressLint("RestrictedApi")
internal object RecordedWorkoutSyncer {

    internal suspend fun sync(
        slice: SyncSliceContext,
        workoutRepository: HealthConnectWorkoutRepository,
        userSettings: HealthConnectUserSettings,
        sampleReader: HealthConnectSampleReader,
        distanceRecordJournal: WorkoutDistanceRecordJournal,
        workoutFailureRepository: HealthConnectWorkoutFailureRepository,
        stringProvider: HealthConnectStringProvider
    ): SyncerStatistics {
        val healthConnectClient = slice.healthConnectClient
        val gbDevice = slice.gbDevice
        val metadata = slice.metadata
        val zoneId = slice.runContext.zoneId
        val sliceStartBoundary = slice.sliceStartBoundary
        val sliceEndBoundary = slice.sliceEndBoundary
        val grantedPermissions = slice.grantedPermissions
        val runContext = slice.runContext

        val deviceName = gbDevice.aliasOrName

        val useDetailedSync = userSettings.detailedWorkoutSyncEnabled()

        // Permission Check for ExerciseSessionRecord
        if (HealthPermission.getWritePermission(ExerciseSessionRecord::class) !in grantedPermissions) {
            LOG.info("Skipping Recorded Workout sync for device '$deviceName'; ExerciseSessionRecord permission not granted.")
            return SyncerStatistics(reportCategory = ReportCategory.WORKOUT)
        }

        // Query BaseActivitySummary from database
        val workouts = workoutRepository.findWorkouts(gbDevice, sliceStartBoundary, sliceEndBoundary)

        if (workouts.isEmpty()) {
            LOG.info("No workouts found in database for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
            return SyncerStatistics(reportCategory = ReportCategory.WORKOUT)
        }

        LOG.info("Found ${workouts.size} workout(s) from BaseActivitySummary for device '$deviceName' in slice: $sliceStartBoundary to $sliceEndBoundary.")

        workoutRepository.parseWorkoutSummaries(workouts, gbDevice)

        var workoutsProcessedInThisSlice = 0
        var syncedRecordCount = 0
        val workoutFailures = mutableListOf<Throwable>()
        var latestWorkoutEndTs: Instant? = null

        for (workout in workouts) {
            try {
                val workoutStartInstant = workout.startTime.toInstant()
                val workoutEndInstant = workout.endTime.toInstant()
                val activityKind = ActivityKind.fromCode(workout.activityKind)

                if (!WorkoutSyncPlanner.isSyncedWorkout(workout)) {
                    LOG.debug(
                        "Skipping workout for device '{}' (Type: {}, Start: {}, End: {}): invalid span or non-exercise kind.",
                        deviceName, activityKind, workoutStartInstant, workoutEndInstant
                    )
                    continue
                }
                val workoutId = workout.id
                if (workoutId == null) {
                    LOG.warn(
                        "Skipping workout for device '{}' at {} because it has no database id.",
                        deviceName,
                        workoutStartInstant
                    )
                    continue
                }

                workoutsProcessedInThisSlice++
                LOG.info("Processing workout for device '$deviceName' (Type: ${workout.activityKind}, Start: $workoutStartInstant, End: $workoutEndInstant).")

                val startOffset = zoneId.rules.getOffset(workoutStartInstant)
                val endOffset = zoneId.rules.getOffset(workoutEndInstant)
                val recordVersion = runContext.syncVersion

                val recordsToInsert = mutableListOf<Record>()
                val exerciseType = WorkoutSyncerUtils.mapActivityKindToExerciseType(activityKind)

                val needsTrackForSets = WorkoutSyncerUtils.usesSetSegments(exerciseType)
                val loadedActivityTrack = if (useDetailedSync || needsTrackForSets) {
                    workoutRepository.loadActivityTrack(workout, gbDevice)
                } else {
                    null
                }
                val loadedTrack = loadedActivityTrack?.let { LoadedTrack(it, it.allPoints) }
                val activityPoints = loadedTrack?.points

                val processingMode = WorkoutSyncPlanner.processingMode(
                    useDetailedSync,
                    loadedTrack != null && !activityPoints.isNullOrEmpty()
                )
                val buildContext = WorkoutBuildContext(
                    workout = workout,
                    activityTrack = loadedTrack?.track,
                    activityPoints = activityPoints.orEmpty(),
                    sets = loadedTrack?.track?.sets.orEmpty(),
                    startTime = workoutStartInstant,
                    endTime = workoutEndInstant,
                    startOffset = startOffset,
                    endOffset = endOffset,
                    metadata = metadata,
                    workoutId = workoutId,
                    recordVersion = recordVersion,
                    grantedPermissions = grantedPermissions,
                    device = gbDevice,
                    activityKind = activityKind,
                    exerciseType = exerciseType,
                    stringProvider = stringProvider,
                    zoneId = zoneId
                )
                val workoutRecords = when (processingMode) {
                    WorkoutProcessingMode.DETAILED -> {
                        val detailedPoints = requireNotNull(activityPoints)
                        LOG.info("Using detailed sync with ${detailedPoints.size} activity points for workout (Type: ${activityKind}, Start: $workoutStartInstant).")
                        correctElevation(workout, gbDevice, detailedPoints, workoutRepository)
                        WorkoutRecordBuilder.buildDetailed(buildContext)
                    }

                    WorkoutProcessingMode.AGGREGATE -> {
                        if (useDetailedSync) {
                            LOG.info("No track file or no activity points for workout, falling back to aggregate data.")
                        }
                        WorkoutRecordBuilder.buildAggregate(buildContext)
                    }
                }
                recordsToInsert.addAll(workoutRecords)

                WorkoutDistanceService.addWorkoutDistanceRecord(
                    healthConnectClient,
                    gbDevice,
                    workout,
                    WorkoutWindow(workoutStartInstant, workoutEndInstant),
                    activityPoints.orEmpty(),
                    zoneId,
                    startOffset,
                    endOffset,
                    metadata,
                    workoutId,
                    recordVersion,
                    grantedPermissions,
                    recordsToInsert,
                    sampleReader,
                    distanceRecordJournal
                )

                if (!WorkoutPublisher.publish(
                        recordsToInsert,
                        healthConnectClient,
                        workout.id,
                        runContext,
                        workoutFailureRepository
                    )
                ) {
                    LOG.warn("No records were created for workout (Type: ${activityKind}, Start: $workoutStartInstant) for device '$deviceName'. This should not happen.")
                    continue
                }

                LOG.info("Successfully inserted ${recordsToInsert.size} record(s) for workout (Type: ${activityKind}, Start: $workoutStartInstant) for device '$deviceName'.")
                syncedRecordCount += recordsToInsert.size
                val currentEnd = workoutEndInstant
                if (latestWorkoutEndTs == null || currentEnd.isAfter(latestWorkoutEndTs)) {
                    latestWorkoutEndTs = currentEnd
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LOG.error("Error processing workout for device '$deviceName'", e)
                workoutFailures.add(e)
                workoutFailureRepository.recordFailure(
                    summaryId = workout.id ?: continue,
                    deviceId = workout.deviceId,
                    timestampMillis = runContext.clock.millis(),
                    error = e.message ?: e.javaClass.simpleName
                )
                // Continue with next workout instead of failing entire sync
            }
        }

        if (workoutsProcessedInThisSlice == 0 && workouts.isNotEmpty()) {
            LOG.info("No workouts were processed for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary (e.g., all invalid).")
        } else if (workoutsProcessedInThisSlice > 0) {
            LOG.info("Finished processing $workoutsProcessedInThisSlice workout(s) for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
        }

        if (syncedRecordCount == 0) {
            LOG.info("No valid ExerciseSessionRecord(s) created for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
            return SyncerStatistics(
                reportCategory = ReportCategory.WORKOUT,
                failures = workoutFailures
            )
        }

        LOG.info("Successfully inserted $syncedRecordCount ExerciseSessionRecord(s) for device '$deviceName' for slice $sliceStartBoundary to $sliceEndBoundary.")
        return SyncerStatistics(
            recordsSynced = syncedRecordCount,
            reportCategory = ReportCategory.WORKOUT,
            checkpoint = latestWorkoutEndTs,
            failures = workoutFailures
        )
    }

    internal fun shouldLoadActivityTrack(workout: BaseActivitySummary, useDetailedSync: Boolean): Boolean {
        val activityKind = ActivityKind.fromCode(workout.activityKind)
        val exerciseType = WorkoutSyncerUtils.mapActivityKindToExerciseType(activityKind)
        return useDetailedSync || WorkoutSyncerUtils.usesSetSegments(exerciseType)
    }


    private data class LoadedTrack(val track: ActivityTrack, val points: List<ActivityPoint>)

    private suspend fun correctElevation(
        workout: BaseActivitySummary,
        device: GBDevice,
        points: List<ActivityPoint>,
        workoutRepository: HealthConnectWorkoutRepository
    ) {
        // Altitude from imported elevation tiles replaces what the device recorded, and so does
        // the elevation gained read from the summary below
        workoutRepository.correctElevation(workout, device, points)
    }


}

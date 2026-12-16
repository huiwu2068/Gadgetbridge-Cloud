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
package nodomain.freeyourgadget.gadgetbridge.util.healthconnect

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.Record
import kotlinx.coroutines.CancellationException
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers.WorkoutSyncerUtils
import org.slf4j.LoggerFactory
import java.util.*
import kotlin.reflect.KClass

internal class WorkoutRecordDeleter(
    private val healthConnectClient: HealthConnectClient,
    private val distanceRecordJournal: WorkoutDistanceRecordJournal
) {
    private val log = LoggerFactory.getLogger(WorkoutRecordDeleter::class.java)

    internal suspend fun delete(
        grantedPermissions: Set<String>,
        snapshot: WorkoutSummarySnapshot
    ): WorkoutRecordDeletionResult {
        var deletedAnyRecord = false
        val failedRecordTypes = mutableListOf<String>()
        val childRecordTypes = WorkoutSyncerUtils.WORKOUT_RECORD_TYPES
            .filter { it.kind != WorkoutSyncerUtils.RECORD_TYPE_SESSION }

        for (recordType in childRecordTypes) {
            if (recordType.kind.writePermissions.none { it in grantedPermissions }) {
                log.debug(
                    "Skipping Health Connect {} deletion for workout {}: permission not granted.",
                    recordType.recordClass.simpleName,
                    snapshot.summaryId
                )
                continue
            }

            when (
                deleteRecordByClientRecordId(
                    recordClass = recordType.recordClass,
                    recordKind = recordType.kind,
                    snapshot = snapshot
                )
            ) {
                ClientRecordDeleteResult.DELETED -> deletedAnyRecord = true
                ClientRecordDeleteResult.NOT_FOUND -> Unit
                ClientRecordDeleteResult.FAILED -> failedRecordTypes.add(
                    recordType.recordClass.simpleName ?: recordType.kind.name
                )
            }
        }

        val journaledDistanceRecordIds = distanceRecordJournal.workoutDistanceRecordIds(snapshot.summaryId)
        if (journaledDistanceRecordIds.isNotEmpty()) {
            when (deleteJournaledDistanceRecords(grantedPermissions, snapshot, journaledDistanceRecordIds)) {
                ClientRecordDeleteResult.DELETED -> deletedAnyRecord = true
                ClientRecordDeleteResult.NOT_FOUND -> Unit
                ClientRecordDeleteResult.FAILED -> failedRecordTypes.add(
                    DistanceRecord::class.simpleName ?: RecordType.WORKOUT_DISTANCE.name
                )
            }
        }

        if (failedRecordTypes.isNotEmpty()) {
            log.warn(
                "Skipping Health Connect ExerciseSessionRecord deletion for workout {} because some child records could not be deleted.",
                snapshot.summaryId
            )
            return WorkoutRecordDeletionResult.Failed(failedRecordTypes)
        }

        if (journaledDistanceRecordIds.isNotEmpty()) {
            try {
                distanceRecordJournal.storeWorkoutDistanceRecordIds(snapshot.summaryId, emptySet())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn(
                    "Failed to clear journaled Health Connect distance record IDs for workout {}.",
                    snapshot.summaryId,
                    e
                )
                return WorkoutRecordDeletionResult.Failed(
                    listOf(DistanceRecord::class.simpleName ?: RecordType.WORKOUT_DISTANCE.name),
                    e
                )
            }
        }

        return when (deleteExerciseSessionByClientRecordId(grantedPermissions, snapshot)) {
            ClientRecordDeleteResult.DELETED -> WorkoutRecordDeletionResult.Deleted
            ClientRecordDeleteResult.NOT_FOUND -> if (deletedAnyRecord) {
                WorkoutRecordDeletionResult.Deleted
            } else {
                WorkoutRecordDeletionResult.NotFound
            }

            ClientRecordDeleteResult.FAILED -> WorkoutRecordDeletionResult.Failed(
                listOf(ExerciseSessionRecord::class.simpleName ?: "ExerciseSessionRecord")
            )
        }
    }

    private suspend fun deleteExerciseSessionByClientRecordId(
        grantedPermissions: Set<String>,
        snapshot: WorkoutSummarySnapshot
    ): ClientRecordDeleteResult {
        if (RecordType.WORKOUT_SESSION.writePermissions.none { it in grantedPermissions }) {
            return ClientRecordDeleteResult.NOT_FOUND
        }

        return deleteRecordByClientRecordId(
            recordClass = ExerciseSessionRecord::class,
            recordKind = WorkoutSyncerUtils.RECORD_TYPE_SESSION,
            snapshot = snapshot
        )
    }

    private suspend fun deleteRecordByClientRecordId(
        recordClass: KClass<out Record>,
        recordKind: RecordType,
        snapshot: WorkoutSummarySnapshot
    ): ClientRecordDeleteResult {
        val clientRecordIds = buildList {
            add(WorkoutSyncerUtils.workoutClientRecordId(recordKind, snapshot.summaryId))
            if (recordKind in WorkoutSyncerUtils.WORKOUT_METRIC_CHUNK_RECORD_TYPES) {
                WorkoutSyncerUtils.workoutMetricChunkWindowStarts(snapshot.startTime, snapshot.endTime)
                    .forEach { windowStartEpochSeconds ->
                        add(
                            WorkoutSyncerUtils.workoutMetricChunkClientRecordId(
                                recordKind,
                                snapshot.summaryId,
                                windowStartEpochSeconds
                            )
                        )
                    }
            }
        }.distinct()
        return deleteRecordsByClientRecordIds(recordClass, clientRecordIds, snapshot.summaryId)
    }

    private suspend fun deleteJournaledDistanceRecords(
        grantedPermissions: Set<String>,
        snapshot: WorkoutSummarySnapshot,
        clientRecordIds: Set<String>
    ): ClientRecordDeleteResult {
        if (RecordType.WORKOUT_DISTANCE.writePermissions.none { it in grantedPermissions }) {
            log.warn(
                "Cannot delete journaled Health Connect DistanceRecords for workout {}: permission not granted.",
                snapshot.summaryId
            )
            return ClientRecordDeleteResult.FAILED
        }
        return deleteRecordsByClientRecordIds(
            DistanceRecord::class,
            clientRecordIds.sorted(),
            snapshot.summaryId
        )
    }

    private suspend fun deleteRecordsByClientRecordIds(
        recordClass: KClass<out Record>,
        clientRecordIds: List<String>,
        workoutId: Long
    ): ClientRecordDeleteResult {
        try {
            healthConnectClient.deleteRecords(
                recordClass,
                recordIdsList = emptyList(),
                clientRecordIdsList = clientRecordIds
            )
            log.debug(
                "Deleted Health Connect {} with clientRecordIds={} for workout {}.",
                recordClass.simpleName,
                clientRecordIds,
                workoutId
            )
            return ClientRecordDeleteResult.DELETED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isMissingRecordIdentifierException(e)) {
                log.debug(
                    "No Health Connect {} found with clientRecordIds={} for workout {}; treating as already absent.",
                    recordClass.simpleName,
                    clientRecordIds,
                    workoutId
                )
                return ClientRecordDeleteResult.NOT_FOUND
            }
            log.warn(
                "Failed to delete Health Connect {} with clientRecordIds={} for workout {}.",
                recordClass.simpleName,
                clientRecordIds,
                workoutId,
                e
            )
            return ClientRecordDeleteResult.FAILED
        }
    }

    private fun isMissingRecordIdentifierException(e: Exception): Boolean {
        val message = generateSequence(e as Throwable?) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase(Locale.ROOT)

        return listOf(
            "not found",
            "not exist",
            "does not exist",
            "doesn't exist",
            "non-existing",
            "non existing",
            "no record",
            "invalid uid",
            "invalid identifier",
            "invalid id"
        ).any { it in message }
    }

    private enum class ClientRecordDeleteResult {
        DELETED,
        NOT_FOUND,
        FAILED
    }
}

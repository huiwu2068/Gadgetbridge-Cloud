package nodomain.freeyourgadget.gadgetbridge.util.healthconnect

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.aggregate.AggregationResult
import androidx.health.connect.client.aggregate.AggregationResultGroupedByDuration
import androidx.health.connect.client.aggregate.AggregationResultGroupedByPeriod
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.response.ChangesResponse
import androidx.health.connect.client.response.InsertRecordsResponse
import androidx.health.connect.client.response.ReadRecordResponse
import androidx.health.connect.client.response.ReadRecordsResponse
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers.WorkoutSyncerUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.reflect.KClass

class WorkoutRecordDeletionTest {
    @Test
    fun deleteWorkoutFromHealthConnect_deletesExactIdsAndNeverRangeDeletes() = runBlocking {
        val client = CapturingClient()
        val snapshot = testSnapshot()

        val result = WorkoutRecordDeleter(client, TestHealthConnectSettings()).delete(allWorkoutPermissions(), snapshot)

        assertEquals(WorkoutRecordDeletionResult.Deleted, result)

        assertEquals(WorkoutSyncerUtils.WORKOUT_RECORD_TYPES.size, client.idDeletes.size)
        assertEquals(expectedDeleteOrder(), client.idDeletes.map { it.recordType })
        for (recordType in WorkoutSyncerUtils.WORKOUT_RECORD_TYPES) {
            val delete = client.idDeletes.single { it.recordType == recordType.recordClass }
            assertTrue(delete.recordIds.isEmpty())
            assertEquals(expectedDeleteIds(recordType.kind, snapshot), delete.clientRecordIds)
            assertEquals(
                if (recordType.kind in WorkoutSyncerUtils.WORKOUT_METRIC_CHUNK_RECORD_TYPES) 4 else 1,
                delete.clientRecordIds.size
            )
        }

        assertTrue(client.rangeDeletes.isEmpty())
    }

    @Test
    fun deleteWorkoutFromHealthConnect_derivesOnlyChunkIdsInsideCurrentBounds() = runBlocking {
        val snapshot = testSnapshot().copy(endTime = testSnapshot().startTime.plusSeconds(61))
        val client = CapturingClient()

        WorkoutRecordDeleter(client, TestHealthConnectSettings()).delete(allWorkoutPermissions(), snapshot)

        val heartRateDelete = client.idDeletes.single { it.recordType == HeartRateRecord::class }
        assertEquals(
            listOf(
                WorkoutSyncerUtils.workoutClientRecordId(WorkoutSyncerUtils.RECORD_TYPE_HEART_RATE, snapshot.summaryId),
                WorkoutSyncerUtils.workoutMetricChunkClientRecordId(
                    WorkoutSyncerUtils.RECORD_TYPE_HEART_RATE,
                    snapshot.summaryId,
                    snapshot.startTime.epochSecond
                ),
                WorkoutSyncerUtils.workoutMetricChunkClientRecordId(
                    WorkoutSyncerUtils.RECORD_TYPE_HEART_RATE,
                    snapshot.summaryId,
                    snapshot.startTime.epochSecond + WorkoutSyncerUtils.METRIC_CHUNK_INTERVAL_SECONDS
                )
            ),
            heartRateDelete.clientRecordIds
        )
        assertTrue(
            heartRateDelete.clientRecordIds.none {
                it == WorkoutSyncerUtils.workoutMetricChunkClientRecordId(
                    WorkoutSyncerUtils.RECORD_TYPE_HEART_RATE,
                    snapshot.summaryId,
                    snapshot.startTime.epochSecond + 2 * WorkoutSyncerUtils.METRIC_CHUNK_INTERVAL_SECONDS
                )
            }
        )
        assertTrue(client.rangeDeletes.isEmpty())
    }

    @Test
    fun deleteWorkoutFromHealthConnect_missingSessionIdDoesNotFallBackToRangeDelete() = runBlocking {
        val client = CapturingClient(
            idDeleteFailures = mapOf(
                ExerciseSessionRecord::class to IllegalArgumentException("No records found for clientRecordId")
            )
        )

        WorkoutRecordDeleter(client, TestHealthConnectSettings()).delete(allWorkoutPermissions(), testSnapshot())

        assertEquals(expectedDeleteOrder(), client.idDeletes.map { it.recordType })
        assertTrue(client.rangeDeletes.isEmpty())
    }

    @Test
    fun deleteWorkoutFromHealthConnect_deletesSessionWhenChildPermissionMissing() = runBlocking {
        val client = CapturingClient()
        val grantedPermissions = setOf(HealthPermission.getWritePermission(ExerciseSessionRecord::class))

        WorkoutRecordDeleter(client, TestHealthConnectSettings()).delete(grantedPermissions, testSnapshot())

        // Some child types (e.g. cadence) share the exercise write permission with the session.
        val expected = expectedDeleteOrder().filter { recordClass ->
            WorkoutSyncerUtils.WORKOUT_RECORD_TYPES
                .single { it.recordClass == recordClass }
                .kind.writePermissions.any { it in grantedPermissions }
        }
        assertTrue(expected.size < WorkoutSyncerUtils.WORKOUT_RECORD_TYPES.size)
        assertEquals(expected, client.idDeletes.map { it.recordType })
        assertEquals(ExerciseSessionRecord::class, client.idDeletes.last().recordType)
        assertTrue(client.rangeDeletes.isEmpty())
    }

    @Test
    fun deleteWorkoutFromHealthConnect_missingChildRecordDoesNotKeepSession() = runBlocking {
        val client = CapturingClient(
            idDeleteFailures = mapOf(
                PowerRecord::class to IllegalArgumentException("No records found for clientRecordId")
            )
        )

        WorkoutRecordDeleter(client, TestHealthConnectSettings()).delete(allWorkoutPermissions(), testSnapshot())

        assertEquals(expectedDeleteOrder(), client.idDeletes.map { it.recordType })
        assertTrue(client.rangeDeletes.isEmpty())
    }

    @Test
    fun deleteWorkoutFromHealthConnect_childFailureKeepsSessionAndAttemptsChildrenFirst() = runBlocking {
        val client = CapturingClient(
            idDeleteFailures = mapOf(
                HeartRateRecord::class to IllegalStateException("Health Connect delete failed")
            )
        )

        val result = WorkoutRecordDeleter(client, TestHealthConnectSettings()).delete(allWorkoutPermissions(), testSnapshot())

        assertTrue(result is WorkoutRecordDeletionResult.Failed)
        assertTrue((result as WorkoutRecordDeletionResult.Failed).recordTypes.contains("HeartRateRecord"))
        assertEquals(expectedChildDeleteOrder(), client.idDeletes.map { it.recordType })
        assertTrue(client.idDeletes.none { it.recordType == ExerciseSessionRecord::class })
        assertTrue(client.rangeDeletes.isEmpty())
    }

    @Test
    fun `given a delete cancellation when deleting a workout then cancellation propagates unchanged`() = runBlocking {
        val cancellation = CancellationException("Worker stopped")
        val client = CapturingClient(idDeleteFailures = mapOf(HeartRateRecord::class to cancellation))

        val thrown = try {
            WorkoutRecordDeleter(client, TestHealthConnectSettings()).delete(allWorkoutPermissions(), testSnapshot())
            null
        } catch (e: CancellationException) {
            e
        }

        assertSame(cancellation, thrown)
        assertEquals(1, client.idDeletes.size)
    }

    @Test
    fun `given all client record ids are absent when deleting then outcome is not found`() = runBlocking {
        val client = CapturingClient(
            idDeleteFailures = WorkoutSyncerUtils.WORKOUT_RECORD_TYPES.associate { recordType ->
                recordType.recordClass to IllegalArgumentException("No records found for clientRecordId")
            }
        )

        val result = WorkoutRecordDeleter(client, TestHealthConnectSettings()).delete(allWorkoutPermissions(), testSnapshot())

        assertEquals(WorkoutRecordDeletionResult.NotFound, result)
        assertTrue(client.rangeDeletes.isEmpty())
    }

    @Test
    fun `deletion use case reports unavailable client without hiding the outcome`() = runBlocking {
        val settings = TestHealthConnectSettings()
        val useCase = WorkoutDeletionUseCase(
            clientFactory = HealthConnectClientFactory { null },
            userSettings = settings,
            permissionStore = settings,
            distanceRecordJournal = settings
        )

        val result = useCase.delete(listOf(testSnapshot()))

        assertEquals(WorkoutDeletionResult.Skipped(WorkoutDeletionResult.SkipReason.CLIENT_UNAVAILABLE), result)
    }

    @Test
    fun `deletion use case returns partial batch failures`() = runBlocking {
        val settings = TestHealthConnectSettings().apply { grantedPermissions = allWorkoutPermissions() }
        val client = CapturingClient(
            idDeleteFailures = mapOf(HeartRateRecord::class to IllegalStateException("Health Connect delete failed"))
        )
        val useCase = WorkoutDeletionUseCase(
            clientFactory = HealthConnectClientFactory { client },
            userSettings = settings,
            permissionStore = settings,
            distanceRecordJournal = settings
        )

        val result = useCase.delete(listOf(testSnapshot(), testSnapshot().copy(summaryId = 43L)))

        assertTrue(result is WorkoutDeletionResult.Failed)
        assertEquals(2, (result as WorkoutDeletionResult.Failed).failures.size)
        assertEquals(0, result.deletedCount)
    }

    @Test
    fun `deletion use case deletes journaled distance ids before the session and clears the journal`() = runBlocking {
        val settings = TestHealthConnectSettings().apply { grantedPermissions = allWorkoutPermissions() }
        val journaledIds = setOf("gb-distance-track-point-123", "gb-distance-track-point-456")
        settings.storeWorkoutDistanceRecordIds(42L, journaledIds)
        val client = CapturingClient()
        val useCase = WorkoutDeletionUseCase(
            clientFactory = HealthConnectClientFactory { client },
            userSettings = settings,
            permissionStore = settings,
            distanceRecordJournal = settings
        )

        val result = useCase.delete(listOf(testSnapshot()))

        assertEquals(WorkoutDeletionResult.Deleted(1), result)
        val journaledDistanceDelete = client.idDeletes.single { it.clientRecordIds == journaledIds.sorted() }
        assertEquals(DistanceRecord::class, journaledDistanceDelete.recordType)
        assertTrue(client.idDeletes.indexOf(journaledDistanceDelete) < client.idDeletes.indexOfFirst {
            it.recordType == ExerciseSessionRecord::class
        })
        assertTrue(settings.workoutDistanceRecordIds(42L).isEmpty())
        assertTrue(client.rangeDeletes.isEmpty())
    }

    @Test
    fun `deletion use case preserves session and journal when distance permission is missing`() = runBlocking {
        val settings = TestHealthConnectSettings().apply {
            grantedPermissions = allWorkoutPermissions() - RecordType.WORKOUT_DISTANCE.writePermissions
        }
        val journaledId = "gb-distance-track-point-123"
        settings.storeWorkoutDistanceRecordIds(42L, setOf(journaledId))
        val client = CapturingClient()
        val useCase = WorkoutDeletionUseCase(
            clientFactory = HealthConnectClientFactory { client },
            userSettings = settings,
            permissionStore = settings,
            distanceRecordJournal = settings
        )

        val result = useCase.delete(listOf(testSnapshot()))

        assertTrue(result is WorkoutDeletionResult.Failed)
        assertTrue(client.idDeletes.none { it.recordType == ExerciseSessionRecord::class })
        assertEquals(setOf(journaledId), settings.workoutDistanceRecordIds(42L))
        assertTrue(client.rangeDeletes.isEmpty())
    }

    @Test
    fun `deletion use case retains journal and session when a journaled distance delete fails`() = runBlocking {
        val settings = TestHealthConnectSettings().apply { grantedPermissions = allWorkoutPermissions() }
        val journaledId = "gb-distance-track-point-123"
        settings.storeWorkoutDistanceRecordIds(42L, setOf(journaledId))
        val client = CapturingClient(
            clientRecordIdDeleteFailures = mapOf(journaledId to IllegalStateException("Health Connect delete failed"))
        )
        val useCase = WorkoutDeletionUseCase(
            clientFactory = HealthConnectClientFactory { client },
            userSettings = settings,
            permissionStore = settings,
            distanceRecordJournal = settings
        )

        val result = useCase.delete(listOf(testSnapshot()))

        assertTrue(result is WorkoutDeletionResult.Failed)
        assertTrue(client.idDeletes.none { it.recordType == ExerciseSessionRecord::class })
        assertEquals(setOf(journaledId), settings.workoutDistanceRecordIds(42L))
        assertTrue(client.rangeDeletes.isEmpty())
    }

    private fun testSnapshot() = WorkoutSummarySnapshot(
        summaryId = 42L,
        startTime = Instant.ofEpochSecond(1_700_000_040L),
        endTime = Instant.ofEpochSecond(1_700_000_165L)
    )

    private fun expectedDeleteIds(recordKind: RecordType, snapshot: WorkoutSummarySnapshot): List<String> = buildList {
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
    }

    private fun allWorkoutPermissions(): Set<String> {
        return WorkoutSyncerUtils.WORKOUT_RECORD_TYPES
            .flatMap { it.kind.writePermissions }
            .toSet()
    }

    private fun expectedChildDeleteOrder(): List<KClass<out Record>> {
        return WorkoutSyncerUtils.WORKOUT_RECORD_TYPES
            .filter { it.kind != WorkoutSyncerUtils.RECORD_TYPE_SESSION }
            .map { it.recordClass }
    }

    private fun expectedDeleteOrder(): List<KClass<out Record>> {
        return expectedChildDeleteOrder() + ExerciseSessionRecord::class
    }

    private data class IdDelete(
        val recordType: KClass<out Record>,
        val recordIds: List<String>,
        val clientRecordIds: List<String>
    )

    private data class RangeDelete(
        val recordType: KClass<out Record>,
        val timeRangeFilter: TimeRangeFilter
    )

    private class CapturingClient(
        private val idDeleteFailures: Map<KClass<out Record>, Exception> = emptyMap(),
        private val clientRecordIdDeleteFailures: Map<String, Exception> = emptyMap()
    ) : HealthConnectClient {
        val idDeletes = mutableListOf<IdDelete>()
        val rangeDeletes = mutableListOf<RangeDelete>()

        override suspend fun insertRecords(records: List<Record>): InsertRecordsResponse = throw NotImplementedError()
        override val permissionController: PermissionController get() = throw NotImplementedError()
        override suspend fun updateRecords(records: List<Record>) = throw NotImplementedError()
        override suspend fun deleteRecords(
            recordType: KClass<out Record>,
            recordIdsList: List<String>,
            clientRecordIdsList: List<String>
        ) {
            idDeletes.add(IdDelete(recordType, recordIdsList, clientRecordIdsList))
            idDeleteFailures[recordType]?.let { throw it }
            clientRecordIdsList.firstOrNull { it in clientRecordIdDeleteFailures }
                ?.let { throw clientRecordIdDeleteFailures.getValue(it) }
        }

        override suspend fun deleteRecords(recordType: KClass<out Record>, timeRangeFilter: TimeRangeFilter) {
            rangeDeletes.add(RangeDelete(recordType, timeRangeFilter))
        }

        override suspend fun <T : Record> readRecord(recordType: KClass<T>, recordId: String): ReadRecordResponse<T> = throw NotImplementedError()
        override suspend fun <T : Record> readRecords(request: ReadRecordsRequest<T>): ReadRecordsResponse<T> = throw NotImplementedError()
        override suspend fun aggregate(request: AggregateRequest): AggregationResult = throw NotImplementedError()
        override suspend fun aggregateGroupByDuration(request: AggregateGroupByDurationRequest): List<AggregationResultGroupedByDuration> = throw NotImplementedError()
        override suspend fun aggregateGroupByPeriod(request: AggregateGroupByPeriodRequest): List<AggregationResultGroupedByPeriod> = throw NotImplementedError()
        override suspend fun getChangesToken(request: ChangesTokenRequest): String = throw NotImplementedError()
        override suspend fun getChanges(changesToken: String): ChangesResponse = throw NotImplementedError()
    }
}

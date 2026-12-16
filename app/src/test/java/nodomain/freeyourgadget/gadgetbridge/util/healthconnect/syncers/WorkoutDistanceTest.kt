package nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import kotlinx.coroutines.runBlocking
import nodomain.freeyourgadget.gadgetbridge.devices.DeviceCoordinator
import nodomain.freeyourgadget.gadgetbridge.entities.BaseActivitySummary
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.ActivityKind
import nodomain.freeyourgadget.gadgetbridge.model.ActivityPoint
import nodomain.freeyourgadget.gadgetbridge.model.ActivitySample
import nodomain.freeyourgadget.gadgetbridge.model.ActivitySummaryData
import nodomain.freeyourgadget.gadgetbridge.model.ActivitySummaryEntries
import nodomain.freeyourgadget.gadgetbridge.model.DeviceType
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.HealthConnectSampleReader
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.WorkoutDistanceRecordJournal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

class WorkoutDistanceTest {

    private val baseTs = 1_700_000_040L
    private val workoutStart = Instant.ofEpochSecond(baseTs)
    private val workoutEnd = Instant.ofEpochSecond(baseTs + 30 * 60)
    private val window = WorkoutWindow(workoutStart, workoutEnd)

    private fun sample(endTs: Long, distanceCm: Int): ActivitySample =
        object : ActivitySample {
            override fun getTimestamp(): Int = endTs.toInt()
            override fun getProvider(): nodomain.freeyourgadget.gadgetbridge.devices.SampleProvider<*>? = null
            override fun getRawKind(): Int = ActivityKind.UNKNOWN.code
            override fun getKind(): ActivityKind = ActivityKind.UNKNOWN
            override fun getRawIntensity(): Int = 0
            override fun getIntensity(): Float = 0f
            override fun getSteps(): Int = 0
            override fun getDistanceCm(): Int = distanceCm
            override fun getActiveCalories(): Int = 0
            override fun getHeartRate(): Int = 0
            override fun setHeartRate(value: Int) {}
        }

    /** One sample per minute of the workout, each carrying [cmPerMinute]. */
    private fun workoutMinutes(cmPerMinute: Int): List<ActivitySample> =
        (1..30).map { sample(baseTs + it * 60L, cmPerMinute) }

    private fun summaryWithDistance(meters: Number): ActivitySummaryData =
        ActivitySummaryData().apply {
            add(ActivitySummaryEntries.DISTANCE_METERS, meters, ActivitySummaryEntries.UNIT_METERS)
        }

    private fun workout(summaryData: ActivitySummaryData?, kind: ActivityKind = ActivityKind.RUNNING): BaseActivitySummary =
        BaseActivitySummary().apply {
            startTime = Date.from(workoutStart)
            endTime = Date.from(workoutEnd)
            activityKind = kind.code
            this.summaryData = summaryData?.toJson()
        }

    private fun point(timestamp: Instant, distanceMeters: Double): ActivityPoint =
        ActivityPoint(Date.from(timestamp)).apply {
            distance = distanceMeters
        }

    private fun summaryDistanceRecords(distanceMeters: Number): List<Record> = runBlocking {
        val coordinator = Mockito.mock(DeviceCoordinator::class.java)
        val device = object : GBDevice("00:11:22:33:44:55", "Test", "Test", null, DeviceType.TEST) {
            override fun getDeviceCoordinator(): DeviceCoordinator = coordinator
        }
        Mockito.`when`(coordinator.supportsActivityDistance(device)).thenReturn(false)
        val records = mutableListOf<Record>()
        WorkoutDistanceService.addWorkoutDistanceRecord(
            healthConnectClient = Mockito.mock(HealthConnectClient::class.java),
            device = device,
            workout = workout(summaryWithDistance(distanceMeters)),
            window = window,
            activityPoints = emptyList(),
            zoneId = ZoneOffset.UTC,
            startOffset = ZoneOffset.UTC,
            endOffset = ZoneOffset.UTC,
            metadata = Metadata.unknownRecordingMethod(),
            workoutId = 42L,
            recordVersion = 1L,
            grantedPermissions = setOf(HealthPermission.getWritePermission(DistanceRecord::class)),
            recordsToInsert = records,
            sampleReader = Mockito.mock(HealthConnectSampleReader::class.java),
            distanceJournal = Mockito.mock(WorkoutDistanceRecordJournal::class.java)
        )
        records
    }

    @Test
    fun summaryDistanceIsTheWorkoutDistance() {
        // Mi Band 9 Active run (#6875): the summary's GPS distance, not the per-minute stream.
        assertEquals(4040.0, WorkoutDistanceService.summaryDistanceMeters(summaryWithDistance(4040)), 0.001)
    }

    @Test
    fun summaryWithoutDistanceGivesZero() {
        assertEquals(0.0, WorkoutDistanceService.summaryDistanceMeters(ActivitySummaryData()), 0.001)
        assertEquals(0.0, WorkoutDistanceService.summaryDistanceMeters(null), 0.001)
    }

    @Test
    fun distanceWindowsOnlyCoverWorkoutsWithSummaryDistance() {
        val windows = WorkoutDistanceService.distanceWindows(
            listOf(
                workout(summaryWithDistance(1025)),
                workout(ActivitySummaryData()),
                workout(null),
                workout(summaryWithDistance(500), ActivityKind.SLEEP_ANY)
            )
        )
        assertEquals(listOf(window), windows)
    }

    @Test
    fun distanceWindowsIncludePointDistanceWorkoutsWithoutSummaryDistance() {
        val activityPoints = listOf(point(workoutStart.plusSeconds(10), 25.0))
        val samples = workoutMinutes(cmPerMinute = 1000)
        val windows = WorkoutDistanceService.distanceWindows(listOf(workout(ActivitySummaryData()))) {
            DistanceSyncer.hasActivityPointDistanceRecords(activityPoints, window)
        }

        assertEquals(listOf(window), windows)
        assertEquals(emptyList<ActivitySample>(), DistanceSyncer.excludeWorkoutWindows(samples, windows))
    }

    @Test
    fun summaryDistanceMustBeWithinHealthConnectRangeForWorkoutWindowsAndRecords() {
        val maximumDistance = workout(summaryWithDistance(1_000_000))
        val oversizedDistance = workout(summaryWithDistance(1_000_001))

        assertEquals(listOf(window), WorkoutDistanceService.distanceWindows(listOf(maximumDistance)))
        assertTrue(WorkoutDistanceService.distanceWindows(listOf(oversizedDistance)).isEmpty())
        assertEquals(1_000_000.0, summaryDistanceRecords(1_000_000).filterIsInstance<DistanceRecord>().single().distance.inMeters, 0.0)
        assertTrue(summaryDistanceRecords(1_000_001).none { it is DistanceRecord })
    }

    @Test
    fun pointDistanceReplacementIdsIncludeSyntheticWorkoutEnd() {
        val device = Device(type = Device.TYPE_WATCH, manufacturer = "test", model = "test")
        val pointTime = workoutStart.plusSeconds(10)
        val ids = WorkoutDistanceService.activityPointDistanceRecordIdsToReplace(
            device,
            listOf(point(pointTime, 25.0)),
            window
        )

        assertTrue(ids.contains(distanceActivityPointClientRecordId(device, pointTime.toEpochMilli())))
        assertTrue(ids.contains(distanceActivityPointClientRecordId(device, workoutEnd.toEpochMilli())))
    }

    @Test
    fun distanceReplacementIdsIncludePointsWithoutUsableDistance() {
        val device = Device(type = Device.TYPE_WATCH, manufacturer = "test", model = "test")
        val pointTime = workoutStart.plusSeconds(10)
        val workoutId = 42L
        val ids = WorkoutDistanceService.workoutDistanceRecordIdsToReplace(
            device,
            listOf(point(pointTime, 0.0)),
            window,
            workoutId,
            replaceSummaryRecord = true
        )

        assertTrue(ids.contains(distanceActivityPointClientRecordId(device, pointTime.toEpochMilli())))
        assertTrue(ids.contains(WorkoutSyncerUtils.workoutClientRecordId(WorkoutSyncerUtils.RECORD_TYPE_DISTANCE, workoutId)))
    }

    @Test
    fun distanceReplacementIdsIncludeSummaryForEmptyTrack() {
        val device = Device(type = Device.TYPE_WATCH, manufacturer = "test", model = "test")
        val workoutId = 42L
        val previouslyExportedPointId = distanceActivityPointClientRecordId(device, workoutStart.plusSeconds(5).toEpochMilli())
        val ids = WorkoutDistanceService.workoutDistanceRecordIdsToReplace(
            device,
            emptyList(),
            window,
            workoutId,
            replaceSummaryRecord = true,
            previouslyExportedPointRecordIds = setOf(previouslyExportedPointId)
        )

        assertTrue(ids.contains(distanceActivityPointClientRecordId(device, workoutEnd.toEpochMilli())))
        assertTrue(ids.contains(previouslyExportedPointId))
        assertTrue(ids.contains(WorkoutSyncerUtils.workoutClientRecordId(WorkoutSyncerUtils.RECORD_TYPE_DISTANCE, workoutId)))
    }

    @Test
    fun minutesOfWorkoutWithoutSummaryDistanceAreKept() {
        val samples = workoutMinutes(cmPerMinute = 1000)
        val windows = WorkoutDistanceService.distanceWindows(listOf(workout(ActivitySummaryData())))
        assertEquals(samples, DistanceSyncer.excludeWorkoutWindows(samples, windows))
    }

    @Test
    fun minutesOfWorkoutWithSummaryDistanceAreDropped() {
        // Garmin pool swim (#6815): the summary distance replaces minutes that carry nothing.
        val samples = workoutMinutes(cmPerMinute = 0)
        val windows = WorkoutDistanceService.distanceWindows(listOf(workout(summaryWithDistance(1025))))
        assertEquals(emptyList<ActivitySample>(), DistanceSyncer.excludeWorkoutWindows(samples, windows))
    }

    @Test
    fun excludeWorkoutWindowsDropsOnlyMinutesOverlappingAWorkout() {
        val before = sample(baseTs, 100) // minute ends exactly at workout start
        val inside = sample(baseTs + 60, 100)
        val lastMinute = sample(baseTs + 30 * 60L - 30, 100) // sub-minute sample, bucket ends at workout end
        val afterEnd = sample(baseTs + 30 * 60L + 30, 100) // sub-minute sample, bucket starts at workout end
        val after = sample(baseTs + 31 * 60L, 100) // minute starts exactly at workout end

        val kept = DistanceSyncer.excludeWorkoutWindows(listOf(before, inside, lastMinute, afterEnd, after), listOf(window))

        assertEquals(listOf(before, afterEnd, after), kept)
    }

    @Test
    fun excludeWorkoutWindowsKeepsAllWithoutWorkouts() {
        val samples = workoutMinutes(cmPerMinute = 100)
        assertEquals(samples, DistanceSyncer.excludeWorkoutWindows(samples, emptyList()))
    }

    @Test
    fun distanceClientRecordIdMatchesPerMinuteRecord() {
        val device = Device(type = Device.TYPE_WATCH, manufacturer = "Xiaomi", model = "Band")
        val metadata = Metadata.activelyRecorded(device)
        val endTs = baseTs + 60

        val record = DistanceSyncer.convertMinute(Instant.ofEpochSecond(endTs), listOf(sample(endTs, 100)), ZoneOffset.UTC, metadata, "dev", 1L)!!

        assertEquals(record.metadata.clientRecordId, distanceClientRecordId(device, endTs))
    }

    @Test
    fun subMinuteSampleKeysOnItsMinuteBucket() {
        val device = Device(type = Device.TYPE_WATCH, manufacturer = "Pine64", model = "PineTime")
        val metadata = Metadata.activelyRecorded(device)
        val sampleTs = baseTs + 60 + 13

        val (bucketEnd, minuteSamples) = DistanceSyncer.bucketByMinute(listOf(sample(sampleTs, 100))).single()
        val record = DistanceSyncer.convertMinute(bucketEnd, minuteSamples, ZoneOffset.UTC, metadata, "dev", 1L)!!

        assertEquals(record.metadata.clientRecordId, distanceClientRecordId(device, minuteBucketEnd(sampleTs)))
    }
}

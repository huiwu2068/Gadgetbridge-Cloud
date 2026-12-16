package nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Metadata
import nodomain.freeyourgadget.gadgetbridge.activities.workouts.entries.ActivitySummaryEntry
import nodomain.freeyourgadget.gadgetbridge.activities.workouts.entries.ActivitySummarySimpleEntry
import nodomain.freeyourgadget.gadgetbridge.model.ActivityPoint
import nodomain.freeyourgadget.gadgetbridge.model.ActivitySummaryData
import nodomain.freeyourgadget.gadgetbridge.model.ActivitySummaryEntries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class RecordedWorkoutSyncerElevationTest {

    private val start = Instant.ofEpochSecond(1_700_000_000L)
    private val end = start.plusSeconds(600)
    private val metadata = Metadata.unknownRecordingMethod()
    private val permissions = setOf(HealthPermission.getWritePermission(ElevationGainedRecord::class))

    private fun pt(altitude: Double? = null): ActivityPoint {
        val p = ActivityPoint()
        if (altitude != null) {
            p.altitude = altitude
        }
        return p
    }

    private fun summaryRecords(elevationGain: Number): List<Record> {
        val records = mutableListOf<Record>()
        val entries = linkedMapOf<String, ActivitySummaryEntry>(
            ActivitySummaryEntries.ELEVATION_GAIN to ActivitySummarySimpleEntry(elevationGain, ActivitySummaryEntries.UNIT_METERS)
        )
        val summaryData = ActivitySummaryData(entries)
        WorkoutElevationBuilder.addSummaryRecord(
            summaryData, start, end, ZoneOffset.UTC, ZoneOffset.UTC, metadata, 1L, 1L,
            permissions, records, "Test"
        )
        return records
    }

    private fun trackRecords(vararg altitudes: Double): List<Record> {
        val records = mutableListOf<Record>()
        WorkoutElevationBuilder.addFromPoints(
            altitudes.map(::pt), start, end, ZoneOffset.UTC, ZoneOffset.UTC, metadata, 1L, 1L,
            permissions, records, "Test"
        )
        return records
    }

    @Test
    fun empty_isZero() {
        assertEquals(0.0, WorkoutElevationBuilder.cumulativeElevationGain(emptyList()), 0.0)
    }

    @Test
    fun single_isZero() {
        assertEquals(0.0, WorkoutElevationBuilder.cumulativeElevationGain(listOf(pt(100.0))), 0.0)
    }

    @Test
    fun monotonicIncrease_sumsDeltas() {
        assertEquals(
            30.0,
            WorkoutElevationBuilder.cumulativeElevationGain(listOf(pt(100.0), pt(110.0), pt(130.0))),
            1e-6
        )
    }

    @Test
    fun upsAndDowns_onlyPositiveDeltasCounted() {
        assertEquals(
            25.0,
            WorkoutElevationBuilder.cumulativeElevationGain(listOf(pt(100.0), pt(110.0), pt(105.0), pt(120.0))),
            1e-6
        )
    }

    @Test
    fun unknownAltitude_skippedWithoutBreakingComparison() {
        // The middle point has no altitude; 100 -> 130 across the gap counts once.
        assertEquals(
            30.0,
            WorkoutElevationBuilder.cumulativeElevationGain(listOf(pt(100.0), pt(), pt(130.0))),
            1e-6
        )
    }

    @Test
    fun allUnknown_isZero() {
        assertEquals(0.0, WorkoutElevationBuilder.cumulativeElevationGain(listOf(pt(), pt(), pt())), 0.0)
    }

    @Test
    fun summaryAndTrackElevationAcceptHealthConnectMaximum() {
        assertEquals(
            1_000_000.0,
            summaryRecords(1_000_000.0).filterIsInstance<ElevationGainedRecord>().single().elevation.inMeters,
            0.0
        )
        assertEquals(
            1_000_000.0,
            trackRecords(0.0, 1_000_000.0).filterIsInstance<ElevationGainedRecord>().single().elevation.inMeters,
            0.0
        )
    }

    @Test
    fun summaryAndTrackElevationRejectValuesAboveHealthConnectMaximum() {
        assertTrue(summaryRecords(1_000_001.0).none { it is ElevationGainedRecord })
        assertTrue(trackRecords(0.0, 1_000_001.0).none { it is ElevationGainedRecord })
    }

    @Test
    fun summaryAndTrackElevationRejectNonFiniteValues() {
        assertTrue(summaryRecords(Double.POSITIVE_INFINITY).none { it is ElevationGainedRecord })
        assertTrue(trackRecords(0.0, Double.POSITIVE_INFINITY).none { it is ElevationGainedRecord })
    }
}

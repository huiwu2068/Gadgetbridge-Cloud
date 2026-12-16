package nodomain.freeyourgadget.gadgetbridge.util.healthconnect

import kotlinx.coroutines.runBlocking
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.ActivityKind
import nodomain.freeyourgadget.gadgetbridge.model.DeviceType
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class GadgetbridgeDataExportSerializerTest {
    @Test
    fun `typed activity data serializes with the exporter field names`() {

        val timestamp = Instant.ofEpochSecond(100)
        val data = GadgetbridgeExportData(
            steps = listOf(StepExportValue(timestamp, 42)),
            heartRate = listOf(MeasurementExportValue(timestamp, 88)),
            sleep = listOf(
                SleepExportValue(timestamp, ActivityKind.DEEP_SLEEP),
                SleepExportValue(timestamp.plusSeconds(60), ActivityKind.AWAKE_SLEEP)
            )
        )
        val json = GadgetbridgeDataExportSerializer.data(data)
        val steps = json.getJSONArray("steps")
        val heartRate = json.getJSONArray("heart_rate")
        val sleep = json.getJSONArray("sleep")

        assertEquals(1, steps.length())
        assertEquals(42, steps.getJSONObject(0).getInt("steps"))
        assertEquals(1, heartRate.length())
        assertEquals(88, heartRate.getJSONObject(0).getInt("bpm"))
        assertEquals(2, sleep.length())
        assertEquals("deep", sleep.getJSONObject(0).getString("stage"))
        assertEquals("awake", sleep.getJSONObject(1).getString("stage"))
    }

    @Test
    fun `document serializer preserves root metadata and time range`() {
        val device = GBDevice("00:11:22:33:44:55", "Test", "Test", "Model", DeviceType.TEST)
        val start = Instant.parse("2025-01-01T00:00:00Z")
        val end = start.plusSeconds(60)
        val exportTime = end.plusSeconds(1)
        val data = GadgetbridgeExportData(steps = listOf(StepExportValue(start, 42)))

        val document = GadgetbridgeDataExportSerializer.document(
            device = device,
            startInstant = start,
            endInstant = end,
            data = data,
            exportTime = exportTime
        )

        assertEquals(exportTime.toString(), document.getString("export_time"))
        assertEquals("gadgetbridge", document.getString("source"))
        assertEquals(device.address, document.getJSONObject("device").getString("address"))
        assertEquals(start.toString(), document.getJSONObject("time_range").getString("start"))
        assertEquals(end.toString(), document.getJSONObject("time_range").getString("end"))
        assertEquals(42, document.getJSONObject("data").getJSONArray("steps").getJSONObject(0).getInt("steps"))
    }

    @Test
    fun `export timestamp and filename are derived from the same clock instant`() = runBlocking {
        val device = GBDevice("00:11:22:33:44:55", "Test", "Test", "Model", DeviceType.TEST)
        val zoneId = ZoneId.of("America/Los_Angeles")
        val exportTime = Instant.parse("2025-03-01T12:30:45Z")
        val directory = Files.createTempDirectory("gb-health-connect-export")
        try {
            val service = GadgetbridgeDataExportService(
                source = GadgetbridgeDataExportSource { _, _, _ -> GadgetbridgeExportData() },
                clock = Clock.fixed(exportTime, zoneId),
                outputDirectory = { directory.toFile() }
            )

            val output = service.export(device, exportTime.minusSeconds(60), exportTime)
            val document = JSONObject(Files.readString(output.toPath()))

            assertEquals("gb_export_Test_20250301_043045.json", output.name)
            assertEquals(exportTime.toString(), document.getString("export_time"))
        } finally {
            Files.list(directory).use { paths -> paths.forEach(Files::deleteIfExists) }
            Files.deleteIfExists(directory)
        }
    }

}
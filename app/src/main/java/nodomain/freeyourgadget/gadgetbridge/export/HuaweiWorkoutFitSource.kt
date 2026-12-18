package nodomain.freeyourgadget.gadgetbridge.export

import android.database.Cursor
import android.util.Base64
import android.database.sqlite.SQLiteDatabase
import nodomain.freeyourgadget.gadgetbridge.GBApplication
import nodomain.freeyourgadget.gadgetbridge.entities.BaseActivitySummary
import nodomain.freeyourgadget.gadgetbridge.entities.BaseActivitySummaryDao
import nodomain.freeyourgadget.gadgetbridge.entities.HuaweiWorkoutDataSampleDao
import nodomain.freeyourgadget.gadgetbridge.entities.HuaweiWorkoutPaceSampleDao
import nodomain.freeyourgadget.gadgetbridge.entities.HuaweiWorkoutSectionsSampleDao
import nodomain.freeyourgadget.gadgetbridge.entities.HuaweiWorkoutSpO2SampleDao
import nodomain.freeyourgadget.gadgetbridge.entities.HuaweiWorkoutSummaryAdditionalValuesSampleDao
import nodomain.freeyourgadget.gadgetbridge.entities.HuaweiWorkoutSummarySampleDao
import nodomain.freeyourgadget.gadgetbridge.entities.HuaweiWorkoutSwimSegmentsSampleDao
import nodomain.freeyourgadget.gadgetbridge.util.FileUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One recorded workout only; no user/device profile, daily data, secrets or full database. */
internal object HuaweiWorkoutFitSource {
    private val detailTables = listOf(
        HuaweiWorkoutDataSampleDao.TABLENAME,
        HuaweiWorkoutPaceSampleDao.TABLENAME,
        HuaweiWorkoutSectionsSampleDao.TABLENAME,
        HuaweiWorkoutSpO2SampleDao.TABLENAME,
        HuaweiWorkoutSummaryAdditionalValuesSampleDao.TABLENAME,
        HuaweiWorkoutSwimSegmentsSampleDao.TABLENAME,
    )
    private val pathColumns = mapOf(
        "RAW_GPS_FILE_LOCATION" to "gps.bin",
        "RAW_DETAILS_PATH" to "details.bin",
        "GPX_TRACK" to "track.gpx",
    )

    fun archive(summary: BaseActivitySummary): ByteArray {
        val id = summary.id ?: throw IOException("Workout is not saved")
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            val manifest = JSONObject().put("schema", "gadgetbridge.workout-source/v1")
            val tables = JSONObject()
            val attachments = JSONObject()
            manifest.put("tables", tables).put("attachments", attachments)
            GBApplication.acquireDbReadOnly().use { handler ->
                val db = handler.daoSession.database
                val base = BaseActivitySummaryDao.TABLENAME
                val huawei = HuaweiWorkoutSummarySampleDao.TABLENAME
                val rows = rows(db, base, "_id = ?", arrayOf(id.toString()), zip, attachments)
                if (rows.length() != 1) throw IOException("Saved workout not found")
                tables.put(base, rows)
                val summaryRows = rows(db, huawei, "DEVICE_ID = ? AND USER_ID = ? AND START_TIMESTAMP = ?",
                    arrayOf(summary.deviceId.toString(), summary.userId.toString(), (summary.startTime.time / 1000).toString()), zip, attachments)
                if (summaryRows.length() > 1) throw IOException("Ambiguous Huawei workout")
                tables.put(huawei, summaryRows)
                if (summaryRows.length() == 1) {
                    val workoutId = summaryRows.getJSONObject(0).getLong("WORKOUT_ID").toString()
                    for (table in detailTables) {
                        tables.put(table, rows(db, table, "WORKOUT_ID = ?", arrayOf(workoutId), zip, attachments))
                    }
                }
                manifest.put("huaweiSourceRowPresent", summaryRows.length() == 1)
            }
            zip.putNextEntry(ZipEntry("workout-source.json").apply { time = 0L })
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return bytes.toByteArray()
    }

    private fun rows(db: SQLiteDatabase, table: String, filter: String, args: Array<String>,
                     zip: ZipOutputStream, attachments: JSONObject): JSONArray {
        val rows = JSONArray()
        db.rawQuery("SELECT * FROM \"$table\" WHERE $filter ORDER BY rowid", args).use { cursor ->
            while (cursor.moveToNext()) {
                val row = JSONObject()
                for (index in 0 until cursor.columnCount) {
                    val column = cursor.getColumnName(index)
                    val attachmentName = pathColumns[column]
                    val value: Any = when {
                        cursor.isNull(index) -> JSONObject.NULL
                        attachmentName != null -> {
                            val entry = "attachments/$attachmentName"
                            val file = FileUtils.tryFixPath(cursor.getString(index))
                            if (!attachments.has(entry)) {
                                if (file == null || !file.isFile || !file.canRead()) {
                                    attachments.put(entry, "missing")
                                } else {
                                    zip.putNextEntry(ZipEntry(entry).apply { time = 0L })
                                    file.inputStream().use { it.copyTo(zip) }
                                    zip.closeEntry()
                                    attachments.put(entry, "present")
                                }
                            }
                            JSONObject().put("attachment", entry)
                        }
                        cursor.getType(index) == Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                        cursor.getType(index) == Cursor.FIELD_TYPE_FLOAT ->
                            JSONObject().put("float64", java.lang.Double.toHexString(cursor.getDouble(index)))
                        cursor.getType(index) == Cursor.FIELD_TYPE_BLOB ->
                            JSONObject().put("base64", Base64.encodeToString(cursor.getBlob(index), Base64.NO_WRAP))
                        else -> cursor.getString(index)
                    }
                    row.put(column, value)
                }
                rows.put(row)
            }
        }
        return rows
    }
}

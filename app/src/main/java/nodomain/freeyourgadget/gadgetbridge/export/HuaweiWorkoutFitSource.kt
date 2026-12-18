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
        "GPX_FILE_LOCATION" to "huawei-track.gpx",
    )

    fun archive(summary: BaseActivitySummary): ByteArray {
        val id = summary.id ?: throw IOException("Workout is not saved")
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            val manifest = JSONObject().put("schema", "gadgetbridge.workout-source/v1")
            val tables = JSONObject()
            val attachments = JSONObject()
            val tableColumns = JSONObject()
            val rowCounts = JSONObject()
            manifest.put("tables", tables)
                .put("attachments", attachments)
                .put("tableColumns", tableColumns)
                .put("rowCounts", rowCounts)
            GBApplication.acquireDbReadOnly().use { handler ->
                val db = handler.daoSession.database
                val base = BaseActivitySummaryDao.TABLENAME
                val huawei = HuaweiWorkoutSummarySampleDao.TABLENAME
                manifest.put("sqliteSchemaVersion", db.version)
                fun columnsFor(table: String): JSONArray = columnDefinitions(db, table).also {
                    tableColumns.put(table, it)
                }
                fun recordTable(table: String, values: JSONArray) {
                    tables.put(table, values)
                    rowCounts.put(table, values.length())
                }
                val baseRows = rows(db, base, columnsFor(base), "_id = ?", arrayOf(id.toString()), zip, attachments)
                if (baseRows.length() != 1) throw IOException("Saved workout not found")
                recordTable(base, baseRows)
                val saved = baseRows.getJSONObject(0)
                val summaryRows = rows(db, huawei, columnsFor(huawei), "DEVICE_ID = ? AND USER_ID = ? AND START_TIMESTAMP = ?",
                    arrayOf(saved.getLong("DEVICE_ID").toString(), saved.getLong("USER_ID").toString(),
                        (saved.getLong("START_TIME") / 1000).toString()), zip, attachments)
                if (summaryRows.length() > 1) throw IOException("Ambiguous Huawei workout")
                recordTable(huawei, summaryRows)
                val workoutId = summaryRows.optJSONObject(0)?.getLong("WORKOUT_ID")?.toString()
                for (table in detailTables) {
                    val columns = columnsFor(table)
                    val samples = if (workoutId == null) JSONArray() else
                        rows(db, table, columns, "WORKOUT_ID = ?", arrayOf(workoutId), zip, attachments)
                    recordTable(table, samples)
                }
                manifest.put("huaweiSourceRowPresent", workoutId != null)
            }
            zip.putNextEntry(ZipEntry("workout-source.json").apply { time = 0L })
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return bytes.toByteArray()
    }

    private fun columnDefinitions(db: SQLiteDatabase, table: String): JSONArray {
        val columns = JSONArray()
        db.rawQuery("PRAGMA table_info(\"$table\")", null).use { cursor ->
            while (cursor.moveToNext()) {
                columns.put(JSONObject()
                    .put("name", cursor.getString(1))
                    .put("type", cursor.getString(2))
                    .put("notNull", cursor.getInt(3) != 0)
                    .put("default", if (cursor.isNull(4)) JSONObject.NULL else cursor.getString(4))
                    .put("primaryKeyOrder", cursor.getInt(5)))
            }
        }
        return columns
    }

    private fun rows(db: SQLiteDatabase, table: String, columns: JSONArray, filter: String, args: Array<String>,
                     zip: ZipOutputStream, attachments: JSONObject): JSONArray {
        val rows = JSONArray()
        // GreenDAO builds the Huawei sample tables WITHOUT ROWID. Their declared
        // primary keys still give a stable order, including on migrated databases.
        val primaryKey = (0 until columns.length()).map(columns::getJSONObject)
            .filter { it.getInt("primaryKeyOrder") > 0 }
            .sortedBy { it.getInt("primaryKeyOrder") }
        val orderBy = if (primaryKey.isEmpty()) "" else
            primaryKey.joinToString(prefix = " ORDER BY ") {
                "\"" + it.getString("name").replace("\"", "\"\"") + "\""
            }
        db.rawQuery("SELECT * FROM \"$table\" WHERE $filter$orderBy", args).use { cursor ->
            while (cursor.moveToNext()) {
                val row = JSONObject()
                for (index in 0 until cursor.columnCount) {
                    val column = cursor.getColumnName(index)
                    val attachmentName = pathColumns[column]
                    val value: Any = when {
                        cursor.isNull(index) -> JSONObject.NULL
                        // The SQLite value is only a local path to a personal photo, not a workout measurement.
                        // Don't expose local paths or quietly add the person's photo to a shared FIT file.
                        column == "HEADER_PHOTO" -> JSONObject().put("localPhotoOmitted", true)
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

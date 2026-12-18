package nodomain.freeyourgadget.gadgetbridge.activities.drive

import android.content.Context
import android.util.AtomicFile
import nodomain.freeyourgadget.gadgetbridge.GBDatabaseManager
import nodomain.freeyourgadget.gadgetbridge.util.FileUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Versioned analysis backup. It preserves the exact SQLite snapshot and external device files,
 * rather than resampling FIT or guessing which database tables/rows mean "new".
 */
internal object DriveAnalysisBackup {
    const val BLOCK = 65536
    const val MANIFEST = "manifest.json"
    private const val FORMAT = "Gadgetbridge-analysis-backup-v1"
    private const val WEEK = 7L * 24 * 60 * 60 * 1000

    data class Archive(val file: File, val manifest: JSONObject, val state: AtomicFile) {
        val id: String get() = manifest.getString("id")
    }

    @Synchronized
    fun backup(
        context: Context,
        destination: GoogleDriveClient.Destination,
        token: String,
        forceFull: Boolean
    ) {
        val temp = File(context.cacheDir, "drive-analysis-${UUID.randomUUID()}")
        if (!temp.mkdir()) throw IOException("Unable to create staging directory")
        try {
            val db = File(temp, "database.sqlite")
            GBDatabaseManager.exportDB(db)
            if (!db.isFile || db.length() < 100) throw IOException("Database snapshot is empty")
            val external = FileUtils.getExternalFilesDir().canonicalFile
            if (!external.isDirectory || external.list() == null) throw IOException("External device files unavailable")
            val key = sha("${destination.account.id}:${destination.dbFolderId}".toByteArray())
            val stateDir = File(context.filesDir, "drive-analysis-state").apply { mkdirs() }
            val state = AtomicFile(File(stateDir, "$key.json"))
            val previous = try {
                state.openRead().bufferedReader().use { JSONObject(it.readText()) }
                    .takeIf { it.optString("format") == FORMAT && it.optInt("blockSize") == BLOCK }
            } catch (_: Exception) {
                null
            }
            val archive = build(temp, db, external, previous, state, forceFull)
            if (archive.manifest.getString("kind") == "delta" &&
                listOf("changedDbBlocks", "changedFiles", "deletedFiles").all { archive.manifest.getJSONArray(it).length() == 0 } &&
                 archive.manifest.getString("dbSha256") == previous?.optString("dbSha256")) return
            GoogleDriveClient.uploadAnalysis(context, token, destination, archive.file, archive.id, forceFull)
            val output = archive.state.startWrite()
            try {
                output.write(archive.manifest.toString().toByteArray(Charsets.UTF_8))
                archive.state.finishWrite(output)
            } catch (e: Exception) {
                archive.state.failWrite(output)
                throw e
            }
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun build(temp: File, db: File, external: File, previous: JSONObject?,
                      state: AtomicFile, forceFull: Boolean): Archive {
        val now = System.currentTimeMillis()
        val full = forceFull || previous == null || now - previous.optLong("baseTime") >= WEEK
        val id = UUID.randomUUID().toString()
        val manifest = JSONObject().put("format", FORMAT).put("id", id)
            .put("kind", if (full) "full" else "delta")
            .put("baseId", if (full) id else previous!!.getString("baseId"))
            .put("baseTime", if (full) now else previous!!.getLong("baseTime"))
            .put("parentId", if (full) JSONObject.NULL else previous!!.getString("id"))
            .put("createdAt", now).put("blockSize", BLOCK)
        val oldBlocks = if (full) null else previous!!.getJSONArray("dbBlocks")
        val oldFiles = if (full) null else previous!!.getJSONObject("files")
        val changedBlocks = JSONArray()
        val hashes = JSONArray()
        val currentFiles = JSONObject()
        val changedFiles = JSONArray()
        val dbHash = digest()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(now))
        val file = File(temp, "Gadgetbridge-${if (full) "full" else "delta"}-$stamp-${id.take(8)}.zip")
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            if (full) zip.putNextEntry(ZipEntry("database.sqlite"))
            FileInputStream(db).buffered().use { input ->
                val bytes = ByteArray(BLOCK)
                var block = 0
                while (true) {
                    val count = readBlock(input, bytes)
                    if (count <= 0) break
                    val sum = digest().apply { update(bytes, 0, count) }.hex()
                    hashes.put(sum)
                    dbHash.update(bytes, 0, count)
                    if (full) {
                        zip.write(bytes, 0, count)
                    } else if (oldBlocks?.optString(block) != sum) {
                        zip.putNextEntry(ZipEntry("db-blocks/$block.bin"))
                        zip.write(bytes, 0, count)
                        zip.closeEntry()
                        changedBlocks.put(block)
                    }
                    block++
                }
            }
            if (full) zip.closeEntry()
            for (fileIn in external.walkTopDown().onEnter { dir ->
                dir.canonicalFile == dir.absoluteFile && dir.canonicalFile.toPath().startsWith(external.toPath()) &&
                    dir.name.lowercase(Locale.ROOT) !in setOf("logs", "log", "logcat", "cache", "crash")
            }.onFail { _, error -> throw error }.filter(File::isFile).sortedBy { it.relativeTo(external).invariantSeparatorsPath }) {
                if (fileIn.canonicalFile != fileIn.absoluteFile ||
                    !fileIn.canonicalFile.toPath().startsWith(external.toPath())) continue
                val path = fileIn.relativeTo(external).invariantSeparatorsPath
                if (path.split('/').any { it == "." || it == ".." || it.isBlank() } ||
                    '\\' in path || '\u0000' in path || fileIn.extension.equals("log", true)) continue
                val size = fileIn.length()
                val sum = hash(fileIn)
                if (full || oldFiles?.optJSONObject(path)?.optString("sha256") != sum) {
                    val actual = digest()
                    zip.putNextEntry(ZipEntry("files/$path"))
                    var bytesWritten = 0L
                    fileIn.inputStream().buffered().use { input ->
                        val buffer = ByteArray(BLOCK)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            zip.write(buffer, 0, n)
                            actual.update(buffer, 0, n)
                            bytesWritten += n
                        }
                    }
                    zip.closeEntry()
                    if (actual.hex() != sum || bytesWritten != size) throw IOException("Device file changed during backup")
                    changedFiles.put(path)
                }
                currentFiles.put(path, JSONObject().put("size", size).put("sha256", sum))
            }
            val deleted = JSONArray()
            oldFiles?.keys()?.forEach { path -> if (!currentFiles.has(path)) deleted.put(path) }
            manifest.put("dbSize", db.length()).put("dbSha256", dbHash.hex()).put("dbBlocks", hashes)
                .put("changedDbBlocks", changedBlocks).put("files", currentFiles)
                .put("changedFiles", changedFiles).put("deletedFiles", deleted)
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return Archive(file, manifest, state)
    }

    private fun readBlock(input: java.io.InputStream, bytes: ByteArray): Int {
        var pos = 0
        while (pos < bytes.size) {
            val n = input.read(bytes, pos, bytes.size - pos)
            if (n < 0) break
            if (n == 0) continue
            pos += n
        }
        return pos
    }

    private fun hash(file: File): String {
        val md = digest()
        file.inputStream().buffered().use { input ->
            val bytes = ByteArray(BLOCK)
            while (true) {
                val n = input.read(bytes)
                if (n < 0) break
                if (n > 0) md.update(bytes, 0, n)
            }
        }
        return md.hex()
    }

    private fun sha(bytes: ByteArray) = digest().apply { update(bytes) }.hex()
    private fun digest() = MessageDigest.getInstance("SHA-256")
    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

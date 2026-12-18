package nodomain.freeyourgadget.gadgetbridge.activities.drive

import android.accounts.Account as AndroidAccount
import android.content.Context
import androidx.core.content.edit
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal object GoogleDriveClient {
    const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    const val FOLDER_NAME = "Gadgetbridge Backups"
    private const val FOLDER_MIME = "application/vnd.google-apps.folder"
    private const val TAG = "gbDriveWorkouts"
    private const val API = "https://www.googleapis.com/drive/v3"
    private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3/files"
    private val JSON = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder().followRedirects(false)
        .followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(3, TimeUnit.MINUTES).build()

    data class Account(val id: String, val email: String)
    data class Destination(
        val account: Account,
        val folderId: String,
        val workoutPath: String = FOLDER_NAME,
        val dbFolderId: String = folderId,
        val dbPath: String = FOLDER_NAME
    )
    data class Folder(val id: String, val path: String)
    data class FolderPage(val folders: List<Folder>, val next: String?)
    class ApiError(val status: Int) : IOException("Google Drive HTTP $status")
    class ReconnectRequired : IOException("Google Drive authorization needs user attention")
    class FolderUnavailable : IOException("Drive folder is not available to the application or is shared")
    class AccountChanged : IOException("The authorized Google account is not the connected account")

    private fun prefs(context: Context) =
        context.getSharedPreferences("local-drive-link", Context.MODE_PRIVATE)

    fun linked(context: Context): Destination? {
        val store = prefs(context)
        val account = store.getString("account", null) ?: return null
        val email = store.getString("email", "") ?: ""
        val folder = store.getString("folder", null) ?: return null
        return Destination(
            Account(account, email), folder, store.getString("workoutPath", FOLDER_NAME) ?: FOLDER_NAME,
            store.getString("dbFolderId", folder) ?: folder, store.getString("dbPath", FOLDER_NAME) ?: FOLDER_NAME
        )
    }

    fun save(context: Context, destination: Destination) {
        val previous = linked(context)
        prefs(context).edit {
            if (previous?.account?.id != destination.account.id) {
                remove("autoWorkouts")
                remove("autoDatabase")
                remove("workoutStatus")
            }
            putString("account", destination.account.id)
            putString("email", destination.account.email)
            putString("folder", destination.folderId)
            putString("workoutPath", destination.workoutPath)
            putString("dbFolderId", destination.dbFolderId)
            putString("dbPath", destination.dbPath)
        }
    }

    fun unlink(context: Context) {
        prefs(context).edit { clear() }
    }

    fun autoWorkouts(context: Context) = prefs(context).getBoolean("autoWorkouts", false)
    fun autoDatabase(context: Context) = prefs(context).getBoolean("autoDatabase", false)
    fun setAutoWorkouts(context: Context, enabled: Boolean) = prefs(context).edit { putBoolean("autoWorkouts", enabled) }
    fun setAutoDatabase(context: Context, enabled: Boolean) = prefs(context).edit { putBoolean("autoDatabase", enabled) }
    fun workoutStatus(context: Context) = prefs(context).getString("workoutStatus", null)
    fun setWorkoutStatus(context: Context, value: String) = prefs(context).edit { putString("workoutStatus", value) }

    fun request(destination: Destination? = null): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(SCOPE)))
        .apply {
            destination?.account?.email?.takeIf { it.isNotBlank() }?.let {
                setAccount(AndroidAccount(it, "com.google"))
            }
        }.build()

    fun backgroundToken(context: Context, destination: Destination): String {
        val result = Tasks.await(Identity.getAuthorizationClient(context).authorize(request(destination)), 25, TimeUnit.SECONDS)
        if (result.hasResolution() || SCOPE !in result.grantedScopes) throw ReconnectRequired()
        return result.accessToken?.takeIf { it.isNotBlank() } ?: throw ReconnectRequired()
    }

    fun account(token: String): Account {
        val url = "$API/about".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "user(permissionId,emailAddress)").build()
        val data = read(token, Request.Builder().url(url)).getJSONObject("user")
        val id = data.getString("permissionId")
        if (id.isBlank()) throw IOException("Drive account ID is missing")
        return Account(id, data.optString("emailAddress"))
    }

    fun connect(token: String, previous: Destination?): Destination {
        val account = account(token)
        if (previous?.account?.id == account.id) return previous.copy(account = account)
        val folder = resolveFolder(token, FOLDER_NAME)
        return Destination(account, folder.id)
    }

    fun privateFolderPage(token: String, parent: String, page: String? = null): FolderPage {
        if (!parent.matches(Regex("[a-zA-Z0-9_-]+"))) throw FolderUnavailable()
        val url = "$API/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", "trashed = false and '$parent' in parents and mimeType = '$FOLDER_MIME' and 'me' in owners")
            .addQueryParameter("orderBy", "name_natural")
            .addQueryParameter("fields", "nextPageToken,files(id,name,shared,capabilities(canAddChildren))")
            .addQueryParameter("pageSize", "100")
            .apply { if (page != null) addQueryParameter("pageToken", page) }
            .build()
        val response = read(token, Request.Builder().url(url))
        val entries = response.getJSONArray("files")
        val folders = (0 until entries.length()).mapNotNull { index ->
            val entry = entries.getJSONObject(index)
            val id = entry.optString("id")
            if (!id.matches(Regex("[a-zA-Z0-9_-]+")) || !entry.has("shared") ||
                entry.getBoolean("shared") || entry.optJSONObject("capabilities")?.optBoolean("canAddChildren") != true
            ) null else Folder(id, entry.getString("name"))
        }
        return FolderPage(folders, response.optString("nextPageToken").takeIf(String::isNotEmpty))
    }

    fun validatePrivateFolder(token: String, id: String): String =
        privateFolder(token, id).getString("id")

    fun createPrivateChildFolder(token: String, parent: String, name: String): Folder {
        require(name.isNotBlank() && name.length <= 100 && name !in setOf(".", "..") &&
            name.none { it == '/' || it.isISOControl() })
        if (parent != "root") privateFolder(token, parent)
        val body = JSONObject().put("name", name).put("mimeType", FOLDER_MIME)
            .put("appProperties", JSONObject().put("gadgetbridge", TAG))
        if (parent != "root") body.put("parents", JSONArray().put(parent))
        val create = "$API/files".toHttpUrl().newBuilder().addQueryParameter("fields", "id").build()
        val id = read(token, Request.Builder().url(create).post(body.toString().toRequestBody(JSON))).getString("id")
        return Folder(validatePrivateFolder(token, id), name)
    }

    /**
     * Existing private folder IDs work only if this app has access under drive.file.
     * Otherwise create/reuse visible components relative to My Drive, never expanding scopes.
     */
    fun resolveFolder(token: String, input: String): Folder {
        val route = input.trim()
        require(route.isNotEmpty() && route.length <= 500 && route.none { it.isISOControl() })
        if (route.startsWith("https://")) {
            val url = route.toHttpUrlOrNull() ?: throw FolderUnavailable()
            val id = url.pathSegments.zipWithNext().firstOrNull { it.first == "folders" }?.second
            if (url.host != "drive.google.com" || id.isNullOrBlank()) throw FolderUnavailable()
            privateFolder(token, id)
            return Folder(id, "https://drive.google.com/drive/folders/$id")
        }
        val segments = route.split('/').map(String::trim).filter(String::isNotEmpty)
        require(segments.isNotEmpty() && segments.size <= 10 &&
            segments.none { it == "." || it == ".." || it.length > 100 })
        var parent = "root"
        for (name in segments) {
            val escaped = name.replace("\\", "\\\\").replace("'", "\\'")
            val url = "$API/files".toHttpUrl().newBuilder()
                .addQueryParameter("q", "trashed = false and '$parent' in parents and mimeType = '$FOLDER_MIME' and name = '$escaped'")
                .addQueryParameter("fields", "files(id,name,shared)").addQueryParameter("pageSize", "100").build()
            val items = read(token, Request.Builder().url(url)).getJSONArray("files")
            if (items.length() > 1) throw FolderUnavailable() // A pasted authorized URL identifies one exact folder.
            parent = if (items.length() == 1) {
                items.getJSONObject(0).getString("id")
            } else {
                val body = JSONObject().put("name", name).put("mimeType", FOLDER_MIME)
                    .put("appProperties", JSONObject().put("gadgetbridge", TAG))
                if (parent != "root") body.put("parents", JSONArray().put(parent))
                val create = "$API/files".toHttpUrl().newBuilder().addQueryParameter("fields", "id").build()
                read(token, Request.Builder().url(create).post(body.toString().toRequestBody(JSON))).getString("id")
            }
            require(parent.matches(Regex("[a-zA-Z0-9_-]+")))
            privateFolder(token, parent)
        }
        return Folder(parent, segments.joinToString("/"))
    }

    private fun privateFolder(token: String, id: String): JSONObject {
        if (!id.matches(Regex("[a-zA-Z0-9_-]+"))) throw FolderUnavailable()
        val info = read(token, Request.Builder().url("$API/files/$id".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "id,name,shared,trashed,mimeType,capabilities(canAddChildren)").build()))
        if (info.optString("mimeType") != FOLDER_MIME || !info.has("shared") ||
            info.getBoolean("shared") || info.optBoolean("trashed") ||
            !info.getJSONObject("capabilities").optBoolean("canAddChildren")) throw FolderUnavailable()
        return info
    }

    fun uploadWorkout(context: Context, token: String, destination: Destination, file: File, recordKey: String? = null) {
        val mime = when (file.extension.lowercase(java.util.Locale.ROOT)) {
            "zip" -> "application/zip"
            "fit" -> "application/octet-stream"
            else -> throw IllegalArgumentException("Workout must be FIT or ZIP")
        }
        upload(context, token, destination, destination.folderId, file, file.name, mime, recordKey, replace = false)
    }

    fun uploadAnalysis(context: Context, token: String, destination: Destination, file: File, id: String, forceFull: Boolean) {
        require(file.extension.equals("zip", true))
        upload(context, token, destination, destination.dbFolderId, file, file.name, "application/zip",
            "analysis-$id", replace = false, manualAnalysis = forceFull)
    }

    private fun upload(context: Context, token: String, destination: Destination, folderId: String, file: File,
                       name: String, mime: String, recordKey: String?, replace: Boolean, manualAnalysis: Boolean = false) {
        if (account(token).id != destination.account.id || linked(context) != destination) throw AccountChanged()
        require(file.isFile && file.length() > 0)
        privateFolder(token, folderId)

        var existingId: String? = null
        if (recordKey != null) {
            require(recordKey.matches(Regex("[a-zA-Z0-9_-]+")))
            val url = "$API/files".toHttpUrl().newBuilder()
                .addQueryParameter("q", "trashed = false and '$folderId' in parents and appProperties has { key='gbRecord' and value='$recordKey' }")
                .addQueryParameter("fields", "files(id,shared)").addQueryParameter("pageSize", "10").build()
            val found = read(token, Request.Builder().url(url)).getJSONArray("files")
            if (found.length() > 0) {
                if (!replace) return
                val existing = found.getJSONObject(0)
                if (!existing.has("shared") || existing.getBoolean("shared")) throw IOException("Existing Drive backup is shared")
                existingId = existing.getString("id")
            }
        }
        val meta = JSONObject().put("name", name)
        if (existingId == null) meta.put("parents", JSONArray().put(folderId))
        recordKey?.let { meta.put("appProperties", JSONObject().put("gbRecord", it)) }
        val endpoint = if (existingId == null) UPLOAD else "$UPLOAD/$existingId"
        val resumable = file.length() > 5L * 1024 * 1024
        val url = endpoint.toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", if (resumable) "resumable" else "multipart")
            .addQueryParameter("fields", "id,name").build()
        checkDestination(context, destination, recordKey, manualAnalysis)
        val request = Request.Builder().url(url)
        val uploaded = if (resumable) {
            val payload = meta.toString().toRequestBody(JSON)
            if (existingId == null) request.post(payload) else request.patch(payload)
            request.header("Authorization", "Bearer $token")
                .header("X-Upload-Content-Type", mime)
                .header("X-Upload-Content-Length", file.length().toString())
            val destinationUrl = client.newCall(request.build()).execute().use { response ->
                if (!response.isSuccessful) throw ApiError(response.code)
                val address = response.header("Location")?.toHttpUrl() ?: throw IOException("Drive returned no upload URL")
                if (address.scheme != "https" || address.host != "www.googleapis.com" ||
                    address.port != 443 || !address.encodedPath.startsWith("/upload/drive/v3/files")) {
                    throw IOException("Rejected unexpected Drive upload URL")
                }
                address
            }
            checkDestination(context, destination, recordKey, manualAnalysis)
            read(token, Request.Builder().url(destinationUrl).put(file.asRequestBody(mime.toMediaType())))
        } else {
            val data = MultipartBody.Builder().setType("multipart/related".toMediaType())
                .addPart(meta.toString().toRequestBody(JSON))
                .addPart(file.asRequestBody(mime.toMediaType()))
                .build()
            if (existingId == null) request.post(data) else request.patch(data)
            read(token, request)
        }
        if (uploaded.optString("id").isBlank()) throw IOException("Drive did not return a file ID")
    }

    private fun checkDestination(context: Context, destination: Destination, recordKey: String?, manualAnalysis: Boolean) {
        if (linked(context) != destination ||
            (recordKey?.startsWith("analysis-") == true && !manualAnalysis && !autoDatabase(context)) ||
            (recordKey?.startsWith("huawei-") == true && !autoWorkouts(context))) throw AccountChanged()
    }

    private fun read(token: String, builder: Request.Builder): JSONObject =
        client.newCall(builder.header("Authorization", "Bearer $token").build()).execute().use { response ->
            if (!response.isSuccessful) throw ApiError(response.code)
            JSONObject(response.body.string())
        }
}

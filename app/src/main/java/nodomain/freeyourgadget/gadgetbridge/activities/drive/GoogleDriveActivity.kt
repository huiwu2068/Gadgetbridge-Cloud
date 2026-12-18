package nodomain.freeyourgadget.gadgetbridge.activities.drive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import android.widget.Switch
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import nodomain.freeyourgadget.gadgetbridge.database.DatabaseExportWorker
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nodomain.freeyourgadget.gadgetbridge.R
import nodomain.freeyourgadget.gadgetbridge.database.PeriodicDbExporter
import java.io.File

class GoogleDriveActivity : AppCompatActivity() {
    private lateinit var state: TextView
    private lateinit var connect: Button
    private lateinit var upload: Button
    private lateinit var unlink: Button
    private lateinit var workoutPath: Button
    private lateinit var dbPath: Button
    private lateinit var fullNow: Button
    private lateinit var autoWorkouts: Switch
    private lateinit var autoDatabase: Switch
    private var drawing = false
    private var waitingForResolution = false
    private var pending: String? = null
    private var desiredPath: String? = null
    private var busy = false

    private val authorize = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            done(getString(R.string.drive_api_cancelled))
        } else {
            try {
                handle(Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(result.data))
            } catch (_: Exception) {
                done(getString(R.string.drive_api_auth_error))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.drive_api_title)
        pending = savedInstanceState?.getString("operation")
        desiredPath = savedInstanceState?.getString("path")
        waitingForResolution = pending != null
        busy = waitingForResolution
        val padding = (20 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        state = TextView(this)
        content.addView(state)
        connect = Button(this).apply {
            setText(R.string.drive_api_connect)
            setOnClickListener { request("connect") }
        }
        upload = Button(this).apply {
            setText(R.string.drive_api_upload)
            setOnClickListener { request("upload") }
        }
        unlink = Button(this).apply {
            setText(R.string.drive_api_disconnect)
            setOnClickListener {
                GoogleDriveClient.unlink(this@GoogleDriveActivity)
                PeriodicDbExporter.scheduleNextExecution(this@GoogleDriveActivity)
                draw()
            }
        }
        content.addView(connect)
        content.addView(upload)
        content.addView(unlink)
        autoWorkouts = Switch(this).apply {
            setText(R.string.drive_api_auto_workouts)
            setOnCheckedChangeListener { _, checked ->
                if (!drawing && checked) {
                    MaterialAlertDialogBuilder(this@GoogleDriveActivity)
                        .setTitle(R.string.drive_api_auto_workouts)
                        .setMessage(R.string.drive_api_auto_workout_consent)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            GoogleDriveClient.setAutoWorkouts(this@GoogleDriveActivity, true)
                            draw()
                        }
                        .setNegativeButton(android.R.string.cancel) { _, _ -> draw() }
                        .setOnCancelListener { draw() }
                        .show()
                } else if (!drawing) {
                    GoogleDriveClient.setAutoWorkouts(this@GoogleDriveActivity, false)
                }
            }
        }
        autoDatabase = Switch(this).apply {
            setText(R.string.drive_api_auto_db)
            setOnCheckedChangeListener { _, checked ->
                if (!drawing) {
                    if (checked) {
                        MaterialAlertDialogBuilder(this@GoogleDriveActivity)
                            .setTitle(R.string.drive_api_auto_db)
                            .setMessage(R.string.drive_api_auto_db_consent)
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                GoogleDriveClient.setAutoDatabase(this@GoogleDriveActivity, true)
                                PeriodicDbExporter.scheduleNextExecution(this@GoogleDriveActivity)
                                draw()
                            }
                            .setNegativeButton(android.R.string.cancel) { _, _ -> draw() }
                            .setOnCancelListener { draw() }
                            .show()
                    } else {
                        GoogleDriveClient.setAutoDatabase(this@GoogleDriveActivity, false)
                        PeriodicDbExporter.scheduleNextExecution(this@GoogleDriveActivity)
                    }
                }
            }
        }
        workoutPath = Button(this).apply {
            setText(R.string.drive_api_workout_path)
            setOnClickListener { editPath(false) }
        }
        dbPath = Button(this).apply {
            setText(R.string.drive_api_db_path)
            setOnClickListener { editPath(true) }
        }
        content.addView(workoutPath)
        content.addView(dbPath)
        fullNow = Button(this).apply {
            setText(R.string.drive_api_full_backup)
            setOnClickListener {
                MaterialAlertDialogBuilder(this@GoogleDriveActivity)
                    .setTitle(R.string.drive_api_full_backup)
                    .setMessage(R.string.drive_api_full_backup_consent)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val work = OneTimeWorkRequestBuilder<DatabaseExportWorker>()
                            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                            .setInputData(workDataOf(DatabaseExportWorker.DRIVE_FULL_NOW to true))
                            .addTag(PeriodicDbExporter.getWorkTag())
                            .addTag("${nodomain.freeyourgadget.gadgetbridge.util.PeriodicExporter.TAG_CREATED_AT}${System.currentTimeMillis()}")
                            .build()
                        val manager = WorkManager.getInstance(this@GoogleDriveActivity)
                        manager.enqueue(work)
                        draw(getString(R.string.drive_api_full_queued))
                        manager.getWorkInfoByIdLiveData(work.id).observe(this@GoogleDriveActivity) { info ->
                            if (info?.state == androidx.work.WorkInfo.State.SUCCEEDED) draw(getString(R.string.drive_api_uploaded))
                            else if (info?.state == androidx.work.WorkInfo.State.FAILED) draw(getString(R.string.drive_api_network_error))
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        content.addView(fullNow)
        content.addView(autoWorkouts)
        content.addView(autoDatabase)
        setContentView(ScrollView(this).apply { addView(content) })
        draw()
        if (savedInstanceState == null && intent.getBooleanExtra("edit_database_path", false)) {
            editPath(true)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // Only preserve an outstanding Google consent result, not a token or an upload job.
        if (waitingForResolution) {
            outState.putString("operation", pending)
            outState.putString("path", desiredPath)
        }
        super.onSaveInstanceState(outState)
    }

    private fun selectedArchive(): File? {
        val path = intent.getStringExtra("export_archive") ?: return null
        val dir = File(cacheDir, "raw/drive-workouts").canonicalFile
        val file = File(path).canonicalFile
        return file.takeIf { it.path.startsWith(dir.path + File.separator) && it.isFile && it.extension.lowercase(java.util.Locale.ROOT) in setOf("zip", "fit") }
    }

    private fun draw(feedback: String? = null) {
        val destination = GoogleDriveClient.linked(this)
        val base = if (destination == null) {
            getString(R.string.drive_api_not_connected)
        } else {
            getString(R.string.drive_api_connected, destination.account.email.ifBlank { getString(R.string.drive_api_google_account) }, destination.workoutPath, destination.dbPath)
        }
        val autoStatus = GoogleDriveClient.workoutStatus(this)?.let { getString(R.string.drive_api_auto_status, it) }
        val pendingFile = selectedArchive() != null
        val guidance = when {
            destination == null && GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(this) != ConnectionResult.SUCCESS ->
                getString(R.string.drive_api_no_play)
            destination == null -> getString(R.string.drive_api_link_first)
            !pendingFile -> getString(R.string.drive_api_select_workout_first)
            else -> null
        }
        state.text = listOfNotNull(base, guidance, autoStatus, feedback).distinct().joinToString("\n\n")
        drawing = true
        autoWorkouts.isChecked = GoogleDriveClient.autoWorkouts(this)
        autoDatabase.isChecked = GoogleDriveClient.autoDatabase(this)
        drawing = false
        listOf(workoutPath, dbPath, fullNow, autoWorkouts, autoDatabase, unlink).forEach { control ->
            control.visibility = if (destination != null) View.VISIBLE else View.GONE
            control.isEnabled = !busy
        }
        upload.visibility = if (destination != null && pendingFile) View.VISIBLE else View.GONE
        upload.isEnabled = !busy
        connect.isEnabled = !busy
    }

    private fun editPath(database: Boolean) {
        if (GoogleDriveClient.linked(this) == null) return
        if (database) request("db_browse") else editPathManually(false)
    }

    private fun editPathManually(database: Boolean) {
        val current = GoogleDriveClient.linked(this) ?: return
        val input = EditText(this).apply {
            isSingleLine = true
            setText(if (database) current.dbPath else current.workoutPath)
            setSelection(text.length)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (database) R.string.drive_api_db_path else R.string.drive_api_workout_path)
            .setMessage(R.string.drive_api_path_hint)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val path = input.text.toString().trim()
                if (path.isBlank()) draw(getString(R.string.drive_api_path_error))
                else request(if (database) "db_path" else "workout_path", path)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun saveDatabaseFolder(original: GoogleDriveClient.Destination, folder: GoogleDriveClient.Folder) {
        val current = GoogleDriveClient.linked(this) ?: throw GoogleDriveClient.AccountChanged()
        if (current.account.id != original.account.id) throw GoogleDriveClient.AccountChanged()
        val updated = current.copy(dbFolderId = folder.id, dbPath = folder.path)
        GoogleDriveClient.save(this, updated)
        PeriodicDbExporter.scheduleNextExecution(this)
        draw()
    }

    private fun request(action: String, path: String? = null) {
        if (busy) return
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this) != ConnectionResult.SUCCESS) {
            draw(getString(R.string.drive_api_no_play))
            return
        }
        busy = true
        pending = action
        desiredPath = path
        draw(getString(R.string.drive_api_wait))
        val request = GoogleDriveClient.request(if (action != "connect") GoogleDriveClient.linked(this) else null)
        Identity.getAuthorizationClient(this).authorize(request)
            .addOnSuccessListener(this) { result ->
                if (result.hasResolution()) {
                    val resolution = result.pendingIntent
                    if (resolution == null) done(getString(R.string.drive_api_auth_error))
                    else {
                        waitingForResolution = true
                        authorize.launch(IntentSenderRequest.Builder(resolution.intentSender).build())
                    }
                } else {
                    handle(result)
                }
            }.addOnFailureListener(this) { exception ->
                val suffix = (exception as? com.google.android.gms.common.api.ApiException)?.statusCode?.let { " ($it)" } ?: ""
                done(getString(R.string.drive_api_auth_error) + suffix)
            }
    }

    private fun handle(result: AuthorizationResult) {
        val action = pending ?: return
        val path = desiredPath
        val token = result.accessToken
        if (token.isNullOrBlank() || GoogleDriveClient.SCOPE !in result.grantedScopes) {
            done(getString(R.string.drive_api_auth_error))
            return
        }
        pending = null
        waitingForResolution = false
        lifecycleScope.launch {
            try {
                if (action == "connect") {
                    val previous = GoogleDriveClient.linked(this@GoogleDriveActivity)
                    val destination = withContext(Dispatchers.IO) { GoogleDriveClient.connect(token, previous) }
                    GoogleDriveClient.save(this@GoogleDriveActivity, destination)
                    PeriodicDbExporter.scheduleNextExecution(this@GoogleDriveActivity)
                    done()
                } else if (action == "db_browse") {
                    val dest = GoogleDriveClient.linked(this@GoogleDriveActivity) ?: throw GoogleDriveClient.AccountChanged()
                    val initial = withContext(Dispatchers.IO) {
                        if (GoogleDriveClient.account(token).id != dest.account.id) throw GoogleDriveClient.AccountChanged()
                        GoogleDriveClient.privateFolderPage(token, "root")
                    }
                    done()
                    DriveFolderBrowser(this@GoogleDriveActivity, token,
                        onSelected = { folder -> saveDatabaseFolder(dest, folder) },
                        onManual = { editPathManually(true) }).show(initial)
                } else if (action.endsWith("_path")) {
                    val destination = GoogleDriveClient.linked(this@GoogleDriveActivity) ?: throw GoogleDriveClient.AccountChanged()
                    if (path.isNullOrBlank()) throw IllegalArgumentException()
                    val folder = withContext(Dispatchers.IO) {
                        if (GoogleDriveClient.account(token).id != destination.account.id) throw GoogleDriveClient.AccountChanged()
                        GoogleDriveClient.resolveFolder(token, path)
                    }
                    val updated = if (action == "db_path") destination.copy(dbFolderId = folder.id, dbPath = folder.path)
                    else destination.copy(folderId = folder.id, workoutPath = folder.path)
                    GoogleDriveClient.save(this@GoogleDriveActivity, updated)
                    if (action == "db_path") PeriodicDbExporter.scheduleNextExecution(this@GoogleDriveActivity)
                    done()
                } else {
                    val dest = GoogleDriveClient.linked(this@GoogleDriveActivity)
                    val archive = selectedArchive()
                    if (dest == null || archive == null) {
                        done(getString(R.string.drive_api_no_file))
                        return@launch
                    }
                    withContext(Dispatchers.IO) {
                        GoogleDriveClient.uploadWorkout(this@GoogleDriveActivity, token, dest, archive)
                    }
                    archive.delete()
                    done(getString(R.string.drive_api_uploaded))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: GoogleDriveClient.AccountChanged) {
                done(getString(R.string.drive_api_account_changed))
            } catch (_: GoogleDriveClient.FolderUnavailable) {
                done(getString(R.string.drive_api_path_error))
            } catch (_: IllegalArgumentException) {
                done(getString(R.string.drive_api_path_error))
            } catch (e: GoogleDriveClient.ApiError) {
                if (action.endsWith("_path") && (e.status == 403 || e.status == 404)) done(getString(R.string.drive_api_path_error))
                else done(getString(R.string.drive_api_http_error, e.status))
            } catch (_: Exception) {
                done(getString(R.string.drive_api_network_error))
            }
        }
    }

    private fun done(feedback: String? = null) {
        pending = null
        desiredPath = null
        waitingForResolution = false
        busy = false
        draw(feedback)
    }

    companion object {
        fun intent(context: Context, archive: File? = null, editDatabasePath: Boolean = false) =
            Intent(context, GoogleDriveActivity::class.java).apply {
                archive?.let { putExtra("export_archive", it.absolutePath) }
                putExtra("edit_database_path", editDatabasePath)
            }
    }
}

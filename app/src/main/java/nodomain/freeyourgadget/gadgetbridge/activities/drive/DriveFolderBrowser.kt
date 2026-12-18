package nodomain.freeyourgadget.gadgetbridge.activities.drive

import android.app.AlertDialog
import android.widget.EditText
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nodomain.freeyourgadget.gadgetbridge.R

/** Browses only the private folders visible to the current Drive app grant. */
internal class DriveFolderBrowser(
    private val activity: GoogleDriveActivity,
    private val token: String,
    private val onSelected: (GoogleDriveClient.Folder) -> Unit,
    private val onManual: () -> Unit,
) {
    private class Level(
        val id: String,
        val path: String,
        val entries: List<GoogleDriveClient.Folder>,
        val next: String?,
        val parent: Level?,
    )

    fun show(first: GoogleDriveClient.FolderPage) {
        showLevel(Level("root", "", first.folders, first.next, null))
    }

    private fun showLevel(level: Level) {
        if (activity.isFinishing || activity.isDestroyed) return
        val rootName = activity.getString(R.string.drive_api_my_drive)
        val displayed = if (level.path.isEmpty()) rootName else "$rootName / ${level.path}"
        val choices = mutableListOf<Pair<String, () -> Unit>>()
        if (level.parent != null) {
            choices += activity.getString(R.string.drive_api_parent_folder) to { showLevel(level.parent) }
        }
        val sameNames = level.entries.groupingBy { it.path }.eachCount()
        for (folder in level.entries) {
            val label = if (sameNames[folder.path] == 1) folder.path else "${folder.path} · ${folder.id.takeLast(6)}"
            val path = listOf(level.path, folder.path).filter(String::isNotEmpty).joinToString("/")
            choices += label to {
                load(level) {
                    val page = GoogleDriveClient.privateFolderPage(token, folder.id)
                    val next: () -> Unit = { showLevel(Level(folder.id, path, page.folders, page.next, level)) }
                    next
                }
            }
        }
        if (level.next != null) choices += activity.getString(R.string.drive_api_more_folders) to {
            load(level) {
                val page = GoogleDriveClient.privateFolderPage(token, level.id, level.next)
                val folders = (level.entries + page.folders).distinctBy { it.id }
                val next: () -> Unit = { showLevel(Level(level.id, level.path, folders, page.next, level.parent)) }
                next
            }
        }
        choices += activity.getString(R.string.drive_api_create_folder) to { newFolder(level) }
        choices += activity.getString(R.string.drive_api_manual_folder) to onManual

        MaterialAlertDialogBuilder(activity)
            .setTitle(displayed)
            .setItems(choices.map { it.first }.toTypedArray()) { _, which -> choices[which].second() }
            .setPositiveButton(R.string.drive_api_use_this_folder) { _, _ ->
                load(level) {
                    val id = GoogleDriveClient.validatePrivateFolder(token, level.id)
                    val folder = GoogleDriveClient.Folder(id, level.path.ifEmpty { rootName })
                    val next: () -> Unit = { onSelected(folder) }
                    next
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun newFolder(level: Level) {
        val name = EditText(activity).apply { isSingleLine = true }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.drive_api_create_folder)
            .setView(name)
            .setNegativeButton(android.R.string.cancel) { _, _ -> showLevel(level) }
            .setPositiveButton(android.R.string.ok, null)
            .setOnCancelListener { showLevel(level) }
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val entered = name.text.toString().trim()
            if (entered.isEmpty() || entered.length > 100 || entered in setOf(".", "..") ||
                entered.any { it == '/' || it.isISOControl() }
            ) {
                name.error = activity.getString(R.string.drive_api_folder_name_error)
                return@setOnClickListener
            }
            dialog.dismiss()
            load(level) {
                val created = GoogleDriveClient.createPrivateChildFolder(token, level.id, entered)
                val path = listOf(level.path, created.path).filter(String::isNotEmpty).joinToString("/")
                val next: () -> Unit = { showLevel(Level(created.id, path, emptyList(), null, level)) }
                next
            }
        }
    }

    private fun load(previous: Level, task: () -> (() -> Unit)) {
        activity.lifecycleScope.launch {
            try {
                val next = withContext(Dispatchers.IO) { task() }
                if (!activity.isFinishing && !activity.isDestroyed) next()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    val message = if (e is GoogleDriveClient.AccountChanged ||
                        (e is GoogleDriveClient.ApiError && e.status == 401)
                    ) R.string.drive_api_account_changed else R.string.drive_api_folder_browse_error
                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                    showLevel(previous)
                }
            }
        }
    }
}

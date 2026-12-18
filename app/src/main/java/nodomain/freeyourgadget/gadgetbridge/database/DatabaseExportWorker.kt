package nodomain.freeyourgadget.gadgetbridge.database

import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.work.Worker
import androidx.work.WorkerParameters
import nodomain.freeyourgadget.gadgetbridge.BuildConfig
import nodomain.freeyourgadget.gadgetbridge.GBApplication
import nodomain.freeyourgadget.gadgetbridge.activities.drive.GoogleDriveClient
import nodomain.freeyourgadget.gadgetbridge.activities.drive.DriveAnalysisBackup
import nodomain.freeyourgadget.gadgetbridge.GBDatabaseManager
import nodomain.freeyourgadget.gadgetbridge.R
import nodomain.freeyourgadget.gadgetbridge.util.GB
import nodomain.freeyourgadget.gadgetbridge.util.GBPrefs
import org.slf4j.Logger
import org.slf4j.LoggerFactory

class DatabaseExportWorker(
    private val mContext: Context,
    workerParams: WorkerParameters
) : Worker(mContext, workerParams) {
    override fun doWork(): Result {
        val forceFull = BuildConfig.DRIVE_API_ENABLED && inputData.getBoolean(DRIVE_FULL_NOW, false)
        val enabled = GBApplication.getPrefs().getBoolean(GBPrefs.AUTO_EXPORT_DB_ENABLED, false)
        if (!enabled && !forceFull) {
            LOG.warn("DB export started, but is disabled")
            // Should not need i18n, this should never happen
            GB.updateExportFailedNotification("DB export started, but is disabled", mContext)
            return Result.failure()
        }

        if (BuildConfig.DRIVE_API_ENABLED && (forceFull || GoogleDriveClient.autoDatabase(mContext))) {
            return exportToDrive(forceFull)
        }

        val dst = GBApplication.getPrefs().getString(GBPrefs.AUTO_EXPORT_DB_LOCATION, "")

        LOG.info("Starting DB export, dst={}", dst)

        if (dst == null) {
            LOG.warn("Unable to export DB, export location not set")
            GB.updateExportFailedNotification(mContext.getString(R.string.notif_export_location_not_set), mContext)
            broadcastSuccess(false)
            return Result.failure()
        }

        try {
            mContext.contentResolver.openOutputStream(dst.toUri()).use { out ->
                GBDatabaseManager.exportDB(out)
            }

            GBApplication.getPrefs().preferences.edit {
                putLong(GBPrefs.AUTO_EXPORT_DB_LAST_EXECUTION, System.currentTimeMillis())
            }
        } catch (e: Exception) {
            GB.updateExportFailedNotification(mContext.getString(R.string.notif_export_failed_title), mContext)
            LOG.error("Exception while exporting DB", e)
            broadcastSuccess(false)
            return Result.failure()
        }

        LOG.info("DB export completed")

        broadcastSuccess(true)

        return Result.success()
    }

    private fun exportToDrive(forceFull: Boolean): Result {
        val destination = GoogleDriveClient.linked(mContext)
        if (destination == null) {
            GB.updateExportFailedNotification(mContext.getString(R.string.drive_api_auth_error), mContext)
            broadcastSuccess(false)
            return Result.failure()
        }
        try {
            val token = GoogleDriveClient.backgroundToken(mContext, destination)
            DriveAnalysisBackup.backup(mContext, destination, token, forceFull)
            GBApplication.getPrefs().preferences.edit {
                putLong(GBPrefs.AUTO_EXPORT_DB_LAST_EXECUTION, System.currentTimeMillis())
            }
            broadcastSuccess(true)
            return Result.success()
        } catch (e: Exception) {
            val message = when (e) {
                is GoogleDriveClient.ReconnectRequired -> mContext.getString(R.string.drive_api_auth_error)
                is GoogleDriveClient.ApiError -> mContext.getString(R.string.drive_api_http_error, e.status)
                else -> mContext.getString(R.string.drive_api_network_error)
            }
            GB.updateExportFailedNotification(message, mContext)
            broadcastSuccess(false)
            return if ((e is java.net.SocketTimeoutException || e is java.net.UnknownHostException ||
                        e is GoogleDriveClient.ApiError && (e.status == 429 || e.status >= 500)) &&
                        runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    private fun broadcastSuccess(success: Boolean) {
        if (!GBApplication.getPrefs().getBoolean(GBPrefs.INTENT_API_BROADCAST_EXPORT_DB, false)) {
            return
        }

        LOG.info("Broadcasting database export success={}", success)

        val action: String = if (success) ACTION_DATABASE_EXPORT_SUCCESS else ACTION_DATABASE_EXPORT_FAIL
        val exportedNotifyIntent = Intent(action)
        mContext.sendBroadcast(exportedNotifyIntent)
    }

    companion object {
        const val DRIVE_FULL_NOW = "drive_analysis_full_now"
        private val LOG: Logger = LoggerFactory.getLogger(DatabaseExportWorker::class.java)

        const val ACTION_DATABASE_EXPORT_SUCCESS: String =
            "nodomain.freeyourgadget.gadgetbridge.action.DATABASE_EXPORT_SUCCESS"
        const val ACTION_DATABASE_EXPORT_FAIL: String =
            "nodomain.freeyourgadget.gadgetbridge.action.DATABASE_EXPORT_FAIL"
    }
}

package nodomain.freeyourgadget.gadgetbridge.activities.drive

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import nodomain.freeyourgadget.gadgetbridge.BuildConfig
import nodomain.freeyourgadget.gadgetbridge.GBApplication
import nodomain.freeyourgadget.gadgetbridge.R
import nodomain.freeyourgadget.gadgetbridge.activities.workouts.WorkoutBatchExporter
import java.io.IOException
import java.text.DateFormat
import java.util.Date

class GoogleDriveWorkoutWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val context = applicationContext
        if (!isEnabled(context)) return Result.success()
        val id = inputData.getLong("workoutId", -1)
        if (id < 1) return Result.failure()
        val dest = GoogleDriveClient.linked(context) ?: return Result.failure()
        if (dest.account.id != inputData.getString("accountId") || dest.folderId != inputData.getString("folderId")) {
            return Result.success()
        }
        try {
            val token = GoogleDriveClient.backgroundToken(context, dest)
            val summary = GBApplication.acquireDbReadOnly().use {
                it.daoSession.baseActivitySummaryDao.load(id)?.apply { device }
            } ?: return Result.success()
            val parts = setOf(WorkoutBatchExporter.Part.FIT)
            val archive = WorkoutBatchExporter.export(context, listOf(summary), parts, asZip = false, retainForDrive = true).files.singleOrNull()
                ?: return Result.failure()
            try {
                // IDs are namespaced by workout timestamp to avoid reuse after a database restore.
                val recordKey = "huawei-$id-${summary.startTime.time}"
                GoogleDriveClient.uploadWorkout(context, token, dest, archive, recordKey)
                GoogleDriveClient.setWorkoutStatus(context, context.getString(R.string.drive_api_auto_uploaded_at, DateFormat.getDateTimeInstance().format(Date())))
            } finally {
                archive.delete()
            }
            return Result.success()
        } catch (e: GoogleDriveClient.ApiError) {
            GoogleDriveClient.setWorkoutStatus(context, context.getString(R.string.drive_api_http_error, e.status))
            return if ((e.status == 429 || e.status >= 500) && runAttemptCount < 3) Result.retry() else Result.failure()
        } catch (_: GoogleDriveClient.ReconnectRequired) {
            GoogleDriveClient.setWorkoutStatus(context, context.getString(R.string.drive_api_auth_error))
            return Result.failure()
        } catch (_: IOException) {
            GoogleDriveClient.setWorkoutStatus(context, context.getString(R.string.drive_api_network_error))
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        } catch (_: Exception) {
            GoogleDriveClient.setWorkoutStatus(context, context.getString(R.string.drive_api_auth_error))
            return Result.failure()
        }
    }

    companion object {
        private fun isEnabled(context: Context) = BuildConfig.DRIVE_API_ENABLED && GoogleDriveClient.autoWorkouts(context)

        @JvmStatic
        fun enqueueHuawei(context: Context, id: Long?) {
            if (id == null || !isEnabled(context)) return
            val dest = GoogleDriveClient.linked(context) ?: return
            val job = OneTimeWorkRequestBuilder<GoogleDriveWorkoutWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("workoutId" to id, "accountId" to dest.account.id, "folderId" to dest.folderId))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("gb-drive-huawei-${dest.folderId}-$id", ExistingWorkPolicy.KEEP, job)
        }
    }
}

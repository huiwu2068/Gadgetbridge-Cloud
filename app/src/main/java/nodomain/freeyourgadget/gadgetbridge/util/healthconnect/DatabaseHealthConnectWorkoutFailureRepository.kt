/*  Copyright (C) 2026 Gadgetbridge contributors

    This file is part of Gadgetbridge.

    Gadgetbridge is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    Gadgetbridge is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Affero General Public License for more details.

    You should have received a copy of the GNU Affero General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>. */
package nodomain.freeyourgadget.gadgetbridge.util.healthconnect

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nodomain.freeyourgadget.gadgetbridge.GBApplication
import org.slf4j.LoggerFactory

internal class DatabaseHealthConnectWorkoutFailureRepository : HealthConnectWorkoutFailureRepository {
    override suspend fun failedIds(summaryIds: Set<Long>): Set<Long> = withContext(Dispatchers.IO) {
        if (summaryIds.isEmpty()) return@withContext emptySet()
        try {
            GBApplication.acquireDbReadOnly().use { db ->
                db.daoSession.healthConnectWorkoutSyncFailureDao.queryBuilder().list()
                    .mapNotNullTo(HashSet()) { failure -> failure.summaryId.takeIf { it in summaryIds } }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LOG.error("Failed to read Health Connect sync failures of {} workouts", summaryIds.size, e)
            emptySet()
        }
    }

    override suspend fun failureOf(summaryId: Long) = withContext(Dispatchers.IO) {
        try {
            GBApplication.acquireDbReadOnly().use { db ->
                db.daoSession.healthConnectWorkoutSyncFailureDao.queryBuilder().where(
                        nodomain.freeyourgadget.gadgetbridge.entities.HealthConnectWorkoutSyncFailureDao.Properties.SummaryId.eq(
                            summaryId
                        )
                    ).unique()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LOG.error("Failed to read Health Connect sync failure of summary {}", summaryId, e)
            null
        }
    }

    override suspend fun recordFailure(
        summaryId: Long, deviceId: Long, timestampMillis: Long, error: String
    ) {
        withContext(Dispatchers.IO) {
            try {
                GBApplication.acquireDB().use { db ->
                    db.daoSession.healthConnectWorkoutSyncFailureDao.insertOrReplace(
                        nodomain.freeyourgadget.gadgetbridge.entities.HealthConnectWorkoutSyncFailure(
                            summaryId, deviceId, timestampMillis, error
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LOG.error("Failed to record Health Connect sync failure of summary {}", summaryId, e)
            }
        }
    }

    override suspend fun clearFailure(summaryId: Long) = withContext(Dispatchers.IO) {
        try {
            GBApplication.acquireDB().use { db ->
                db.daoSession.healthConnectWorkoutSyncFailureDao.deleteByKey(summaryId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LOG.error("Failed to clear Health Connect sync failure of summary {}", summaryId, e)
        }
    }

    private companion object {
        val LOG = LoggerFactory.getLogger(DatabaseHealthConnectWorkoutFailureRepository::class.java)
    }
}

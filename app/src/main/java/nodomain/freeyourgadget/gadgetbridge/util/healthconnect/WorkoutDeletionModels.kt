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

import nodomain.freeyourgadget.gadgetbridge.entities.BaseActivitySummary
import org.slf4j.LoggerFactory
import java.time.Instant

internal data class WorkoutSummarySnapshot(
    val summaryId: Long, val startTime: Instant, val endTime: Instant
)

private val log = LoggerFactory.getLogger(WorkoutDeletionResult::class.java)

internal fun snapshotWorkoutSummary(summary: BaseActivitySummary): WorkoutSummarySnapshot? {
    val summaryId = summary.id
    if (summaryId == null) {
        log.warn("Unable to snapshot workout for Health Connect deletion: no database id.")
        return null
    }
    return WorkoutSummarySnapshot(
        summaryId = summaryId, startTime = summary.startTime.toInstant(), endTime = summary.endTime.toInstant()
    )
}

internal sealed interface WorkoutDeletionResult {
    data class Deleted(val count: Int) : WorkoutDeletionResult
    data class NotFound(val count: Int) : WorkoutDeletionResult
    data class Skipped(val reason: SkipReason) : WorkoutDeletionResult
    data class Failed(
        val deletedCount: Int, val notFoundCount: Int, val failures: List<Failure>
    ) : WorkoutDeletionResult

    enum class SkipReason {
        HEALTH_CONNECT_DISABLED, CLIENT_UNAVAILABLE
    }

    data class Failure(
        val summaryId: Long?, val recordTypes: List<String>, val cause: Throwable?
    )
}

internal sealed interface WorkoutRecordDeletionResult {
    data object Deleted : WorkoutRecordDeletionResult
    data object NotFound : WorkoutRecordDeletionResult
    data class Failed(val recordTypes: List<String>, val cause: Throwable? = null) : WorkoutRecordDeletionResult
}

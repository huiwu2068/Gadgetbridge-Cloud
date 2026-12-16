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

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import nodomain.freeyourgadget.gadgetbridge.GBApplication
import org.slf4j.LoggerFactory

private val LOG = LoggerFactory.getLogger("AndroidHealthConnectWorkoutDeletion")

internal fun scheduleAndroidHealthConnectWorkoutDeletion(
    context: Context,
    snapshots: List<WorkoutSummarySnapshot>
) {
    if (snapshots.isEmpty()) return

    val deletionUseCase = androidHealthConnectWorkoutDeletionUseCase(context.applicationContext)
    GBApplication.app().applicationScope.launch(Dispatchers.IO) {
        when (val result = deletionUseCase.delete(snapshots)) {
            is WorkoutDeletionResult.Failed -> LOG.warn("Health Connect workout deletion failed: {}", result)
            else -> Unit
        }
    }
}
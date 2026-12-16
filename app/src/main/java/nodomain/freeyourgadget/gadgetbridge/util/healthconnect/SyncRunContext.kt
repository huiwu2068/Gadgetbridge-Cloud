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

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.Record
import java.time.Clock
import java.time.ZoneId

internal fun interface RecordWriter {
    suspend fun insertRecords(records: List<Record>, healthConnectClient: HealthConnectClient)
}

/** Values shared by every category and slice in one serialized synchronization run. */
internal data class SyncRunContext(
    val syncVersion: Long,
    val clock: Clock,
    val zoneId: ZoneId,
    val recordWriter: RecordWriter
) {
    companion object {
        internal fun create(
            zoneId: ZoneId,
            recordWriter: RecordWriter,
            clock: Clock,
        ): SyncRunContext = SyncRunContext(clock.millis(), clock, zoneId, recordWriter)
    }
}

internal data class SyncRunConfiguration(
    val clock: Clock,
    val zoneId: ZoneId
)
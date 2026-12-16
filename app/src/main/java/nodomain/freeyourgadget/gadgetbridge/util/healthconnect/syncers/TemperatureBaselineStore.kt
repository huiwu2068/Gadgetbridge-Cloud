/*  Copyright (C) 2026 Gadgetbridge contributors

    This file is part of Gadgetbridge.

    Gadgetbridge is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    Gadgetbridge is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Affero General Public License for more details.

    You should have received a copy of the GNU Affero General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>. */
package nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers

import java.util.concurrent.ConcurrentHashMap

/** Process-owned, device-keyed store for temperature baseline helpers. */
internal class TemperatureBaselineStore<T : Any> {
    private val helpers = ConcurrentHashMap<String, T>()

    fun getOrPut(deviceAddress: String, create: () -> T): T = helpers.computeIfAbsent(deviceAddress) { create() }

    fun removeStale(currentDeviceAddresses: Set<String>): List<String> =
        helpers.entries.filter { it.key !in currentDeviceAddresses }.mapNotNull { entry ->
                if (helpers.remove(entry.key, entry.value)) entry.key else null
            }
}

internal typealias TemperatureBaselineHelperCache<T> = TemperatureBaselineStore<T>

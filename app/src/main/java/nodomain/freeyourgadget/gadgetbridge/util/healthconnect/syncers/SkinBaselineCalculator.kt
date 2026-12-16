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
package nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.TemperatureSample
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.HealthConnectSampleReader
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.SyncException
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.SyncFailureKind
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.temporal.ChronoUnit

internal class SkinBaselineCalculator(
    private val deviceAddress: String, private val device: GBDevice, private val sampleReader: HealthConnectSampleReader
) {
    private val log = LoggerFactory.getLogger(SkinBaselineCalculator::class.java)
    private val mutex = Mutex()
    private val dailyAverages = LinkedHashMap<Instant, Double>()
    var currentCalculatedBaseline: Double = DEFAULT_SKIN_BASELINE_C
        private set

    suspend fun baselineForDay(dayToProcess: Instant): Double = mutex.withLock {
        val targetDayStart = dayToProcess.truncatedTo(ChronoUnit.DAYS)
        if (!dailyAverages.containsKey(targetDayStart)) {
            try {
                val dayEnd = targetDayStart.plus(1, ChronoUnit.DAYS)
                log.debug("Skin baseline '{}': reading samples for {} to {}.", deviceAddress, targetDayStart, dayEnd)
                val daySamples = sampleReader.temperatureSamples(
                    device, targetDayStart.toEpochMilli(), dayEnd.toEpochMilli()
                )
                val validSamples = daySamples.filter {
                    val temperature = it.temperature.toDouble()
                    it.temperatureType == TemperatureSample.TYPE_SKIN && temperature in MIN_PLAUSIBLE_SKIN_TEMP_C..MAX_PLAUSIBLE_SKIN_TEMP_C
                }
                if (validSamples.isNotEmpty()) {
                    val average = validSamples.map { it.temperature.toDouble() }.average()
                    dailyAverages[targetDayStart] = average
                    log.debug(
                        "Skin baseline '{}': average for {} is {}°C from {} samples.",
                        deviceAddress,
                        targetDayStart,
                        average,
                        validSamples.size
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw SyncException(
                    kind = SyncFailureKind.DATA_UNAVAILABLE,
                    message = "Failed to read skin baseline samples for device '$deviceAddress' on $targetDayStart.",
                    cause = e
                )
            }
        }

        val oldestDay = targetDayStart.minus(2, ChronoUnit.DAYS)
        val retained = dailyAverages.filterKeys { it >= oldestDay && it <= targetDayStart }.toSortedMap()
        dailyAverages.clear()
        dailyAverages.putAll(retained)

        val actualValues = dailyAverages.values
        currentCalculatedBaseline = if (actualValues.isEmpty()) {
            DEFAULT_SKIN_BASELINE_C
        } else {
            (actualValues.sum() + DEFAULT_SKIN_BASELINE_C * (3 - actualValues.size)) / 3.0
        }
        log.debug(
            "Skin baseline '{}': {}°C for {} using {} daily averages.",
            deviceAddress,
            currentCalculatedBaseline,
            targetDayStart,
            actualValues.size
        )
        currentCalculatedBaseline
    }

    private companion object {
        const val DEFAULT_SKIN_BASELINE_C = 33.0
        const val MIN_PLAUSIBLE_SKIN_TEMP_C = 15.0
        const val MAX_PLAUSIBLE_SKIN_TEMP_C = 45.0
    }
}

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
import androidx.health.connect.client.records.ExerciseRoute
import androidx.health.connect.client.records.ExerciseRouteResult
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.Record
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import nodomain.freeyourgadget.gadgetbridge.R
import org.slf4j.LoggerFactory
import kotlin.math.floor
import kotlin.time.Duration.Companion.milliseconds

/** Applies the shared batch limit and retry policy to all Health Connect record writes. */
internal class HealthConnectRecordWriter(
    private val stringProvider: HealthConnectStringProvider,
    private val retryDelay: suspend (Long) -> Unit = { delay(it.milliseconds) }
) : RecordWriter {
    private val LOG = LoggerFactory.getLogger(HealthConnectRecordWriter::class.java)
    private val cooldownState = CooldownState()

    override suspend fun insertRecords(records: List<Record>, healthConnectClient: HealthConnectClient) {
        insertRouteAwareInChunks(records, CHUNK_SIZE) { chunk ->
            insertRecordChunk(chunk, healthConnectClient)
        }
    }

    private suspend fun insertRecordChunk(records: List<Record>, healthConnectClient: HealthConnectClient) {
        if (records.isEmpty()) return

        var currentRecords = records
        var lastException: Exception?
        var ordinaryRetries = 0
        val recoveryStates = mutableMapOf<Int, RouteRecoveryState>()

        while (true) {
            try {
                if (0 < cooldownState.cooldownMs) {
                    LOG.debug("Cooldown delay:{} ms", cooldownState.cooldownMs)
                    retryDelay(cooldownState.cooldownMs)
                }
                healthConnectClient.insertRecords(currentRecords)
                cooldownState.success()
                LOG.debug("Successfully inserted {} records into Health Connect.", currentRecords.size)
                return
            } catch (e: SecurityException) {
                LOG.error("Permission error while inserting records. Aborting sync.", e)
                throw SyncException(
                    kind = SyncFailureKind.PERMISSION_DENIED, message = stringProvider.getString(
                        R.string.health_connect_permission_denied, e.localizedMessage ?: ""
                    ), cause = e
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastException = e
                val recovered = recoverOversizedRoute(currentRecords, e, recoveryStates)
                if (recovered != null) {
                    currentRecords = recovered
                    continue
                }
                if (ordinaryRetries < MAX_RETRIES) {
                    cooldownState.failure()
                    LOG.warn(
                        "Caught exception while inserting records. Retrying in ${cooldownState.cooldownMs}ms... (Attempt ${ordinaryRetries + 1}/$MAX_RETRIES)",
                        e
                    )
                    ordinaryRetries++
                } else {
                    break
                }
            }
        }

        throw SyncException(
            kind = SyncFailureKind.WRITE_REJECTED, message = stringProvider.getString(
                R.string.health_connect_sync_failed_retries, lastException.localizedMessage ?: ""
            ), cause = lastException
        )
    }

    companion object {
        internal const val CHUNK_SIZE = 200
        private val ROUTE_LOG = LoggerFactory.getLogger(HealthConnectRecordWriter::class.java)
        private const val MAX_RETRIES = 5
        private const val MAX_SIMPLIFIED_CANDIDATES = 2
        private const val ROUTE_SIZE_HEADROOM = 0.85
        private val RECORD_SIZE_REGEX = Regex("single record size limit:\\s*(\\d+),\\s*was:\\s*(\\d+)")

        private data class RouteRecoveryState(
            var simplifiedCandidates: Int = 0, var routeLessFallbackUsed: Boolean = false
        )

        internal suspend fun <T> insertInChunks(
            records: List<T>, chunkSize: Int, insertChunk: suspend (List<T>) -> Unit
        ) {
            require(chunkSize > 0) { "Chunk size must be positive" }
            records.chunked(chunkSize).forEach { chunk -> insertChunk(chunk) }
        }

        internal suspend fun insertRouteAwareInChunks(
            records: List<Record>, chunkSize: Int, insertChunk: suspend (List<Record>) -> Unit
        ) {
            require(chunkSize > 0) { "Chunk size must be positive" }
            val chunk = ArrayList<Record>(chunkSize)

            suspend fun flushChunk() {
                if (chunk.isNotEmpty()) {
                    insertChunk(chunk.toList())
                    chunk.clear()
                }
            }

            for (record in records) {
                val hasRoute = record is ExerciseSessionRecord && record.exerciseRouteResult is ExerciseRouteResult.Data
                if (hasRoute) {
                    flushChunk()
                    insertChunk(listOf(record))
                } else {
                    chunk.add(record)
                    if (chunk.size == chunkSize) flushChunk()
                }
            }
            flushChunk()
        }

        /** Rebuilds route-bearing sessions after a recognized size error. */
        private fun recoverOversizedRoute(
            records: List<Record>, e: Exception, recoveryStates: MutableMap<Int, RouteRecoveryState>
        ): List<Record>? {
            val match = RECORD_SIZE_REGEX.find(e.message ?: "") ?: return null
            val limit = match.groupValues[1].toLongOrNull() ?: return null
            val actualSize = match.groupValues[2].toLongOrNull() ?: return null
            if (limit !in 1..<actualSize) return null

            var transformedAny = false
            val result = records.mapIndexed { index, record ->
                if (record !is ExerciseSessionRecord) return@mapIndexed record
                val route =
                    (record.exerciseRouteResult as? ExerciseRouteResult.Data)?.exerciseRoute ?: return@mapIndexed record
                val points = route.route
                val state = recoveryStates.getOrPut(index) { RouteRecoveryState() }
                if (state.routeLessFallbackUsed) return@mapIndexed record

                val budget = if (state.simplifiedCandidates < MAX_SIMPLIFIED_CANDIDATES) {
                    estimateRoutePointBudget(points.size, limit, actualSize)
                } else null
                val simplified = budget?.let { ExerciseRouteSimplifier.simplify(points, it) }
                if (simplified != null && simplified.size < points.size) {
                    state.simplifiedCandidates++
                    transformedAny = true
                    ROUTE_LOG.warn(
                        "$HC_SYNC_TAG ExerciseSessionRecord route too large ({} bytes > {} limit); simplified route from {} to {} points and retrying.",
                        actualSize,
                        limit,
                        points.size,
                        simplified.size
                    )
                    rebuildSession(record, ExerciseRoute(simplified))
                } else {
                    state.routeLessFallbackUsed = true
                    transformedAny = true
                    ROUTE_LOG.warn(
                        "$HC_SYNC_TAG ExerciseSessionRecord route remains too large ({} bytes > {} limit); retrying without its {} route points.",
                        actualSize,
                        limit,
                        points.size
                    )
                    rebuildSession(record, null)
                }
            }
            return if (transformedAny) result else null
        }

        /** Error-derived budget with conservative headroom; record overhead makes it heuristic. */
        internal fun estimateRoutePointBudget(numberOfPoints: Int, limit: Long, actualSize: Long): Int {
            require(numberOfPoints >= 0) { "Route point count cannot be negative" }
            require(limit > 0) { "Record size limit must be positive" }
            require(actualSize > 0) { "Actual record size must be positive" }
            if (numberOfPoints <= 2) return numberOfPoints

            val estimate =
                floor(numberOfPoints * ROUTE_SIZE_HEADROOM * limit.toDouble() / actualSize.toDouble()).toInt()
            return estimate.coerceAtLeast(2).coerceAtMost(numberOfPoints - 1)
        }

        /** Useful for focused tests; the writer uses the stateful version above. */
        internal fun shrinkOversizedRoute(records: List<Record>, e: Exception): List<Record>? =
            recoverOversizedRoute(records, e, mutableMapOf())

        private fun rebuildSession(record: ExerciseSessionRecord, route: ExerciseRoute?): ExerciseSessionRecord =
            ExerciseSessionRecord(
                startTime = record.startTime,
                startZoneOffset = record.startZoneOffset,
                endTime = record.endTime,
                endZoneOffset = record.endZoneOffset,
                exerciseType = record.exerciseType,
                title = record.title,
                notes = record.notes,
                segments = record.segments,
                laps = record.laps,
                exerciseRoute = route,
                metadata = record.metadata
            )
    }
}

internal class CooldownState {
    var cooldownMs: Long = 0
        private set

    fun failure() {
        val next = (cooldownMs * GROW_FACTOR).coerceAtMost(MAX_COOLDOWN_MS).toLong()

        cooldownMs = if (next < INITIAL_COOLDOWN_MS) {
            INITIAL_COOLDOWN_MS
        } else {
            next
        }
    }

    fun success() {
        val decayedCooldownMs = floor(cooldownMs * DECAY_FACTOR).toLong()
        cooldownMs = if (decayedCooldownMs < MIN_COOLDOWN_MS) 0 else decayedCooldownMs
    }

    private companion object {
        const val INITIAL_COOLDOWN_MS = 2000L
        const val MAX_COOLDOWN_MS = 30_000.0
        const val MIN_COOLDOWN_MS = 100L

        const val GROW_FACTOR = 2.0
        const val DECAY_FACTOR = 0.9
    }
}

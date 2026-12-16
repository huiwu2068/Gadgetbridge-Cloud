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
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import kotlinx.coroutines.*
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers.SyncSliceContext
import org.slf4j.LoggerFactory
import java.time.Instant

internal class HealthConnectDataTypeExecutor(
    private val executionFactory: HealthConnectDataTypeExecutionFactory,
    private val stringProvider: HealthConnectStringProvider
) {
    private val log = LoggerFactory.getLogger(HealthConnectDataTypeExecutor::class.java)
    private val sliceSyncLoop = HealthConnectSliceSyncLoop()

    internal suspend fun execute(
        address: String,
        device: GBDevice,
        healthConnectDevice: Device,
        dataType: HealthConnectDataType,
        healthConnectClient: HealthConnectClient,
        statusReporter: HealthConnectSyncStatusReporter,
        grantedPermissions: Set<String>,
        runContext: SyncRunContext
    ): DataTypeRunResult {
        currentCoroutineContext().ensureActive()
        log.debug("{} Checking data type {} for device {}", HC_SYNC_TAG, dataType.name, device.aliasOrName)
        val requiredPermissions = HealthConnectPermissionManager.getRequiredPermissionsForDataType(dataType)
        if (requiredPermissions.none { it in grantedPermissions }) {
            log.info(
                "{} Skipping sync for HealthConnectDataType '{}' on device {}: None of the required Health Connect permissions are granted. Needed: {}, Have: {}",
                HC_SYNC_TAG,
                dataType.name,
                device.aliasOrName,
                requiredPermissions,
                grantedPermissions.intersect(requiredPermissions)
            )
            return DataTypeRunResult.skipped(address, dataType, DataTypeSkipReason.NO_PERMISSION)
        }

        val timestampRange = when (val rangeResolution = executionFactory.resolveRange(device, dataType, runContext)) {
            is SyncRangeResolution.Available -> rangeResolution.range
            SyncRangeResolution.UnsupportedDevice -> return DataTypeRunResult.skipped(
                address,
                dataType,
                DataTypeSkipReason.UNSUPPORTED_DEVICE
            )

            SyncRangeResolution.MissingStart -> return DataTypeRunResult.skipped(
                address,
                dataType,
                DataTypeSkipReason.NO_STARTING_SAMPLES
            )

            SyncRangeResolution.MissingEnd -> return DataTypeRunResult.skipped(
                address,
                dataType,
                DataTypeSkipReason.NO_ENDING_SAMPLES
            )

            SyncRangeResolution.DataUnavailable -> return DataTypeRunResult.skipped(
                address,
                dataType,
                DataTypeSkipReason.DATA_UNAVAILABLE
            )

            is SyncRangeResolution.Failed -> return DataTypeRunResult(
                deviceAddress = address,
                dataType = dataType,
                recordsByCategory = emptyMap(),
                status = DataTypeRunStatus.Failed(rangeResolution.cause)
            )
        }
        if (!timestampRange.endInclusive.isAfter(timestampRange.startExclusive)) {
            return DataTypeRunResult.skipped(address, dataType, DataTypeSkipReason.NO_NEW_DATA)
        }

        val startedSession = try {
            executionFactory.startSession(dataType, device)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return DataTypeRunResult(
                deviceAddress = address,
                dataType = dataType,
                recordsByCategory = emptyMap(),
                status = DataTypeRunStatus.Failed(e)
            )
        }
        val handler = startedSession.handler
        val execution = SyncDataTypeContext(
            device = device,
            dataType = dataType,
            healthConnectClient = healthConnectClient,
            metadata = SyncMetadataFactory.forDataType(healthConnectDevice, dataType),
            grantedPermissions = grantedPermissions,
            runContext = runContext,
            handler = handler,
            session = startedSession.session
        )
        val checkpointProgress = SyncCheckpointProgress(timestampRange.startExclusive)
        val outcome = try {
            sliceSyncLoop.run(
                execution = execution,
                rangeStart = timestampRange.startExclusive,
                rangeEnd = timestampRange.endInclusive,
                checkpointProgress = checkpointProgress,
                eventSink = HealthConnectSliceProgressReporter(
                    statusReporter = statusReporter,
                    deviceName = device.aliasOrName,
                    stringProvider = stringProvider,
                    runContext = runContext
                )
            )
        } catch (e: CancellationException) {
            val commitError = try {
                withContext(NonCancellable) {
                    commitDataType(execution, checkpointProgress.cursor)
                }
            } catch (commitCancellation: CancellationException) {
                e.addSuppressed(commitCancellation)
                null
            }
            if (commitError != null && commitError !== e) e.addSuppressed(commitError)
            throw e
        } catch (e: Exception) {
            val persistenceError = withContext(NonCancellable) {
                commitDataType(execution, checkpointProgress.cursor)
            }
            if (persistenceError != null) e.addSuppressed(persistenceError)
            log.error(
                "{} Unexpected failure processing {}({}); preserving completed slice progress and continuing other data types.",
                HC_SYNC_TAG,
                device.aliasOrName,
                dataType.name,
                e
            )
            return DataTypeRunResult(
                deviceAddress = address,
                dataType = dataType,
                recordsByCategory = checkpointProgress.recordsByCategory,
                status = DataTypeRunStatus.Failed(e),
                recordsSkipped = checkpointProgress.recordsSkipped
            )
        }
        val persistenceError = withContext(NonCancellable) {
            commitDataType(execution, outcome.checkpoint)
        }
        val error = outcome.failure ?: persistenceError
        return DataTypeRunResult(
            deviceAddress = address,
            dataType = dataType,
            recordsByCategory = outcome.recordsByCategory,
            recordsSkipped = outcome.recordsSkipped,
            status = when {
                error != null -> DataTypeRunStatus.Failed(error)
                else -> DataTypeRunStatus.Completed(outcome.checkpoint)
            }
        )
    }

    private suspend fun commitDataType(execution: SyncDataTypeContext, cursor: Instant): Throwable? {
        log.info(
            "{} Updating Health Connect sync state for device {}, data type {} to timestamp: {}",
            HC_SYNC_TAG,
            execution.device.aliasOrName,
            execution.dataType.name,
            cursor
        )
        val error = captureSyncPersistenceFailure {
            execution.session.commit(executionFactory.stateRepository, cursor)
        }
        if (error != null) {
            log.error(
                "{} Error committing Health Connect sync state for device {}, data type {}: {}",
                HC_SYNC_TAG,
                execution.device.aliasOrName,
                execution.dataType.name,
                error.localizedMessage,
                error
            )
        }
        return error
    }
}

internal data class SyncDataTypeContext(
    val device: GBDevice,
    val dataType: HealthConnectDataType,
    val healthConnectClient: HealthConnectClient,
    val metadata: Metadata,
    val grantedPermissions: Set<String>,
    val runContext: SyncRunContext,
    val handler: HealthConnectDataTypeHandler,
    val session: HealthConnectDataTypeHandler.DataTypeSession
) {
    fun toSliceContext(start: Instant, end: Instant) = SyncSliceContext(
        healthConnectClient = healthConnectClient,
        gbDevice = device,
        metadata = metadata,
        sliceStartBoundary = start,
        sliceEndBoundary = end,
        grantedPermissions = grantedPermissions,
        runContext = runContext
    )
}

internal data class DataTypeRunOutcome(
    val recordsByCategory: Map<ReportCategory, Int>,
    val recordsSkipped: Int,
    val checkpoint: Instant,
    val failure: Throwable?
)

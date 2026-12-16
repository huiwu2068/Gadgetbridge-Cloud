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
import androidx.health.connect.client.HealthConnectClient
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/** Serializes permission maintenance and sync-state mutations against Health Connect runs. */
internal class HealthConnectPermissionMaintenance(
    private val permissionRepository: HealthConnectPermissionStore,
    private val userSettings: HealthConnectUserSettings,
    private val permissionService: HealthConnectPermissionService,
    private val syncStateRepository: HealthConnectSyncStateRepository,
    private val clientFactory: HealthConnectClientFactory
) {
    private val log = LoggerFactory.getLogger(HealthConnectPermissionMaintenance::class.java)

    suspend fun setResetNeeded(needed: Boolean) = HealthConnectSyncCoordinator.runSerialized {
        permissionRepository.setResetNeeded(needed)
        log.info("Set Health Connect reset prompt flag to {}", needed)
    }

    suspend fun checkPermissionChange() = HealthConnectSyncCoordinator.runSerialized {
        if (!userSettings.isHealthConnectEnabled() || permissionRepository.lastGrantedPermissions()
                .isEmpty()
        ) return@runSerialized

        val client = clientFactory.create() ?: return@runSerialized
        val currentPermissions = getGrantedPermissionsOrNull(client, "Failed to get current Health Connect permissions")
            ?: return@runSerialized
        val oldPermissions = permissionRepository.lastGrantedPermissions()
        val newPermissions =
            currentPermissions.intersect(HealthConnectPermissionManager.getRequiredHealthConnectPermissions())

        if (newPermissions != oldPermissions) {
            log.info(
                "Health Connect permissions changed outside the app flow. Old: {}, new: {}",
                oldPermissions.size,
                newPermissions.size
            )
            permissionRepository.storeLastGrantedPermissions(newPermissions)
            if (newPermissions.isEmpty() && oldPermissions.isNotEmpty()) {
                log.info("All Health Connect permissions have been revoked.")
                permissionRepository.setResetNeeded(true)
            }
        }
    }

    suspend fun checkAndRectifyPermissions(context: Context) = HealthConnectSyncCoordinator.runSerialized {
        log.info("Proactive Health Connect permission check starting.")
        val client = clientFactory.create()
        if (client == null) {
            log.warn("Proactive permission check: HealthConnectClient initialization failed.")
            return@runSerialized
        }

        val oldPermissions = permissionRepository.lastGrantedPermissions()
        val systemPermissions = getGrantedPermissionsOrNull(client, "Failed to read granted Health Connect permissions")
            ?: return@runSerialized
        val newPermissions =
            systemPermissions.intersect(HealthConnectPermissionManager.getRequiredHealthConnectPermissions())
        val analysis = permissionService.analyzePermissionChange(context, newPermissions, oldPermissions)
        if (analysis.permissionsActuallyChanged) permissionRepository.storeLastGrantedPermissions(newPermissions)
        permissionRepository.setResetNeeded(analysis.shouldPromptForDaoReset)
    }

    suspend fun clearAllSyncStates(context: Context) = HealthConnectSyncCoordinator.runSerialized {
        syncStateRepository.clearAll()
        HealthConnectWorkoutSync.notifyStateChanged(context)
        permissionRepository.setResetNeeded(false)
    }

    suspend fun resetSyncState(
        context: Context,
        gbDevice: nodomain.freeyourgadget.gadgetbridge.impl.GBDevice,
        dataType: HealthConnectDataType
    ) = HealthConnectSyncCoordinator.runSerialized {
        try {
            syncStateRepository.resetSyncState(gbDevice, dataType)
            HealthConnectWorkoutSync.notifyStateChanged(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Failed to reset Health Connect sync state for {}({}).", gbDevice.aliasOrName, dataType.name, e)
        }
    }


    private suspend fun getGrantedPermissionsOrNull(client: HealthConnectClient, message: String): Set<String>? = try {
        client.permissionController.getGrantedPermissions()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.error(message, e)
        null
    }
}

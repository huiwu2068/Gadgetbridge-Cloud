/*  Copyright (C) 2025-2026 Gideon Zenz, Thomas Kuehne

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
import androidx.fragment.app.FragmentActivity
import androidx.health.connect.client.HealthConnectClient
import kotlinx.coroutines.CancellationException
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.util.GB
import org.slf4j.LoggerFactory
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.HealthConnectDataType as DomainHealthConnectDataType

data class PermissionsResultOutcome(
    val success: Boolean,
    val healthConnectClient: HealthConnectClient?,
    val message: String?, // For toasts/UI feedback
    val messageType: Int = GB.INFO,
    val requiresUiRefresh: Boolean = false, // If UI needs to update based on permission change
    val startSync: Boolean = false, // If a sync should be initiated
    val promptForFullDaoReset: Boolean = false // True if UI should prompt user for full DAO reset
)

object HealthConnectPermissionManager {

    private val LOG = LoggerFactory.getLogger(HealthConnectPermissionManager::class.java)


    const val PREF_KEY_LAST_GRANTED_HC_PERMISSIONS = "health_connect_last_granted_permissions"
    const val PREF_KEY_HC_PROMPT_FOR_FULL_DAO_RESET = "health_connect_prompt_for_full_dao_reset"

    /** Retained to preserve the Java-visible API; internal code should use the domain enum. */
    @Deprecated("Use the module-level HealthConnectDataType")
    enum class HealthConnectDataType {
        ACTIVITY,
        FLOORS_CLIMBED,
        SLEEP,
        VO2MAX,
        HRV,
        WEIGHT,
        HEIGHT,
        BODY_COMPOSITION,
        BODY_FAT,
        BONE_MASS,
        BODY_WATER_MASS,
        LEAN_BODY_MASS,
        SPO2,
        TEMPERATURE,
        RESPIRATORY_RATE,
        RESTING_HEART_RATE,
        BASAL_METABOLIC_RATE,
        BLOOD_GLUCOSE,
        BLOOD_PRESSURE,
        HYDRATION,
        WORKOUTS
    }

    @JvmStatic
    fun getRequiredPermissionsForDataType(dataType: HealthConnectPermissionManager.HealthConnectDataType): Set<String> =
        getRequiredPermissionsForDataType(dataType.toDomainDataType())

    internal fun getRequiredPermissionsForDataType(dataType: DomainHealthConnectDataType): Set<String> =
        HealthConnectDataTypeRegistry.definition(dataType).requiredPermissions

    internal fun getRecordingMethodForDataType(dataType: DomainHealthConnectDataType): RecordingMethod =
        HealthConnectDataTypeRegistry.definition(dataType).recordingMethod

    @JvmStatic
    fun getRequiredHealthConnectPermissions(): Set<String> {
        return DomainHealthConnectDataType.entries
            .flatMap { getRequiredPermissionsForDataType(it) }
            .toSet()
    }

    @JvmStatic
    suspend fun isHealthConnectPermissionResetNeeded(context: Context): Boolean =
        androidHealthConnectPermissionComponents(context).settings.isResetNeeded()

    @JvmStatic
    suspend fun setHealthConnectPermissionResetNeeded(context: Context, needed: Boolean) =
        androidHealthConnectPermissionComponents(context).maintenance.setResetNeeded(needed)

    @JvmStatic
    suspend fun handlePermissionsResult(
        context: Context,
        grantedPermissionsFromFlow: Set<String>
    ): PermissionsResultOutcome =
        HealthConnectSyncCoordinator.runSerialized {
            val healthConnectClient = HealthConnectClientProvider.healthConnectInit(context)
            androidHealthConnectPermissionComponents(context).service
                .handlePermissionsResult(context, grantedPermissionsFromFlow, healthConnectClient)
        }

    @JvmStatic
    suspend fun isHealthConnectEnabled(context: Context): Boolean {
        val settings = androidHealthConnectPermissionComponents(context).settings
        return settings.isHealthConnectEnabled() && settings.lastGrantedPermissions().isNotEmpty()
    }

    suspend fun checkPermissionChange(context: Context) =
        androidHealthConnectPermissionComponents(context).maintenance.checkPermissionChange()


    @JvmStatic
    suspend fun checkAndRectifyPermissions(context: Context) =
        androidHealthConnectPermissionComponents(context).maintenance.checkAndRectifyPermissions(context)

    internal suspend fun getGrantedPermissionsOrNull(
        client: HealthConnectClient,
        errorMessage: String
    ): Set<String>? = try {
        client.permissionController.getGrantedPermissions()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        LOG.error(errorMessage, e)
        null
    }

    @JvmStatic
    suspend fun clearAllSyncStates(context: Context) =
        androidHealthConnectPermissionComponents(context).maintenance.clearAllSyncStates(context)

    @JvmStatic
    suspend fun resetSyncState(context: Context, gbDevice: GBDevice, dataType: HealthConnectDataType) =
        resetSyncState(context, gbDevice, dataType.toDomainDataType())

    internal suspend fun resetSyncState(context: Context, gbDevice: GBDevice, dataType: DomainHealthConnectDataType) =
        androidHealthConnectPermissionComponents(context).maintenance.resetSyncState(context, gbDevice, dataType)

    @JvmStatic
    fun showResetDialogIfNecessary(activity: FragmentActivity) =
        HealthConnectPermissionUiAdapter.showResetDialogIfNecessary(activity)
}

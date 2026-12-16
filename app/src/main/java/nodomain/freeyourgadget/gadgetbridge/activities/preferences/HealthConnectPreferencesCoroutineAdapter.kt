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
package nodomain.freeyourgadget.gadgetbridge.activities.preferences

import android.content.Context
import androidx.fragment.app.Fragment
import androidx.health.connect.client.HealthConnectClient
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.HealthConnectPermissionManager
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.PermissionsResultOutcome
import java.util.function.Consumer

object HealthConnectPreferencesCoroutineAdapter {
    @JvmStatic
    fun fetchGrantedPermissions(
        fragment: Fragment,
        client: HealthConnectClient,
        onResult: Consumer<Set<String>?>
    ) {
        fragment.lifecycleScope.launch {
            onResult.accept(getGrantedHealthConnectPermissions(client))
        }
    }

    @JvmStatic
    fun handlePermissionResult(
        fragment: Fragment,
        context: Context,
        grantedPermissions: Set<String>,
        onResult: Consumer<PermissionsResultOutcome>
    ) {
        fragment.lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                HealthConnectPermissionManager.handlePermissionsResult(context.applicationContext, grantedPermissions)
            }
            onResult.accept(outcome)
        }
    }

    @JvmStatic
    fun checkPermissionState(fragment: Fragment, context: Context, onResult: Consumer<Boolean>) {
        fragment.lifecycleScope.launch {
            val applicationContext = context.applicationContext
            withContext(Dispatchers.IO) {
                HealthConnectPermissionManager.checkPermissionChange(applicationContext)
            }
            onResult.accept(HealthConnectPermissionManager.isHealthConnectPermissionResetNeeded(applicationContext))
        }
    }
}
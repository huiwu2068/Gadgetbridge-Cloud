/*  Copyright (C) 2026 Dany Mestas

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

import nodomain.freeyourgadget.gadgetbridge.GBApplication
import nodomain.freeyourgadget.gadgetbridge.database.DBHelper
import nodomain.freeyourgadget.gadgetbridge.entities.BaseActivitySummary
import nodomain.freeyourgadget.gadgetbridge.test.TestBase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.Date

class HealthConnectWorkoutSyncTest : TestBase() {
    private val failureRepository = DatabaseHealthConnectWorkoutFailureRepository()

    @Before
    override fun setUp() {
        super.setUp()
        daoSession.healthConnectSyncStateDao.deleteAll()
        daoSession.healthConnectSleepSessionDao.deleteAll()
        daoSession.healthConnectWorkoutSyncFailureDao.deleteAll()
        dbHandler?.close()
        dbHandler = null
    }

    private fun summary(id: Long?, deviceId: Long) =
        BaseActivitySummary().apply {
            this.id = id
            this.deviceId = deviceId
            startTime = Date(1_000_000)
            endTime = Date(2_000_000)
        }

    @Test
    fun workoutWithoutFailureIsNotListed() = runBlocking {
        assertEquals(emptySet<Long>(), failureRepository.failedIds(setOf(10)))
    }

    @Test
    fun failureIsListedUntilCleared() = runBlocking {
        val workout = summary(10, 1)
        val other = summary(11, 1)
        failureRepository.recordFailure(10, 1, 1_000_000L, "boom")

        assertEquals(setOf(10L), failureRepository.failedIds(setOf(10, 11)))
        assertEquals("boom", failureRepository.failureOf(10)?.error)

        failureRepository.clearFailure(10)
        assertEquals(emptySet<Long>(), failureRepository.failedIds(setOf(10, 11)))
        assertNull(failureRepository.failureOf(10))
    }

    @Test
    fun onlyFailuresOfTheGivenSummariesAreListed() = runBlocking {
        failureRepository.recordFailure(10, 1, 1_000_000L, "boom")
        assertEquals(emptySet<Long>(), failureRepository.failedIds(setOf(11)))
    }

    @Test
    fun summariesWithoutIdAreIgnored() = runBlocking {
        assertEquals(emptySet<Long>(), failureRepository.failedIds(emptySet()))
    }

    @Test
    fun resettingWorkoutsOfOneDeviceClearsItsFailuresOnly() = runBlocking {
        val device = GBApplication.acquireDB().use { db ->
            DBHelper.getDevice(createDummyGDevice("00:00:00:00:00:01"), db.daoSession).id!!
        }
        val other = GBApplication.acquireDB().use { db ->
            DBHelper.getDevice(createDummyGDevice("00:00:00:00:00:02"), db.daoSession).id!!
        }
        val failed = summary(10, device)
        val otherFailed = summary(11, other)
        failureRepository.recordFailure(10, device, 1_000_000L, "boom")
        failureRepository.recordFailure(11, other, 1_000_000L, "boom")

        DatabaseHealthConnectSyncStateRepository().resetSyncState(
            createDummyGDevice("00:00:00:00:00:01"),
            HealthConnectDataType.WORKOUTS
        )

        assertEquals(setOf(11L), failureRepository.failedIds(setOf(10, 11)))
        assertNull(failureRepository.failureOf(10))
    }
}

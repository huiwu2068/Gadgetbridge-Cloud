package nodomain.freeyourgadget.gadgetbridge.util.healthconnect

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.metadata.Device
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice
import nodomain.freeyourgadget.gadgetbridge.model.DeviceType
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.HealthConnectDataType
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers.SyncerStatistics
import nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers.WeightSyncer
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class HealthConnectDataTypeExecutorTest {
    private val zoneId = ZoneId.of("UTC")
    private val start = Instant.parse("2024-01-01T00:00:00Z")
    private val device = GBDevice("00:11:22:33:44:55", "Test", "Test", "Test", DeviceType.TEST)
    private val client = Mockito.mock(HealthConnectClient::class.java)
    private val handler = HealthConnectDataTypeHandler.Standard(HealthConnectDataType.WEIGHT, WeightSyncer)

    @Test
    fun `slice loop stops between slices when cancelled and preserves last checkpoint`() = runBlocking {
        val settings = TestHealthConnectSettings()
        val services = testHealthConnectSyncServices(settings = settings)
        val nextCheckpoint = start.plusSeconds(600)
        var sliceCalls = 0
        val events = mutableListOf<SliceProgressEvent>()
        val session = session(
            sync = {
                sliceCalls++
                val result = DataTypeSliceResult.standard(
                    listOf(
                        SyncerStatistics(
                            recordsSynced = 1,
                            reportCategory = ReportCategory.WEIGHT,
                            checkpoint = nextCheckpoint
                        )
                    ),
                    start.plusSeconds(24 * 60 * 60L)
                )
                if (sliceCalls == 1) currentCoroutineContext().cancel()
                result
            }
        )
        val execution = execution(services, session)
        val checkpointProgress = SyncCheckpointProgress(start)

        val run = async {
            HealthConnectSliceSyncLoop().run(
                execution = execution,
                rangeStart = start,
                rangeEnd = start.plusSeconds(2 * 24 * 60 * 60L),
                checkpointProgress = checkpointProgress,
                eventSink = SliceProgressEventSink { events.add(it) }
            )
        }
        try {
            run.await()
            fail("Expected cancellation between slices")
        } catch (_: CancellationException) {
            // Expected: the first slice is checkpointed before the next iteration checks cancellation.
        }

        assertEquals(1, sliceCalls)
        assertEquals(nextCheckpoint, checkpointProgress.cursor)
        assertEquals(1, events.size)
        assertTrue(events.single() is SliceProgressEvent.Started)
        assertEquals(start, events.single().window.start)
    }

    @Test
    fun `slice loop stops on partial component failure and preserves the prior checkpoint`() = runBlocking {
        val settings = TestHealthConnectSettings()
        val services = testHealthConnectSyncServices(settings = settings)
        val partialFailure = IllegalStateException("one record failed")
        var sliceCalls = 0
        val firstCheckpoint = start.plusSeconds(600)
        val lastCheckpoint = start.plusSeconds(90_000)
        val session = session(
            sync = {
                sliceCalls++
                if (sliceCalls == 1) {
                    DataTypeSliceResult.standard(
                        listOf(SyncerStatistics(recordsSynced = 2, reportCategory = ReportCategory.WEIGHT, checkpoint = firstCheckpoint)),
                        start.plusSeconds(24 * 60 * 60L)
                    )
                } else {
                    DataTypeSliceResult.standard(
                        listOf(
                            SyncerStatistics(
                                recordsSynced = 1,
                                reportCategory = ReportCategory.WEIGHT,
                                checkpoint = lastCheckpoint,
                                failures = listOf(partialFailure)
                            )
                        ),
                        start.plusSeconds(2 * 24 * 60 * 60L)
                    )
                }
            }
        )

        val outcome = HealthConnectSliceSyncLoop().run(
            execution = execution(services, session),
            rangeStart = start,
            rangeEnd = start.plusSeconds(2 * 24 * 60 * 60L),
            checkpointProgress = SyncCheckpointProgress(start),
            eventSink = SliceProgressEventSink { }
        )

        assertEquals(2, sliceCalls)
        assertEquals(firstCheckpoint, outcome.checkpoint)
        assertEquals(mapOf(ReportCategory.WEIGHT to 3), outcome.recordsByCategory)
        assertSame(partialFailure, outcome.failure)
    }

    @Test
    fun `slice failure emits ordered started and failed progress events`() = runBlocking {
        val services = testHealthConnectSyncServices()
        val failure = SyncException(SyncFailureKind.DATA_UNAVAILABLE, "provider failure")
        val events = mutableListOf<SliceProgressEvent>()
        val session = session(sync = { throw failure })

        val outcome = HealthConnectSliceSyncLoop().run(
            execution = execution(services, session),
            rangeStart = start,
            rangeEnd = start.plusSeconds(600),
            checkpointProgress = SyncCheckpointProgress(start),
            eventSink = SliceProgressEventSink { events.add(it) }
        )

        assertEquals(2, events.size)
        assertTrue(events[0] is SliceProgressEvent.Started)
        assertTrue(events[1] is SliceProgressEvent.Failed)
        assertSame(failure, (events[1] as SliceProgressEvent.Failed).cause)
        assertSame(failure, outcome.failure)
    }

    @Test
    fun `executor commits completed slices but not an interrupted slice`() = runBlocking {
        val settings = TestHealthConnectSettings()
        val services = testHealthConnectSyncServices(settings = settings)
        val repository = TestHealthConnectSyncStateRepository()
        val completedCheckpoint = start.plusSeconds(600)
        var sliceCalls = 0
        val session = session(
            sync = {
                sliceCalls++
                if (sliceCalls == 1) {
                    DataTypeSliceResult.standard(
                        listOf(
                            SyncerStatistics(
                                recordsSynced = 1,
                                reportCategory = ReportCategory.WEIGHT,
                                checkpoint = completedCheckpoint
                            )
                        ),
                        start.plusSeconds(24 * 60 * 60L)
                    )
                } else {
                    currentCoroutineContext().cancel()
                    awaitCancellation()
                }
            },
            commit = { gbDevice, cursor ->
                repository.commitProgress(gbDevice, HealthConnectDataType.WEIGHT, cursor)
            }
        )
        val executor = HealthConnectDataTypeExecutor(
            executionFactory = executionFactory(
                stateRepository = repository,
                services = services,
                rangeResolver = HealthConnectSyncRangeResolver { _, _, _ ->
                    SyncRangeResolution.Available(SyncRange(start, start.plusSeconds(2 * 24 * 60 * 60L)))
                },
                sessionProvider = HealthConnectDataTypeSessionProvider { _, _, _ ->
                    StartedDataTypeSession(handler, session)
                }
            ),
            stringProvider = services.stringProvider
        )
        val run = async {
            executor.execute(
                address = device.address,
                device = device,
                healthConnectDevice = Device(type = Device.TYPE_WATCH, manufacturer = "test", model = "test"),
                dataType = HealthConnectDataType.WEIGHT,
                healthConnectClient = client,
                statusReporter = statusReporter(settings),
                grantedPermissions = HealthConnectPermissionManager.getRequiredPermissionsForDataType(HealthConnectDataType.WEIGHT),
                runContext = SyncRunContext.create(
                    zoneId = zoneId,
                    recordWriter = services.recordWriter,
                    clock = Clock.fixed(start, zoneId)
                )
            )
        }

        try {
            run.await()
            fail("Expected cancellation during the second slice")
        } catch (_: CancellationException) {
            // The executor commits the first slice's checkpoint before rethrowing cancellation.
        }

        assertEquals(2, sliceCalls)
        assertEquals(completedCheckpoint, repository.cursor(device, HealthConnectDataType.WEIGHT))
    }

    @Test
    fun `executor attaches checkpoint commit failure to cancellation`() = runBlocking {
        val settings = TestHealthConnectSettings()
        val services = testHealthConnectSyncServices(settings = settings)
        val commitFailure = IllegalStateException("cursor write failed")
        val session = session(
            sync = { throw CancellationException("slice cancelled") },
            commit = { _, _ -> throw commitFailure }
        )
        val executor = HealthConnectDataTypeExecutor(
            executionFactory = executionFactory(
                stateRepository = TestHealthConnectSyncStateRepository(),
                services = services,
                rangeResolver = HealthConnectSyncRangeResolver { _, _, _ ->
                    SyncRangeResolution.Available(SyncRange(start, start.plusSeconds(600)))
                },
                sessionProvider = HealthConnectDataTypeSessionProvider { _, _, _ ->
                    StartedDataTypeSession(handler, session)
                }
            ),
            stringProvider = services.stringProvider
        )
        try {
            executor.execute(
                address = device.address,
                device = device,
                healthConnectDevice = Device(type = Device.TYPE_WATCH, manufacturer = "test", model = "test"),
                dataType = HealthConnectDataType.WEIGHT,
                healthConnectClient = client,
                statusReporter = statusReporter(settings),
                grantedPermissions = HealthConnectPermissionManager.getRequiredPermissionsForDataType(HealthConnectDataType.WEIGHT),
                runContext = SyncRunContext.create(
                    zoneId = zoneId,
                    recordWriter = services.recordWriter,
                    clock = Clock.fixed(start, zoneId)
                )
            )
            fail("Expected cancellation during the slice")
        } catch (e: CancellationException) {
            assertTrue(e.suppressed.any { (it as? SyncException)?.cause === commitFailure })
        }
    }

    @Test
    fun `executor reports cursor commit failure after partial slice processing`() = runBlocking {
        val settings = TestHealthConnectSettings()
        val services = testHealthConnectSyncServices(settings = settings)
        val commitFailure = IllegalStateException("cursor write failed")
        val repository = FailingCommitRepository(commitFailure)
        val checkpoint = start.plusSeconds(600)
        val session = session(
            sync = {
                DataTypeSliceResult.standard(
                    listOf(SyncerStatistics(recordsSynced = 1, reportCategory = ReportCategory.WEIGHT, checkpoint = checkpoint)),
                    start.plusSeconds(24 * 60 * 60L)
                )
            },
            commit = { gbDevice, cursor -> repository.commitProgress(gbDevice, HealthConnectDataType.WEIGHT, cursor) }
        )
        val executor = HealthConnectDataTypeExecutor(
            executionFactory = executionFactory(
                stateRepository = repository,
                services = services,
                rangeResolver = HealthConnectSyncRangeResolver { _, _, _ ->
                    SyncRangeResolution.Available(SyncRange(start, checkpoint))
                },
                sessionProvider = HealthConnectDataTypeSessionProvider { _, _, _ ->
                    StartedDataTypeSession(handler, session)
                }
            ),
            stringProvider = services.stringProvider
        )

        val result = executor.execute(
            address = device.address,
            device = device,
            healthConnectDevice = Device(type = Device.TYPE_WATCH, manufacturer = "test", model = "test"),
            dataType = HealthConnectDataType.WEIGHT,
            healthConnectClient = client,
            statusReporter = statusReporter(settings),
            grantedPermissions = HealthConnectPermissionManager.getRequiredPermissionsForDataType(HealthConnectDataType.WEIGHT),
            runContext = SyncRunContext.create(
                zoneId = zoneId,
                recordWriter = services.recordWriter,
                clock = Clock.fixed(start, zoneId)
            )
        )

        assertEquals(mapOf(ReportCategory.WEIGHT to 1), result.recordsByCategory)
        val persistenceFailure = (result.status as DataTypeRunStatus.Failed).cause as SyncException
        assertEquals(SyncFailureKind.PERSISTENCE_FAILED, persistenceFailure.kind)
        assertSame(commitFailure, persistenceFailure.cause)
    }

    @Test
    fun `executor isolates unexpected slice failure and commits completed progress`() = runBlocking {
        val settings = TestHealthConnectSettings()
        val services = testHealthConnectSyncServices(settings = settings)
        val repository = TestHealthConnectSyncStateRepository()
        val completedCheckpoint = start.plusSeconds(600)
        val failure = IllegalStateException("record conversion failed")
        var sliceCalls = 0
        val session = session(
            sync = {
                sliceCalls++
                if (sliceCalls == 1) {
                    DataTypeSliceResult.standard(
                        listOf(
                            SyncerStatistics(
                                recordsSynced = 1,
                                recordsSkipped = 2,
                                reportCategory = ReportCategory.WEIGHT,
                                checkpoint = completedCheckpoint
                            )
                        ),
                        start.plusSeconds(24 * 60 * 60L)
                    )
                } else {
                    throw failure
                }
            },
            commit = { gbDevice, cursor ->
                repository.commitProgress(gbDevice, HealthConnectDataType.WEIGHT, cursor)
            }
        )
        val executor = HealthConnectDataTypeExecutor(
            executionFactory = executionFactory(
                stateRepository = repository,
                services = services,
                rangeResolver = HealthConnectSyncRangeResolver { _, _, _ ->
                    SyncRangeResolution.Available(SyncRange(start, start.plusSeconds(2 * 24 * 60 * 60L)))
                },
                sessionProvider = HealthConnectDataTypeSessionProvider { _, _, _ ->
                    StartedDataTypeSession(handler, session)
                }
            ),
            stringProvider = services.stringProvider
        )

        val result = executor.execute(
            address = device.address,
            device = device,
            healthConnectDevice = Device(type = Device.TYPE_WATCH, manufacturer = "test", model = "test"),
            dataType = HealthConnectDataType.WEIGHT,
            healthConnectClient = client,
            statusReporter = statusReporter(settings),
            grantedPermissions = HealthConnectPermissionManager.getRequiredPermissionsForDataType(HealthConnectDataType.WEIGHT),
            runContext = SyncRunContext.create(
                zoneId = zoneId,
                recordWriter = services.recordWriter,
                clock = Clock.fixed(start, zoneId)
            )
        )

        assertEquals(2, sliceCalls)
        assertEquals(completedCheckpoint, repository.cursor(device, HealthConnectDataType.WEIGHT))
        assertEquals(mapOf(ReportCategory.WEIGHT to 1), result.recordsByCategory)
        assertEquals(2, result.recordsSkipped)
        assertSame(failure, (result.status as DataTypeRunStatus.Failed).cause)
    }

    @Test
    fun `executor turns range read failures into typed data type failures`() = runBlocking {
        val settings = TestHealthConnectSettings()
        val services = testHealthConnectSyncServices(settings = settings)
        val readFailure = IllegalStateException("sample read failed")
        val executor = HealthConnectDataTypeExecutor(
            executionFactory = executionFactory(
                stateRepository = TestHealthConnectSyncStateRepository(),
                services = services,
                rangeResolver = HealthConnectSyncRangeResolver { _, _, _ -> SyncRangeResolution.Failed(readFailure) }
            ),
            stringProvider = services.stringProvider
        )

        val result = executor.execute(
            address = device.address,
            device = device,
            healthConnectDevice = Device(type = Device.TYPE_WATCH, manufacturer = "test", model = "test"),
            dataType = HealthConnectDataType.WEIGHT,
            healthConnectClient = client,
            statusReporter = statusReporter(settings),
            grantedPermissions = HealthConnectPermissionManager.getRequiredPermissionsForDataType(HealthConnectDataType.WEIGHT),
            runContext = SyncRunContext.create(
                zoneId = zoneId,
                recordWriter = services.recordWriter,
                clock = Clock.fixed(start, zoneId)
            )
        )

        assertTrue(result.status is DataTypeRunStatus.Failed)
        assertSame(readFailure, (result.status as DataTypeRunStatus.Failed).cause)
    }

    private fun execution(
        services: HealthConnectSyncServices,
        session: HealthConnectDataTypeHandler.DataTypeSession
    ): SyncDataTypeContext = SyncDataTypeContext(
        device = device,
        dataType = HealthConnectDataType.WEIGHT,
        healthConnectClient = client,
        metadata = SyncMetadataFactory.forDataType(
            Device(type = Device.TYPE_WATCH, manufacturer = "test", model = "test"),
            HealthConnectDataType.WEIGHT
        ),
        grantedPermissions = HealthConnectPermissionManager.getRequiredPermissionsForDataType(HealthConnectDataType.WEIGHT),
        runContext = SyncRunContext.create(
            zoneId = zoneId,
            recordWriter = services.recordWriter,
            clock = Clock.fixed(start, zoneId)
        ),
        handler = handler,
        session = session
    )

    private fun statusReporter(settings: HealthConnectSyncStatusStore) = HealthConnectSyncStatusReporter(
        statusStore = settings,
        clock = Clock.fixed(start, zoneId),
        zoneId = zoneId
    )

    private fun executionFactory(
        stateRepository: HealthConnectSyncStateRepository,
        services: HealthConnectSyncServices,
        rangeResolver: HealthConnectSyncRangeResolver,
        sessionProvider: HealthConnectDataTypeSessionProvider = HealthConnectDataTypeHandlerSessionFactory(services)
    ) = HealthConnectDataTypeExecutionFactory(
        stateRepository = stateRepository,
        rangeResolver = rangeResolver,
        sessionProvider = sessionProvider
    )

    private fun session(
        sync: suspend (SyncSliceRequest) -> DataTypeSliceResult,
        commit: suspend (GBDevice, Instant) -> Unit = { _, _ -> }
    ): HealthConnectDataTypeHandler.DataTypeSession = object : HealthConnectDataTypeHandler.DataTypeSession {
        override suspend fun sync(request: SyncSliceRequest): DataTypeSliceResult = sync(request)

        override suspend fun commit(repository: HealthConnectSyncStateRepository, cursor: Instant) {
            commit(device, cursor)
        }
    }


    private class FailingCommitRepository(private val failure: Exception) : HealthConnectSyncStateRepository {
        override suspend fun loadCursor(gbDevice: GBDevice, dataType: HealthConnectDataType): Instant? = null
        override suspend fun loadSleepRows(gbDevice: GBDevice) = emptyList<nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers.SleepSessionRow>()
        override suspend fun resetSyncState(gbDevice: GBDevice, dataType: HealthConnectDataType) = Unit
        override suspend fun clearAll() = Unit

        override suspend fun commitProgress(
            gbDevice: GBDevice,
            dataType: HealthConnectDataType,
            timestamp: Instant,
            sleepRows: List<nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers.SleepSessionRow>?
        ) {
            throw failure
        }
    }
}
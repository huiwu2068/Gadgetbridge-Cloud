package nodomain.freeyourgadget.gadgetbridge.util.healthconnect.syncers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TemperatureBaselineHelperCacheTest {

    @Test
    fun `given concurrent creation and cleanup when accessing baseline cache then active helper remains safe`() {
        val cache = TemperatureBaselineHelperCache<Any>()
        val createdHelpers = AtomicInteger()
        val activeHelper = Any()
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        try {
            val accessTask = executor.submit {
                start.await()
                repeat(10_000) {
                    assertSame(activeHelper, cache.getOrPut("active") {
                        createdHelpers.incrementAndGet()
                        activeHelper
                    })
                    cache.getOrPut("transient") { Any() }
                }
            }
            val cleanupTask = executor.submit {
                start.await()
                repeat(10_000) {
                    cache.removeStale(setOf("active"))
                }
            }

            start.countDown()
            accessTask.get(15, TimeUnit.SECONDS)
            cleanupTask.get(15, TimeUnit.SECONDS)

            assertEquals(1, createdHelpers.get())
            assertSame(activeHelper, cache.getOrPut("active") { Any() })
        } finally {
            executor.shutdownNow()
        }
    }
}
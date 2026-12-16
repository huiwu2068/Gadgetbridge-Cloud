package nodomain.freeyourgadget.gadgetbridge.util.healthconnect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class HealthConnectRecordWriterTest {
    @Test
    fun `records are sent in bounded chunks`() = runBlocking {
        val insertedChunks = mutableListOf<List<Int>>()

        HealthConnectRecordWriter.insertInChunks((1..5).toList(), 2) { insertedChunks.add(it) }

        assertEquals(listOf(listOf(1, 2), listOf(3, 4), listOf(5)), insertedChunks)
    }

    @Test
    fun `empty record list does not invoke writer`() = runBlocking {
        var insertCount = 0

        HealthConnectRecordWriter.insertInChunks(emptyList<Int>(), 2) { insertCount++ }

        assertEquals(0, insertCount)
    }
}
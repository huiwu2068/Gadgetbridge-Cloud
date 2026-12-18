package nodomain.freeyourgadget.gadgetbridge.activities.discovery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class HuaweiAccountPairingTest {
    @Test
    public void idIsKeptAsStringAndSavedBeforePairing() {
        final List<String> events = new ArrayList<>();
        assertEquals(HuaweiAccountPairing.Result.STARTED, HuaweiAccountPairing.saveThenStart(
                " 01234567890123456 ", id -> events.add("saved:" + id), () -> events.add("pair")));
        assertEquals(List.of("saved:01234567890123456", "pair"), events);
    }

    @Test
    public void invalidIdsNeitherWriteNorPair() {
        for (String id : List.of("", "0123456789012345", "012345678901234567", "012345AB890123456",
                "０１２３４５６７８９０１２３４５６")) {
            assertEquals(HuaweiAccountPairing.Result.INVALID_ID, HuaweiAccountPairing.saveThenStart(
                    id, value -> { fail("Unexpected write"); return false; }, () -> fail("Unexpected pairing")));
        }
    }

    @Test
    public void writeFailureStopsPairing() {
        assertEquals(HuaweiAccountPairing.Result.SAVE_FAILED, HuaweiAccountPairing.saveThenStart(
                "01234567890123456", id -> false, () -> fail("Unexpected pairing")));
    }
}

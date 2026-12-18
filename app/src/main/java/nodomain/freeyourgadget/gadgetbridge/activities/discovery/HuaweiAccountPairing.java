package nodomain.freeyourgadget.gadgetbridge.activities.discovery;

import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Validates and stores the user's existing Huawei account ID before launching pairing. */
final class HuaweiAccountPairing {
    private static final Pattern ACCOUNT = Pattern.compile("[0-9]{17,18}");

    enum Result { STARTED, INVALID_ID, SAVE_FAILED }

    private HuaweiAccountPairing() {}

    static Result saveThenStart(final String input, final Predicate<String> save, final Runnable startPairing) {
        final String account = input.trim();
        if (!ACCOUNT.matcher(account).matches()) {
            return Result.INVALID_ID;
        }
        if (!save.test(account)) {
            return Result.SAVE_FAILED;
        }
        startPairing.run();
        return Result.STARTED;
    }
}

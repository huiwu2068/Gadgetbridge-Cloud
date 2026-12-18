package nodomain.freeyourgadget.gadgetbridge.export;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import nodomain.freeyourgadget.gadgetbridge.service.devices.garmin.ChecksumCalculator;

/** Carries an opaque, lossless Gadgetbridge workout source archive inside a valid FIT activity. */
public final class FitSourceRecords {
    private static final int CHUNK_SIZE = 240;
    private static final int GLOBAL_NUMBER = 0xffa7; // FIT manufacturer-specific message range
    private static final int LOCAL_NUMBER = 15;
    private static final byte[] MAGIC = "GBW1".getBytes(StandardCharsets.US_ASCII);

    private FitSourceRecords() {}

    public static byte[] append(final byte[] fit, final byte[] source) throws IOException {
        if (fit.length < 16 || source.length == 0) {
            throw new IOException("Missing FIT file or workout source");
        }
        final ByteBuffer header = ByteBuffer.wrap(fit).order(ByteOrder.LITTLE_ENDIAN);
        final int dataSize = fit.length - 16;
        if (header.get(0) != 14 || header.getInt(4) != dataSize || header.getInt(8) != 0x5449462e
                || Short.toUnsignedInt(header.getShort(fit.length - 2))
                    != ChecksumCalculator.computeCrc(fit, 0, fit.length - 2)) {
            throw new IOException("Invalid synthesized FIT header or CRC");
        }

        final int chunks = (source.length - 1) / CHUNK_SIZE + 1;
        // Record header, four-byte marker, zero-based sequence, chunk length, byte array.
        final int recordSize = 1 + MAGIC.length + 4 + 2 + CHUNK_SIZE;
        final int definitionSize = 6 + 4 * 3;
        final long capacity = (long) fit.length + definitionSize + (long) chunks * recordSize;
        if (capacity > Integer.MAX_VALUE) {
            throw new IOException("Workout source too large");
        }
        final ByteBuffer out = ByteBuffer.allocate((int) capacity).order(ByteOrder.LITTLE_ENDIAN);
        out.put(fit, 0, fit.length - 2);
        out.put((byte) (0x40 | LOCAL_NUMBER)).put((byte) 0).put((byte) 0);
        out.putShort((short) GLOBAL_NUMBER).put((byte) 4);
        field(out, 0, MAGIC.length, 0x0d); // byte array
        field(out, 1, 4, 0x86); // uint32 index
        field(out, 2, 2, 0x84); // uint16 used bytes
        field(out, 3, CHUNK_SIZE, 0x0d); // byte array
        for (int i = 0; i < chunks; i++) {
            final int offset = i * CHUNK_SIZE;
            final int length = Math.min(CHUNK_SIZE, source.length - offset);
            out.put((byte) LOCAL_NUMBER).put(MAGIC).putInt(i).putShort((short) length);
            out.put(source, offset, length);
            out.position(out.position() + CHUNK_SIZE - length);
        }

        out.putInt(4, out.position() - 14);
        out.putShort(12, (short) ChecksumCalculator.computeCrc(out.array(), 0, 12));
        out.putShort((short) ChecksumCalculator.computeCrc(out.array(), 0, out.position()));
        return out.array();
    }

    private static void field(final ByteBuffer out, final int number, final int size, final int type) {
        out.put((byte) number).put((byte) size).put((byte) type);
    }
}

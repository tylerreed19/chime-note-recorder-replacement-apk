package net.notesync;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Repackages the recorder's fixed-size mono Opus packets as a standard Ogg Opus file. */
final class ChimeOpus {
    private static final int PACKET = 80, FRAME = 82, PAGE_PACKETS = 50;
    static final int PREVIEW_BYTES = 15 * 50 * FRAME;
    private static final int GRANULES_PER_PACKET = 960;
    private static final int SERIAL = 0x4e53594e;
    private static final int[] CRC_TABLE = crcTable();

    static boolean hasHeader(File source) throws IOException {
        try (InputStream stream = new FileInputStream(source)) {
            return stream.read() == 0x5b && stream.read() == 0x50;
        }
    }

    static void wrap(File source, File target) throws IOException {
        long length = source.length();
        if (length == 0 || length % FRAME != 0) throw new IOException("The Chime Opus recording has an incomplete frame.");
        long packets = length / FRAME;
        try (InputStream input = new BufferedInputStream(new FileInputStream(source));
             OutputStream output = new BufferedOutputStream(new FileOutputStream(target))) {
            byte[] head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
                    .put("OpusHead".getBytes(StandardCharsets.US_ASCII)).put((byte) 1).put((byte) 1)
                    .putShort((short) 0).putInt(16000).putShort((short) 0).put((byte) 0).array();
            byte[] vendor = "Note Sync".getBytes(StandardCharsets.US_ASCII);
            byte[] tags = ByteBuffer.allocate(16 + vendor.length).order(ByteOrder.LITTLE_ENDIAN)
                    .put("OpusTags".getBytes(StandardCharsets.US_ASCII)).putInt(vendor.length)
                    .put(vendor).putInt(0).array();
            writePage(output, 2, 0, 0, head, 1, head.length);
            writePage(output, 0, 0, 1, tags, 1, tags.length);
            byte[] payload = new byte[PAGE_PACKETS * PACKET];
            long written = 0;
            int sequence = 2;
            while (written < packets) {
                int count = (int) Math.min(PAGE_PACKETS, packets - written);
                for (int i = 0; i < count; i++) {
                    if (input.read() != 0x5b || input.read() != 0x50) {
                        throw new IOException("Invalid Chime audio frame at packet " + (written + i + 1) + ".");
                    }
                    int start = i * PACKET;
                    readFully(input, payload, start, PACKET);
                    int toc = payload[start] & 255;
                    if ((toc & 0xfc) != 0x48 || ((toc & 3) != 0
                            && ((toc & 3) != 3 || (payload[start + 1] & 0x3f) != 1))) {
                        throw new IOException("Unsupported Chime Opus packet at frame " + (written + i + 1) + ".");
                    }
                }
                written += count;
                writePage(output, written == packets ? 4 : 0, written * GRANULES_PER_PACKET,
                        sequence++, payload, count, PACKET);
            }
        }
    }

    private static void readFully(InputStream input, byte[] payload, int offset, int count) throws IOException {
        while (count > 0) {
            int read = input.read(payload, offset, count);
            if (read < 0) throw new IOException("Truncated Chime Opus packet.");
            offset += read;
            count -= read;
        }
    }

    private static void writePage(OutputStream output, int flags, long granule, int sequence,
                                  byte[] payload, int count, int packetSize) throws IOException {
        ByteBuffer page = ByteBuffer.allocate(27 + count + count * packetSize).order(ByteOrder.LITTLE_ENDIAN)
                .put("OggS".getBytes(StandardCharsets.US_ASCII)).put((byte) 0).put((byte) flags)
                .putLong(granule).putInt(SERIAL).putInt(sequence).putInt(0).put((byte) count);
        for (int i = 0; i < count; i++) page.put((byte) packetSize);
        page.put(payload, 0, count * packetSize);
        int crc = 0;
        for (byte value : page.array()) crc = (crc << 8) ^ CRC_TABLE[((crc >>> 24) ^ value) & 255];
        page.putInt(22, crc);
        output.write(page.array());
    }

    private static int[] crcTable() {
        int[] table = new int[256];
        for (int i = 0; i < table.length; i++) {
            int crc = i << 24;
            for (int bit = 0; bit < 8; bit++) crc = (crc << 1) ^ (crc < 0 ? 0x04c11db7 : 0);
            table[i] = crc;
        }
        return table;
    }
}


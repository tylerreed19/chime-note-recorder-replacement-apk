package net.notesync;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

final class AudioFiles {
    static final int SAMPLE_RATE = 16_000;
    static final int HEADER_SIZE = 44;

    static String detect(File file) throws IOException {
        byte[] head = new byte[12];
        int size;
        try (FileInputStream input = new FileInputStream(file)) {
            size = input.read(head);
        }
        if (size >= 12 && has(head, 0, "RIFF") && has(head, 8, "WAVE")) return "wav";
        if (size >= 8 && has(head, 4, "ftyp")) return "m4a";
        if (size >= 4 && has(head, 0, "OggS")) return "ogg";
        if (size >= 4 && has(head, 0, "fLaC")) return "flac";
        if (size >= 3 && has(head, 0, "ID3")) return "mp3";
        if (size >= 4 && (head[0] & 255) == 0x1a && (head[1] & 255) == 0x45
                && (head[2] & 255) == 0xdf && (head[3] & 255) == 0xa3) return "webm";
        return null;
    }

    private static boolean has(byte[] bytes, int offset, String signature) {
        byte[] ascii = signature.getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < ascii.length; i++) {
            if (bytes[offset + i] != ascii[i]) return false;
        }
        return true;
    }

    static String importedFormat(String filename) {
        int dot = filename.lastIndexOf('.');
        String extension = dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        if (extension.equals("opus")) return "ogg";
        if (extension.equals("mpeg") || extension.equals("mpga")) return "mp3";
        switch (extension) {
            case "wav": case "mp3": case "m4a": case "mp4": case "flac": case "ogg": case "webm":
                return extension;
            default: return null;
        }
    }

    static byte[] wavHeader(long dataLength) {
        return ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt((int) (36 + dataLength))
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
                .putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt((int) dataLength).array();
    }
}

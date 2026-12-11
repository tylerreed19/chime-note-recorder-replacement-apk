package net.notesync;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class ProtocolTest {
    public static void main(String[] args) {
        equal(RecorderProtocol.NOTE.list(), "55aa0105");
        equal(RecorderProtocol.NOTE.download("sample"), "55aa130773616d706c6500000000");
        equal(RecorderProtocol.HEV.list(), "e00e010a00d45e");
        equal(RecorderProtocol.AE.list(), "5a00f5780200021e");
        equal(RecorderProtocol.AE.range(513), "5a01a4510a0002230000000001020000");

        byte[] check = "123456789".getBytes(StandardCharsets.US_ASCII);
        require(RecorderProtocol.crcIbm(check, check.length) == 0xbb3d, "CRC-16/ARC");
        require(RecorderProtocol.crcXmodem(check, 0, check.length) == 0x31c3, "CRC-16/XMODEM");
        byte[] binary = {(byte) 0xfe, (byte) 0xdc, (byte) 0xba, (byte) 0x98};
        require(RecorderProtocol.number(binary, 0, 4, false) == 0xfedcba98L, "big-endian size");
        require(RecorderProtocol.number(binary, 0, 4, true) == 0x98badcfeL, "little-endian size");
        require(RecorderProtocol.name(new byte[]{'n', 'o', 't', 'e', 0, 'x'}, 0, 6).equals("note"),
                "null-terminated recording name");

        byte[] wav = AudioFiles.wavHeader(32000);
        require(wav.length == 44, "WAV header size");
        equal(Arrays.copyOf(wav, 12), "52494646247d000057415645");
        ByteBuffer pcm = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        require(pcm.getShort(22) == 1 && pcm.getInt(24) == 16000 && pcm.getShort(34) == 16
                && pcm.getInt(40) == 32000, "WAV format and length fields");
        System.out.println("Recorder command, checksum, size, filename and WAV header tests passed.");
    }

    private static void equal(byte[] actual, String expected) {
        StringBuilder hex = new StringBuilder();
        for (byte value : actual) hex.append(String.format("%02x", value & 255));
        require(expected.contentEquals(hex), "expected " + expected + ", got " + hex);
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}


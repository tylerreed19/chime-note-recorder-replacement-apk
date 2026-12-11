package net.notesync;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

enum RecorderProtocol {
    NOTE("Chime Note", standard(0), standard(2), standard(3), standard(4), standard(1)),
    HEV("HE-V01", standard(0), assigned("ebe1"), assigned("ebe2"), assigned("ebe4"), assigned("ebe3")),
    AE("CHIME_", assigned("ae20"), assigned("ae21"), assigned("ae22"), assigned("ae22"), null);

    static final UUID CCCD = assigned("2902");
    final String label;
    final UUID service;
    final UUID write;
    final UUID response;
    final UUID audio;
    final UUID live;

    RecorderProtocol(String label, UUID service, UUID write, UUID response, UUID audio, UUID live) {
        this.label = label;
        this.service = service;
        this.write = write;
        this.response = response;
        this.audio = audio;
        this.live = live;
    }

    byte[] list() {
        switch (this) {
            case NOTE: return new byte[]{0x55, (byte) 0xaa, 1, 5};
            case HEV: return hev(10, new byte[0]);
            default: return ae(0, 30, new byte[0]);
        }
    }

    byte[] range(int count) {
        return ae(1, 35, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0).putInt(count).array());
    }

    byte[] download(String name) {
        byte[] filename = name.getBytes(StandardCharsets.UTF_8);
        switch (this) {
            case NOTE:
                return ByteBuffer.allocate(8 + filename.length)
                        .put(new byte[]{0x55, (byte) 0xaa, 0x13, 7}).put(filename).putInt(0).array();
            case HEV:
                return hev(11, ByteBuffer.allocate(18).put(Arrays.copyOf(filename, 14)).array());
            default:
                return ae(1, 2, ByteBuffer.allocate(filename.length + 6)
                        .putInt(0).put(filename).putShort((short) 0).array());
        }
    }

    byte[] stopPreview() {
        if (this != NOTE) throw new IllegalStateException("Preview is unavailable for this recorder.");
        byte[] command = {0x55, (byte) 0xaa, 0x0c, 0, 0, 0};
        int crc = crcIbm(command, 4);
        command[4] = (byte) crc;
        command[5] = (byte) (crc >>> 8);
        return command;
    }

    static byte[] hev(int command, byte[] payload) {
        byte[] frame = ByteBuffer.allocate(payload.length + 7)
                .put((byte) 0xe0).put((byte) 0x0e).put((byte) 1).put((byte) command)
                .put((byte) payload.length).put(payload).array();
        int crc = crcIbm(frame, frame.length - 2);
        frame[frame.length - 2] = (byte) crc;
        frame[frame.length - 1] = (byte) (crc >> 8);
        return frame;
    }

    static byte[] ae(int sequence, int command, byte[] payload) {
        byte[] frame = ByteBuffer.allocate(payload.length + 8).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) 0x5a).put((byte) sequence).putShort((short) 0)
                .putShort((short) (payload.length + 2)).put((byte) 2)
                .put((byte) command).put(payload).array();
        int crc = crcXmodem(frame, 4, frame.length);
        frame[2] = (byte) crc;
        frame[3] = (byte) (crc >> 8);
        return frame;
    }

    static int crcIbm(byte[] bytes, int end) {
        int crc = 0;
        for (int i = 0; i < end; i++) {
            crc ^= u8(bytes[i]);
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc >>> 1) ^ ((crc & 1) == 1 ? 0xa001 : 0);
            }
        }
        return crc;
    }

    static int crcXmodem(byte[] bytes, int start, int end) {
        int crc = 0;
        for (int i = start; i < end; i++) {
            crc ^= u8(bytes[i]) << 8;
            for (int bit = 0; bit < 8; bit++) {
                crc = ((crc << 1) ^ ((crc & 0x8000) != 0 ? 0x1021 : 0)) & 0xffff;
            }
        }
        return crc;
    }

    static long number(byte[] bytes, int offset, int length, boolean littleEndian) {
        long result = 0;
        for (int i = 0; i < length; i++) {
            result = (result << 8) | u8(bytes[offset + (littleEndian ? length - i - 1 : i)]);
        }
        return result;
    }

    static String name(byte[] bytes, int offset, int length) {
        int end = offset;
        while (end < offset + length && bytes[end] != 0) end++;
        return new String(bytes, offset, end - offset, StandardCharsets.UTF_8).trim();
    }

    static int u8(byte value) { return value & 0xff; }

    private static UUID standard(int index) {
        return UUID.fromString("001120" + index + "a-2233-4455-0000-061804012420");
    }

    private static UUID assigned(String number) {
        return UUID.fromString("0000" + number + "-0000-1000-8000-00805f9b34fb");
    }
}



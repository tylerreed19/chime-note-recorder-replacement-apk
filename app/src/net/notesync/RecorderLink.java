package net.notesync;

import static net.notesync.RecorderProtocol.*;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@SuppressLint("MissingPermission")
final class RecorderLink extends BluetoothGattCallback {
    static final class Recording {
        final String name;
        final long size;
        Recording(String name, long size) {
            this.name = name;
            this.size = size;
        }
    }

    interface Listener {
        void status(String text);
        void connected(boolean connected);
        void files(List<Recording> recordings);
        void transfer(Recording recording, boolean preview, String description, int percent, boolean active);
        void received(Recording recording, RecorderProtocol protocol, File raw, boolean preview);
    }

    private enum State { CLOSED, CONNECTING, READY, LISTING, DOWNLOADING }

    private final Context context;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayDeque<BluetoothGattCharacteristic> subscriptions = new ArrayDeque<>();
    private final Map<String, Recording> files = new LinkedHashMap<>();
    private final Runnable timeout = this::checkTimeout;
    private final Runnable completeWhenQuiet = this::completeWhenQuiet;
    private final Runnable previewStopped = this::finishStoppedPreview;
    private final Runnable previewFallback = this::reconnectAfterPreview;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic write;
    private RecorderProtocol protocol;
    private State state = State.CLOSED;
    private boolean writing;
    private byte[] pendingWrite;
    private long lastEvent;
    private boolean timerScheduled;
    private long lastProgress;
    private int expectedCount;
    private byte[] aeBuffer = new byte[0];
    private Recording recording;
    private File raw;
    private BufferedOutputStream output;
    private long expectedSize;
    private long bytes;
    private boolean ended, preview, stoppingPreview;
    private String identity;
    private Runnable previewReconnect;

    RecorderLink(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    void connect(BluetoothDevice device) {
        close();
        identity = device.getAddress();
        state = State.CONNECTING;
        listener.status("Connecting to recorder…");
        watch();
        try {
            gatt = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) fail("Android could not open the Bluetooth connection.");
        } catch (RuntimeException failure) {
            fail("Bluetooth connection failed. Check Nearby Devices permission and Bluetooth.");
        }
    }

    void close() {
        state = State.CLOSED;
        if (previewReconnect != null) {
            handler.removeCallbacks(previewReconnect);
            previewReconnect = null;
        }
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(completeWhenQuiet);
        handler.removeCallbacks(previewStopped);
        handler.removeCallbacks(previewFallback);
        timerScheduled = false;
        discard();
        pendingWrite = null;
        writing = false;
        subscriptions.clear();
        aeBuffer = new byte[0];
        BluetoothGatt previous = gatt;
        gatt = null;
        if (previous != null) previous.close();
        listener.connected(false);
    }

    private void fail(String message) {
        if (recording != null) listener.transfer(recording, preview, message, -1, false);
        close();
        listener.status(message);
    }

    private void watch() {
        lastEvent = SystemClock.elapsedRealtime();
        if (!timerScheduled) {
            timerScheduled = true;
            handler.postDelayed(timeout, 20_000);
        }
    }

    private void checkTimeout() {
        timerScheduled = false;
        if (state == State.READY || state == State.CLOSED) return;
        long remaining = 20_000 - (SystemClock.elapsedRealtime() - lastEvent);
        if (remaining > 0) {
            timerScheduled = true;
            handler.postDelayed(timeout, remaining);
            return;
        }
        if (state == State.DOWNLOADING) {
            fail("Transfer timed out after " + bytes + " of " + expectedSize
                    + " bytes. Reconnect and retry the download.");
        } else if (state == State.LISTING) {
            fail("The recorder did not finish listing files. Close the stock app, wake the recorder and reconnect.");
        } else {
            fail("Connection timed out. Close the stock app, wake the recorder and retry.");
        }
    }

    @Override public void onConnectionStateChange(BluetoothGatt source, int status, int next) {
        dispatch(source, () -> {
            if (status != BluetoothGatt.GATT_SUCCESS || next == BluetoothProfile.STATE_DISCONNECTED) {
                fail("Recorder disconnected (Bluetooth status " + status + ").");
            } else if (next == BluetoothProfile.STATE_CONNECTED && !source.discoverServices()) {
                fail("Android could not discover the recorder's Bluetooth services.");
            }
        });
    }

    @Override public void onServicesDiscovered(BluetoothGatt source, int status) {
        dispatch(source, () -> {
            if (status != BluetoothGatt.GATT_SUCCESS || !selectProtocol(source)) {
                fail("This device does not expose a supported recorder service.");
                return;
            }
            watch();
            source.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
            if (!source.requestMtu(protocol == AE ? 517 : 247)) subscribeNext();
        });
    }

    private boolean selectProtocol(BluetoothGatt source) {
        for (RecorderProtocol candidate : RecorderProtocol.values()) {
            BluetoothGattService service = source.getService(candidate.service);
            if (service == null) continue;
            BluetoothGattCharacteristic command = service.getCharacteristic(candidate.write);
            BluetoothGattCharacteristic response = service.getCharacteristic(candidate.response);
            BluetoothGattCharacteristic audio = service.getCharacteristic(candidate.audio);
            if (command == null || response == null || audio == null) continue;
            protocol = candidate;
            write = command;
            subscriptions.add(response);
            if (candidate.live != null) {
                BluetoothGattCharacteristic live = service.getCharacteristic(candidate.live);
                if (live != null && live.getDescriptor(CCCD) != null
                        && (live.getProperties() & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                        | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) subscriptions.add(live);
            }
            if (!response.getUuid().equals(audio.getUuid())) subscriptions.add(audio);
            return true;
        }
        return false;
    }

    @Override public void onMtuChanged(BluetoothGatt source, int mtu, int status) {
        dispatch(source, () -> {
            if (state == State.CONNECTING) subscribeNext();
        });
    }

    private void subscribeNext() {
        BluetoothGattCharacteristic characteristic = subscriptions.poll();
        if (characteristic == null) {
            state = State.READY;
            listener.status("Connected · " + protocol.label);
            listener.connected(true);
            refresh();
            return;
        }
        BluetoothGattDescriptor descriptor = characteristic.getDescriptor(CCCD);
        if (descriptor == null || !gatt.setCharacteristicNotification(characteristic, true)) {
            fail("The recorder would not enable Bluetooth notifications.");
            return;
        }
        byte[] value = (characteristic.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
        boolean accepted;
        if (Build.VERSION.SDK_INT >= 33) {
            accepted = gatt.writeDescriptor(descriptor, value) == 0;
        } else {
            descriptor.setValue(value);
            accepted = gatt.writeDescriptor(descriptor);
        }
        if (!accepted) fail("Android could not subscribe to recorder notifications.");
    }

    @Override public void onDescriptorWrite(BluetoothGatt source, BluetoothGattDescriptor descriptor, int status) {
        dispatch(source, () -> {
            if (status == BluetoothGatt.GATT_SUCCESS && state == State.CONNECTING) subscribeNext();
            else if (status != BluetoothGatt.GATT_SUCCESS) fail("Bluetooth subscription failed (" + status + ").");
        });
    }

    void refresh() {
        if (state != State.READY) return;
        files.clear();
        listener.files(new ArrayList<>());
        expectedCount = -1;
        state = State.LISTING;
        listener.status("Reading the recorder's file list…");
        watch();
        send(protocol.list());
    }

    boolean supportsPreview() { return protocol == NOTE; }

    String identity() { return identity == null ? "" : identity; }

    void download(Recording selected, boolean previewOnly) {
        if (previewOnly && !supportsPreview()) return;
        if (state != State.READY) {
            listener.status("Wait for the current recorder operation to finish.");
            return;
        }
        try {
            raw = File.createTempFile("recorder-", ".part", context.getCacheDir());
            output = new BufferedOutputStream(new FileOutputStream(raw), 65536);
        } catch (IOException error) {
            discard();
            listener.status("Could not create a download file. Check available space.");
            return;
        }
        recording = selected;
        preview = previewOnly;
        stoppingPreview = false;
        expectedSize = 0;
        bytes = 0;
        ended = false;
        lastProgress = 0;
        state = State.DOWNLOADING;
        listener.transfer(selected, preview, preview ? "Requesting preview…" : "Waiting for recorder…", -1, true);
        watch();
        send(protocol.download(selected.name));
    }

    private void send(byte[] command) {
        if (writing) {
            pendingWrite = command;
            return;
        }
        int type = (write.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
        writing = true;
        boolean accepted;
        if (Build.VERSION.SDK_INT >= 33) {
            accepted = gatt.writeCharacteristic(write, command, type) == 0;
        } else {
            write.setWriteType(type);
            write.setValue(command);
            accepted = gatt.writeCharacteristic(write);
        }
        if (!accepted) fail("Android could not send the Bluetooth command. Reconnect and retry.");
    }

    @Override public void onCharacteristicWrite(BluetoothGatt source, BluetoothGattCharacteristic characteristic, int status) {
        dispatch(source, () -> {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("The recorder rejected a Bluetooth write (" + status + ").");
                return;
            }
            writing = false;
            byte[] command = pendingWrite;
            pendingWrite = null;
            if (command != null) send(command);
        });
    }

    @SuppressWarnings("deprecation")
    @Override public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic characteristic) {
        byte[] value = characteristic.getValue();
        if (value != null) onCharacteristicChanged(source, characteristic, value);
    }

    @Override public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic characteristic, byte[] value) {
        byte[] data = value.clone();
        dispatch(source, () -> {
            try {
                if (protocol == AE) receiveAe(data);
                else if (protocol.audio.equals(characteristic.getUuid())) append(data);
                else if (protocol.response.equals(characteristic.getUuid())) receiveControl(data);
            } catch (IOException error) {
                fail(error.getMessage());
            }
        });
    }

    private void receiveControl(byte[] data) throws IOException {
        if (protocol == NOTE) {
            if (data.length < 4 || u8(data[0]) != 0xaa || u8(data[1]) != 0x55) return;
            int command = (int) number(data, 2, 2, false);
            if (state == State.LISTING && command == 0x1305 && data.length > 8) {
                add(name(data, 4, data.length - 8), number(data, data.length - 4, 4, false));
            } else if (state == State.LISTING && command == 0x0106) {
                finishList();
            } else if (state == State.DOWNLOADING && command == 0x1307 && data.length >= 8) {
                startSize(number(data, data.length - 4, 4, false));
            } else if (state == State.DOWNLOADING && stoppingPreview
                    && (command == 0x000c || command == 0x010c) && data.length >= 5 && data[4] == 0) {
                handler.removeCallbacks(previewFallback);
                handler.postDelayed(previewStopped, 300);
            } else if (state == State.DOWNLOADING && command == 0x0109) {
                endTransfer();
            }
            return;
        }

        if (data.length < 7 || u8(data[0]) != 0x0e || u8(data[1]) != 0xe0) return;
        int size = u8(data[4]);
        if (data.length != size + 7 || crcIbm(data, data.length - 2)
                != number(data, data.length - 2, 2, true)) throw new IOException("Invalid recorder response checksum or size.");
        if (size == 0) return;
        int command = u8(data[3]);
        if (command == 10 && state == State.LISTING) {
            for (int offset = 5; offset < 5 + size; offset += 20) {
                int marker = u8(data[offset]);
                if (marker == 1 || marker == 2) {
                    finishList();
                    return;
                }
                if (marker != 0 || offset + 20 > 5 + size) throw new IOException("Invalid recorder file-list entry.");
                add(name(data, offset + 1, 14), number(data, offset + 15, 4, false));
            }
        } else if (command == 11 && state == State.DOWNLOADING) {
            int marker = u8(data[5]);
            if (marker == 0 && size == 5) startSize(number(data, 6, 4, false));
            else if (marker == 2) endTransfer();
            else throw new IOException("The recorder could not open this recording.");
        }
    }

    private void receiveAe(byte[] data) throws IOException {
        int offset = 0;
        byte[] buffered = Arrays.copyOf(aeBuffer, aeBuffer.length + data.length);
        System.arraycopy(data, 0, buffered, aeBuffer.length, data.length);
        while (offset < buffered.length) {
            if (u8(buffered[offset]) != 0x5a) {
                offset++;
                continue;
            }
            if (buffered.length - offset < 6) break;
            int length = (int) number(buffered, offset + 4, 2, true);
            if (length < 1) throw new IOException("Invalid CHIME_ frame length.");
            int end = offset + 6 + length;
            if (end > buffered.length) break;
            if (crcXmodem(buffered, offset + 4, end) != number(buffered, offset + 2, 2, true)) {
                throw new IOException("CHIME_ transfer checksum failed. Reconnect and retry.");
            }
            int type = u8(buffered[offset + 6]);
            if (type == 2 && length >= 2) {
                aeFile(u8(buffered[offset + 7]), Arrays.copyOfRange(buffered, offset + 8, end));
            } else if (type == 3 && length >= 2 && state == State.DOWNLOADING
                    && bytes == 0 && buffered[offset + 7] == 0) {
                throw new IOException("The recorder declined the download.");
            }
            offset = end;
        }
        if (state != State.CLOSED) aeBuffer = Arrays.copyOfRange(buffered, offset, buffered.length);
    }

    private void aeFile(int command, byte[] payload) throws IOException {
        if (state == State.LISTING && command == 31 && payload.length >= 4) {
            long count = number(payload, 0, 4, true);
            if (count > Integer.MAX_VALUE) throw new IOException("Invalid recorder file count.");
            expectedCount = (int) count;
            if (count == 0) finishList();
            else {
                watch();
                send(protocol.range(expectedCount));
            }
        } else if (state == State.LISTING && command == 36) {
            int offset = payload.length == 28 ? 0 : 4;
            if (payload.length < offset || (payload.length - offset) % 28 != 0) {
                throw new IOException("Unsupported CHIME_ file-list entry.");
            }
            for (; offset < payload.length; offset += 28) {
                add(name(payload, offset + 8, 20), number(payload, offset + 4, 4, true));
            }
            if (expectedCount >= 0 && files.size() >= expectedCount) finishList();
        } else if (state == State.DOWNLOADING) {
            if (command == 2 && payload.length >= 4) {
                startSize(number(payload, 0, payload.length >= 8 ? 8 : 4, true));
            } else if (command == 4) append(payload);
            else if (command == 5 || command == 6) endTransfer();
            else if (command == 7) throw new IOException("The recorder stopped sending the file.");
        }
    }

    private void add(String name, long size) {
        if (!name.isEmpty()) files.put(name, new Recording(name, size));
        watch();
    }

    private void finishList() {
        state = State.READY;
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(completeWhenQuiet);
        handler.removeCallbacks(previewStopped);
        handler.removeCallbacks(previewFallback);
        timerScheduled = false;
        listener.files(new ArrayList<>(files.values()));
        listener.status(files.size() == 1 ? "1 recording on recorder" : files.size() + " recordings on recorder");
    }

    private void startSize(long size) {
        if (size > 0) expectedSize = size;
        watch();
    }

    private void append(byte[] data) throws IOException {
        if (state != State.DOWNLOADING || output == null || stoppingPreview) return;
        if (preview) {
            int count = (int) Math.min(data.length, ChimeOpus.PREVIEW_BYTES - bytes);
            output.write(data, 0, count);
            bytes += count;
            watch();
            long target = expectedSize > 0 ? Math.min(expectedSize, ChimeOpus.PREVIEW_BYTES) : ChimeOpus.PREVIEW_BYTES;
            long now = SystemClock.elapsedRealtime();
            if (now - lastProgress >= 200 || bytes == target) {
                lastProgress = now;
                listener.transfer(recording, true, "Loading preview…", (int) Math.min(100, bytes * 100 / target), true);
            }
            if (expectedSize > 0 && bytes == expectedSize) {
                if (ended) finishTransfer();
                else handler.postDelayed(completeWhenQuiet, 1200);
            } else if (bytes == ChimeOpus.PREVIEW_BYTES) {
                stoppingPreview = true;
                send(protocol.stopPreview());
                if (state == State.DOWNLOADING) handler.postDelayed(previewFallback, 1600);
            }
            return;
        }
        if (expectedSize > 0 && bytes + data.length > expectedSize) {
            throw new IOException("Recorder sent more data than expected. Reconnect and retry.");
        }
        output.write(data);
        bytes += data.length;
        watch();
        long now = SystemClock.elapsedRealtime();
        if (now - lastProgress >= 250) {
            lastProgress = now;
            listener.transfer(recording, false, "Downloading…", expectedSize > 0
                    ? (int) (bytes * 100 / expectedSize) : -1, true);
        }
        if (expectedSize > 0 && bytes == expectedSize) {
            if (ended) finishTransfer();
            else handler.postDelayed(completeWhenQuiet, 1200);
        }
    }

    private void completeWhenQuiet() {
        if (state != State.DOWNLOADING || bytes <= 0 || bytes != expectedSize) return;
        try {
            finishTransfer();
        } catch (IOException error) {
            fail(error.getMessage());
        }
    }

    private void reconnectAfterPreview() {
        if (state != State.DOWNLOADING || !stoppingPreview || gatt == null) return;
        BluetoothDevice device = gatt.getDevice();
        try {
            finishTransfer();
            try { gatt.disconnect(); } catch (RuntimeException ignored) { }
            close();
            listener.status("Reconnecting after preview…");
            previewReconnect = () -> {
                previewReconnect = null;
                if (state == State.CLOSED) connect(device);
            };
            handler.postDelayed(previewReconnect, 500);
        } catch (IOException error) {
            fail(error.getMessage());
        }
    }

    private void finishStoppedPreview() {
        if (state != State.DOWNLOADING || !stoppingPreview) return;
        try { finishTransfer(); }
        catch (IOException error) { fail(error.getMessage()); }
    }

    private void endTransfer() throws IOException {
        if (stoppingPreview) {
            handler.postDelayed(previewStopped, 300);
            return;
        }
        ended = true;
        if (bytes > 0 && (expectedSize == 0 || bytes == expectedSize)) finishTransfer();
        else watch();
    }

    private void finishTransfer() throws IOException {
        output.close();
        output = null;
        File completed = raw;
        Recording downloaded = recording;
        raw = null;
        recording = null;
        state = State.READY;
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(completeWhenQuiet);
        handler.removeCallbacks(previewStopped);
        handler.removeCallbacks(previewFallback);
        timerScheduled = false;
        boolean previewOnly = preview;
        stoppingPreview = false;
        listener.transfer(downloaded, previewOnly, previewOnly ? "Preparing preview…" : "Preparing download…", 100, true);
        listener.received(downloaded, protocol, completed, previewOnly);
    }

    private void discard() {
        if (output != null) {
            try { output.close(); } catch (IOException ignored) { }
            output = null;
        }
        if (raw != null) {
            raw.delete();
            raw = null;
        }
        recording = null;
    }

    private void dispatch(BluetoothGatt source, Runnable operation) {
        handler.post(() -> {
            if (source == gatt) operation.run();
        });
    }
}








package net.notesync;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class PcmAudio {
    interface Receiver {
        void sample(float value) throws IOException;
        void progress(int percent);
    }

    private final Receiver receiver;
    private long phase;
    private double weightedSample;

    private PcmAudio(Receiver receiver) { this.receiver = receiver; }

    static void read(File file, Receiver receiver) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getAbsolutePath());
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String type = format.getString(MediaFormat.KEY_MIME);
                if (type == null || !type.startsWith("audio/")) continue;
                extractor.selectTrack(i);
                PcmAudio reader = new PcmAudio(receiver);
                if (type.equals("audio/raw")) reader.readRaw(extractor, format);
                else reader.decode(extractor, format, type);
                return;
            }
            throw new IOException("No playable audio track was found.");
        } finally {
            extractor.release();
        }
    }

    private void readRaw(MediaExtractor extractor, MediaFormat format) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocateDirect(1024 * 1024);
        int previous = -1;
        long duration = duration(format);
        while (true) {
            buffer.clear();
            int read = extractor.readSampleData(buffer, 0);
            if (read < 0) break;
            buffer.position(0);
            buffer.limit(read);
            feed(buffer, format);
            int current = percent(extractor.getSampleTime(), duration);
            if (current > previous) receiver.progress(current);
            previous = current;
            extractor.advance();
        }
    }

    private void decode(MediaExtractor extractor, MediaFormat inputFormat, String type) throws IOException {
        MediaCodec decoder = MediaCodec.createDecoderByType(type);
        try {
            decoder.configure(inputFormat, null, null, 0);
            decoder.start();
            MediaFormat outputFormat = inputFormat;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false, done = false;
            int previous = -1;
            long lastProgress = SystemClock.elapsedRealtime();
            long duration = duration(inputFormat);
            while (!done) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Audio processing stopped.");
                if (!inputDone) {
                    int index = decoder.dequeueInputBuffer(10_000);
                    if (index >= 0) {
                        ByteBuffer input = decoder.getInputBuffer(index);
                        if (input == null) throw new IOException("Android audio decoder did not provide an input buffer.");
                        input.clear();
                        int count = extractor.readSampleData(input, 0);
                        inputDone = count < 0;
                        decoder.queueInputBuffer(index, 0, Math.max(count, 0),
                                inputDone ? 0 : extractor.getSampleTime(),
                                inputDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        if (!inputDone) extractor.advance();
                        lastProgress = SystemClock.elapsedRealtime();
                    }
                }
                int index = decoder.dequeueOutputBuffer(info, 10_000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) outputFormat = decoder.getOutputFormat();
                else if (index >= 0) {
                    try {
                        ByteBuffer result = decoder.getOutputBuffer(index);
                        if (result != null && info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            result.position(info.offset);
                            result.limit(info.offset + info.size);
                            feed(result, outputFormat);
                            int current = percent(info.presentationTimeUs, duration);
                            if (current > previous) receiver.progress(current);
                            previous = current;
                        }
                        done = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    } finally {
                        decoder.releaseOutputBuffer(index, false);
                    }
                    lastProgress = SystemClock.elapsedRealtime();
                }
                if (SystemClock.elapsedRealtime() - lastProgress > 15_000) {
                    throw new IOException("Android timed out while decoding this file.");
                }
            }
        } finally {
            decoder.release();
        }
    }

    private void feed(ByteBuffer buffer, MediaFormat format) throws IOException {
        int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
        int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
        int encoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
                ? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
        int bytes = bytesPerSample(encoding);
        if (rate <= 0 || channels <= 0 || channels > 32) throw new IOException("Invalid audio sample format.");
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        while (buffer.remaining() >= channels * bytes) {
            float total = 0;
            for (int channel = 0; channel < channels; channel++) total += readSample(buffer, encoding);
            resample(total / channels, rate);
        }
    }

    // Integrate the source signal over each target sample period to keep long files streamable.
    private void resample(float sample, int sourceRate) throws IOException {
        long remaining = AudioFiles.SAMPLE_RATE;
        while (remaining > 0) {
            long span = Math.min(remaining, sourceRate - phase);
            weightedSample += sample * span;
            phase += span;
            remaining -= span;
            if (phase == sourceRate) {
                receiver.sample((float) (weightedSample / sourceRate));
                phase = 0;
                weightedSample = 0;
            }
        }
    }

    private static int bytesPerSample(int encoding) throws IOException {
        switch (encoding) {
            case AudioFormat.ENCODING_PCM_8BIT: return 1;
            case AudioFormat.ENCODING_PCM_16BIT: return 2;
            case AudioFormat.ENCODING_PCM_24BIT_PACKED: return 3;
            case AudioFormat.ENCODING_PCM_32BIT:
            case AudioFormat.ENCODING_PCM_FLOAT: return 4;
            default: throw new IOException("Unsupported audio sample encoding.");
        }
    }

    private static float readSample(ByteBuffer buffer, int encoding) {
        switch (encoding) {
            case AudioFormat.ENCODING_PCM_8BIT: return ((buffer.get() & 255) - 128) / 128f;
            case AudioFormat.ENCODING_PCM_16BIT: return buffer.getShort() / 32768f;
            case AudioFormat.ENCODING_PCM_24BIT_PACKED:
                int low = buffer.get() & 255;
                int middle = buffer.get() & 255;
                return (low | (middle << 8) | (buffer.get() << 16)) / 8_388_608f;
            case AudioFormat.ENCODING_PCM_32BIT: return buffer.getInt() / 2_147_483_648f;
            default: return buffer.getFloat();
        }
    }

    private static long duration(MediaFormat format) {
        return format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : 0;
    }

    private static int percent(long time, long duration) {
        return duration > 0 ? (int) Math.max(0, Math.min(99, time * 100.0 / duration)) : -1;
    }
}

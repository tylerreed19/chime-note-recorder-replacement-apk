package net.notesync;

import android.content.res.AssetManager;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.function.IntConsumer;

final class PhoneWhisper {
    private static final String MODEL = "speech/";
    private static final int RATE = AudioFiles.SAMPLE_RATE;
    private static final int WINDOW = 512;
    static final int MAX_SEGMENT = 26 * RATE;

    static OfflineRecognizer recognizer(AssetManager assets) {
        OfflineRecognizerConfig settings = new OfflineRecognizerConfig();
        OfflineWhisperModelConfig model = settings.getModelConfig().getWhisper();
        model.setEncoder(MODEL + "base-encoder.int8.onnx");
        model.setDecoder(MODEL + "base-decoder.int8.onnx");
        model.setTask("transcribe");
        model.setLanguage("");
        settings.getModelConfig().setTokens(MODEL + "base-tokens.txt");
        settings.getModelConfig().setModelType("whisper");
        settings.getModelConfig().setNumThreads(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
        return new OfflineRecognizer(assets, settings);
    }

    static String recognize(OfflineRecognizer recognizer, float[] samples) {
        OfflineStream stream = recognizer.createStream();
        try {
            stream.acceptWaveform(samples, RATE);
            recognizer.decode(stream);
            return recognizer.getResult(stream).getText().trim();
        } finally {
            stream.release();
        }
    }

    static String transcribe(AssetManager assets, File audio, IntConsumer progress) throws IOException {
        OfflineRecognizer recognizer = recognizer(assets);
        try {
            VadModelConfig vadSettings = new VadModelConfig();
            SileroVadModelConfig silero = vadSettings.getSileroVadModelConfig();
            silero.setModel(MODEL + "silero_vad_v5.onnx");
            silero.setWindowSize(WINDOW);
            silero.setMaxSpeechDuration(25);
            Vad vad = new Vad(assets, vadSettings);
            try {
                Segments segments = new Segments(vad, recognizer, progress);
                PcmAudio.read(audio, segments);
                return segments.finish();
            } finally {
                vad.release();
            }
        } finally {
            recognizer.release();
        }
    }

    private static final class Segments implements PcmAudio.Receiver {
        private final Vad vad;
        private final OfflineRecognizer recognizer;
        private final IntConsumer progress;
        private final StringBuilder transcript = new StringBuilder();
        private final float[] window = new float[WINDOW];
        private int used;

        Segments(Vad vad, OfflineRecognizer recognizer, IntConsumer progress) {
            this.vad = vad;
            this.recognizer = recognizer;
            this.progress = progress;
        }

        @Override public void sample(float value) throws IOException {
            window[used++] = value;
            if (used == window.length) {
                vad.acceptWaveform(window);
                used = 0;
                drain();
            }
        }

        @Override public void progress(int percentage) { progress.accept(percentage); }

        String finish() throws IOException {
            if (used > 0) {
                Arrays.fill(window, used, WINDOW, 0f);
                vad.acceptWaveform(window);
            }
            vad.flush();
            drain();
            return transcript.toString();
        }

        private void drain() throws IOException {
            while (!vad.empty()) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Transcription stopped.");
                float[] samples = vad.front().getSamples();
                vad.pop();
                for (int offset = 0; offset < samples.length; offset += MAX_SEGMENT) {
                    float[] audio = samples.length <= MAX_SEGMENT ? samples
                            : Arrays.copyOfRange(samples, offset, Math.min(offset + MAX_SEGMENT, samples.length));
                    String text = recognize(recognizer, audio);
                    if (!text.isEmpty()) {
                        if (transcript.length() > 0) transcript.append('\n');
                        transcript.append(text);
                    }
                }
            }
        }
    }
}


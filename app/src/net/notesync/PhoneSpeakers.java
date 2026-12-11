package net.notesync;

import android.content.res.AssetManager;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig;
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationSegment;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

final class PhoneSpeakers implements PcmAudio.Receiver {
    private static final int RATE = AudioFiles.SAMPLE_RATE;
    private static final int BLOCK = RATE * 300;
    private static final String EMBEDDING = "speech/nemo_en_titanet_small.onnx";
    private static final float MATCH_MINIMUM = 0.65f;
    private final OfflineSpeakerDiarization diarizer;
    private final SpeakerEmbeddingExtractor extractor;
    private final OfflineRecognizer recognizer;
    private final Consumer<String> status;
    private final int expected;
    private final float[] buffer = new float[BLOCK];
    private final List<float[]> voices = new ArrayList<>();
    private final StringBuilder transcript = new StringBuilder();
    private int used;
    private long processed;

    private PhoneSpeakers(OfflineSpeakerDiarization diarizer, SpeakerEmbeddingExtractor extractor,
                          OfflineRecognizer recognizer, int expected, Consumer<String> status) {
        this.diarizer = diarizer;
        this.extractor = extractor;
        this.recognizer = recognizer;
        this.status = status;
        this.expected = expected;
    }

    static String transcribe(AssetManager assets, File audio, int expected, Consumer<String> status) throws IOException {
        OfflineSpeakerDiarizationConfig config = new OfflineSpeakerDiarizationConfig();
        config.getSegmentation().getPyannote().setModel("speech/pyannote-segmentation.onnx");
        config.getSegmentation().setNumThreads(2);
        config.setEmbedding(new SpeakerEmbeddingExtractorConfig(EMBEDDING, 2, false, "cpu"));
        config.getClustering().setNumClusters(expected > 0 ? expected : -1);
        config.getClustering().setThreshold(0.85f);
        config.setMinDurationOn(0.3f);
        config.setMinDurationOff(0.5f);

        OfflineSpeakerDiarization diarizer = new OfflineSpeakerDiarization(assets, config);
        try {
            SpeakerEmbeddingExtractor extractor = new SpeakerEmbeddingExtractor(assets, config.getEmbedding());
            try {
                OfflineRecognizer recognizer = PhoneWhisper.recognizer(assets);
                try {
                    PhoneSpeakers processor = new PhoneSpeakers(diarizer, extractor, recognizer, expected, status);
                    PcmAudio.read(audio, processor);
                    processor.finishBlock();
                    return processor.transcript.toString();
                } finally { recognizer.release(); }
            } finally { extractor.release(); }
        } finally { diarizer.release(); }
    }

    @Override public void sample(float value) throws IOException {
        buffer[used++] = value;
        if (used == BLOCK) finishBlock();
    }

    @Override public void progress(int percent) {
        if (percent >= 0) status.accept("Reading audio for speaker labels · " + percent + "%");
    }

    private void finishBlock() throws IOException {
        if (used == 0) return;
        checkCancelled();
        status.accept("Finding speaker turns · " + timestamp(processed));
        // Very short clips need padding to present a complete segmentation window.
        float[] samples = used == BLOCK ? buffer : Arrays.copyOf(buffer, Math.max(used, RATE * 10));
        OfflineSpeakerDiarizationSegment[] segments = diarizer.process(samples);
        if (segments != null && segments.length > 0) {
            List<SpeakerTimeline.Span> detected = new ArrayList<>();
            for (OfflineSpeakerDiarizationSegment segment : segments) {
                int start = sampleAt(segment.getStart(), used);
                int end = sampleAt(segment.getEnd(), used);
                if (end > start) detected.add(new SpeakerTimeline.Span(start, end, segment.getSpeaker()));
            }
            List<SpeakerTimeline.Span> turns = SpeakerTimeline.resolve(detected, RATE);
            Map<Integer, Integer> labels = labelsFor(samples, turns);
            status.accept("Transcribing speaker turns · " + timestamp(processed));
            for (int i = 0; i < turns.size(); i++) {
                SpeakerTimeline.Span turn = turns.get(i);
                if (turn.length() < RATE / 6) continue;
                int before = i == 0 ? 0 : turns.get(i - 1).end;
                int after = i + 1 == turns.size() ? used : turns.get(i + 1).start;
                int start = turn.start - Math.min(RATE / 10, (turn.start - before) / 2);
                int end = turn.end + Math.min(RATE / 10, (after - turn.end) / 2);
                addTurn(samples, start, end, turn.start, labels.get(turn.speaker));
            }
        }
        processed += used;
        used = 0;
    }

    private Map<Integer, Integer> labelsFor(float[] samples, List<SpeakerTimeline.Span> turns) throws IOException {
        Map<Integer, SpeakerTimeline.Span> representatives = new HashMap<>();
        for (SpeakerTimeline.Span turn : turns) {
            if (turn.speaker == SpeakerTimeline.UNCLEAR) continue;
            SpeakerTimeline.Span current = representatives.get(turn.speaker);
            if (current == null || turn.length() > current.length()) representatives.put(turn.speaker, turn);
        }
        Map<Integer, Integer> labels = new HashMap<>();
        Set<Integer> assigned = new HashSet<>();
        int previousVoices = voices.size();
        for (SpeakerTimeline.Span turn : turns) {
            if (turn.speaker == SpeakerTimeline.UNCLEAR) continue;
            if (labels.containsKey(turn.speaker)) continue;
            checkCancelled();
            SpeakerTimeline.Span reference = representatives.get(turn.speaker);
            int length = Math.min(reference.length(), 8 * RATE);
            int start = reference.start + (reference.length() - length) / 2;
            float[] voice = length >= RATE ? voice(Arrays.copyOfRange(samples, start, start + length)) : null;
            int match = -1;
            boolean capped = expected > 0 && voices.size() >= expected;
            float best = capped ? -2 : MATCH_MINIMUM;
            if (voice != null) {
                for (int i = 0; i < previousVoices; i++) {
                    float[] earlier = voices.get(i);
                    if (assigned.contains(i) || earlier == null) continue;
                    float similarity = cosine(voice, earlier);
                    if (similarity >= best) {
                        best = similarity;
                        match = i;
                    }
                }
            }
            if (match < 0 && capped) {
                for (int i = 0; i < previousVoices; i++) {
                    if (!assigned.contains(i)) {
                        match = i;
                        break;
                    }
                }
            }
            if (match < 0) {
                match = voices.size();
                voices.add(voice);
            }
            assigned.add(match);
            labels.put(turn.speaker, match + 1);
        }
        return labels;
    }

    private float[] voice(float[] samples) {
        OnlineStream stream = extractor.createStream();
        try {
            stream.acceptWaveform(samples, RATE);
            stream.inputFinished();
            return extractor.isReady(stream) ? extractor.compute(stream) : null;
        } finally { stream.release(); }
    }

    static float cosine(float[] left, float[] right) {
        if (left.length != right.length) return 0;
        double dot = 0, leftPower = 0, rightPower = 0;
        for (int i = 0; i < left.length; i++) {
            dot += left[i] * right[i];
            leftPower += left[i] * left[i];
            rightPower += right[i] * right[i];
        }
        return leftPower > 0 && rightPower > 0 ? (float) (dot / Math.sqrt(leftPower * rightPower)) : 0;
    }

    private void addTurn(float[] samples, int start, int end, int offset, Integer label) throws IOException {
        for (int at = start; at < end; at += PhoneWhisper.MAX_SEGMENT) {
            checkCancelled();
            int until = Math.min(end, at + PhoneWhisper.MAX_SEGMENT);
            String spoken = PhoneWhisper.recognize(recognizer, Arrays.copyOfRange(samples, at, until));
            if (spoken.isEmpty()) continue;
            if (transcript.length() > 0) transcript.append('\n');
                        transcript.append('[').append(timestamp(processed + Math.max(offset, at))).append("] Speaker ")
                    .append(label == null ? "unclear" : label).append(": ").append(spoken);
        }
    }

    private static void checkCancelled() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Transcription stopped.");
    }

    private static int sampleAt(float seconds, int available) {
        return Math.min(available, Math.max(0, Math.round(seconds * RATE)));
    }

    static String timestamp(long sample) {
        long seconds = sample / RATE;
        return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

}




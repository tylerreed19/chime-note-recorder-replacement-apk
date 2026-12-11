package net.notesync;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class SpeakerTimeline {
    static final int UNCLEAR = -1;

    static final class Span {
        final int start, end, speaker;
        Span(int start, int end, int speaker) {
            this.start = start;
            this.end = end;
            this.speaker = speaker;
        }
        int length() { return end - start; }
    }

    static List<Span> resolve(List<Span> detected, int sampleRate) {
        TreeMap<Integer, List<int[]>> events = new TreeMap<>();
        for (Span span : detected) {
            if (span.length() <= 0) continue;
            events.computeIfAbsent(span.start, ignored -> new ArrayList<>()).add(new int[]{span.speaker, 1});
            events.computeIfAbsent(span.end, ignored -> new ArrayList<>()).add(new int[]{span.speaker, -1});
        }
        Map<Integer, Integer> active = new HashMap<>();
        List<Span> timeline = new ArrayList<>();
        int last = 0;
        for (Map.Entry<Integer, List<int[]>> event : events.entrySet()) {
            int time = event.getKey();
            if (time > last && !active.isEmpty()) {
                int group = active.size() == 1 ? active.keySet().iterator().next() : UNCLEAR;
                append(timeline, new Span(last, time, group), 0);
            }
            for (int[] change : event.getValue()) {
                int count = active.getOrDefault(change[0], 0) + change[1];
                if (count == 0) active.remove(change[0]);
                else active.put(change[0], count);
            }
            last = time;
        }

        List<Span> merged = new ArrayList<>();
        int shortOverlap = sampleRate / 3;
        int shortGap = sampleRate / 4;
        for (int i = 0; i < timeline.size(); i++) {
            Span current = timeline.get(i);
            if (current.speaker == UNCLEAR && current.length() <= shortOverlap && i > 0 && i + 1 < timeline.size()) {
                Span before = timeline.get(i - 1);
                Span after = timeline.get(i + 1);
                if (before.speaker == after.speaker && before.speaker != UNCLEAR
                        && before.end == current.start && current.end == after.start) {
                    current = new Span(current.start, current.end, before.speaker);
                }
            }
            append(merged, current, shortGap);
        }

        // Very short interruptions can be real. Keep the audio but leave the attribution open
        // when there is too little single-speaker evidence to assign it confidently.
        List<Span> output = new ArrayList<>();
        int reliable = sampleRate * 3 / 10;
        for (Span span : merged) {
            int speaker = span.length() < reliable ? UNCLEAR : span.speaker;
            append(output, new Span(span.start, span.end, speaker), 0);
        }
        return output;
    }

    private static void append(List<Span> spans, Span current, int allowedGap) {
        if (!spans.isEmpty()) {
            int last = spans.size() - 1;
            Span before = spans.get(last);
            if (before.speaker == current.speaker && current.start - before.end <= allowedGap) {
                spans.set(last, new Span(before.start, current.end, current.speaker));
                return;
            }
        }
        spans.add(current);
    }
}

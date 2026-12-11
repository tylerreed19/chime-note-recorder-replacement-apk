package net.notesync;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class RecordingToolsTest {
    public static void main(String[] args) throws Exception {
        String transcript = "[00:00:01] Speaker 1: Hello.\n[00:00:04] Speaker 2: Hi.\n"
                + "[00:00:06] Speaker 1: I will send it Friday.\n";
        SpeakerNames edits = new SpeakerNames(transcript, "");
        edits.rename(edits.turns().get(2), "Morgan", false);
        String display = edits.renderTranscript(transcript);
        check(display.contains("Speaker 1: Hello") && display.contains("Morgan: I will"), "single edit scope");
        check(edits.renderSummary("[00:00:06] Speaker 1: I will").contains("Morgan:"), "single edit in time-stamped outputs");
        check(edits.renderSummary("Speaker 1 said hello.").equals("Speaker 1 said hello."), "no guessed single edit");
        SpeakerNames reloaded = new SpeakerNames(transcript, edits.json());
        check(reloaded.renderTranscript(transcript).equals(display), "persistent names");
        reloaded.rename(reloaded.turns().get(0), "Alex $", true);
        String all = reloaded.renderTranscript(transcript);
        check(all.contains("Alex $: Hello") && all.contains("Alex $: I will")
                && all.contains("Speaker 2: Hi"), "all edit scope");
        check(reloaded.renderSummary("Speaker 1 confirmed it. Speaker 10 did not.").contains("Alex $ confirmed it. Speaker 10"),
                "safe text substitution and label boundaries");
        check(new SpeakerNames(transcript + "\nNew line", reloaded.json()).name(edits.turns().get(0)).equals("Speaker 1"),
                "edits do not cross revised transcripts");

        String results = TemplateResults.append("", "Meeting Minutes", "Minutes", transcript);
        results = TemplateResults.append(results, "Phone Call Recap", "Call", transcript);
        results = TemplateResults.append(results, "Meeting Minutes", "Revised", transcript);
        check(TemplateResults.read(results).size() == 2, "different templates survive");
        check(TemplateResults.read(results).get(1).body.equals("Revised"), "reapplication updates its own output");
        results = TemplateResults.append(results, "Meeting Minutes", "New", transcript + "new");
        check(TemplateResults.read(results).size() == 3, "prior transcript outputs preserved");

        String date = RecordingDates.display("20250115163000.opus", Locale.US);
        check(date.contains("Jan 15, 2025") && date.contains("4:30"), "recorder date and time");
        check(RecordingDates.display("20260231120000", Locale.US).isEmpty(), "invalid recording date");
        check(RecordingDates.display("202501151630009", Locale.US).isEmpty(), "avoid dates inside serial numbers");

        List<SpeakerTimeline.Span> detected = new ArrayList<>();
        detected.add(new SpeakerTimeline.Span(0, 2000, 1));
        detected.add(new SpeakerTimeline.Span(1500, 4000, 2));
        List<SpeakerTimeline.Span> resolved = SpeakerTimeline.resolve(detected, 1000);
        check(resolved.size() == 3 && resolved.get(1).speaker == SpeakerTimeline.UNCLEAR
                && resolved.get(1).start == 1500 && resolved.get(2).start == 2000, "overlapping speakers remain uncertain");
        detected.clear();
        detected.add(new SpeakerTimeline.Span(0, 3000, 1));
        detected.add(new SpeakerTimeline.Span(1500, 1700, 2));
        resolved = SpeakerTimeline.resolve(detected, 1000);
        check(resolved.size() == 1 && resolved.get(0).length() == 3000, "suppress brief unstable overlap");
        System.out.println("Speaker editing, template persistence, recorded dates and speaker timeline tests passed.");
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}

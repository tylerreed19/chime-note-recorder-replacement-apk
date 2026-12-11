package net.notesync;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

final class SpeakerNames {
    private static final String LABEL = "Speaker (?:\\d+|unclear)";
    private static final Pattern TURN = Pattern.compile("^(\\[\\d{2,}:\\d{2}:\\d{2}]) (" + LABEL + "):\\s*(.*)$");
    private static final Pattern REFERENCE = Pattern.compile(
            "(?:(\\[\\d{2,}:\\d{2}:\\d{2}])\\s+)?\\b(" + LABEL + ")\\b");
    private final List<Turn> turns = new ArrayList<>();
    private final JSONObject groups;
    private final String fingerprint;
    private final JSONObject individual;

    static final class Turn {
        final int line;
        final String time, speaker, speech;
        Turn(int line, String time, String speaker, String speech) {
            this.line = line;
            this.time = time;
            this.speaker = speaker;
            this.speech = speech;
        }
        String key() { return line + "|" + time + "|" + speaker; }
    }

    SpeakerNames(String transcript, String saved) {
        fingerprint = TemplateResults.fingerprint(transcript);
        JSONObject names;
        try { names = saved.isEmpty() ? new JSONObject() : new JSONObject(saved); }
        catch (Exception failure) { names = new JSONObject(); }
        if (!fingerprint.equals(names.optString("fingerprint"))) names = new JSONObject();
        JSONObject group = names.optJSONObject("groups");
        JSONObject one = names.optJSONObject("individual");
        groups = group == null ? new JSONObject() : group;
        individual = one == null ? new JSONObject() : one;
        String[] lines = transcript.split("\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            Matcher match = TURN.matcher(lines[i]);
            if (match.matches()) turns.add(new Turn(i, match.group(1), match.group(2), match.group(3)));
        }
    }

    List<Turn> turns() { return turns; }

    String name(Turn turn) {
        return individual.optString(turn.key(), groups.optString(turn.speaker, turn.speaker));
    }

    void rename(Turn turn, String name, boolean all) throws Exception {
        String clean = name.trim();
        if (clean.isEmpty() || clean.length() > 80 || clean.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Enter a speaker name of 1 to 80 characters.");
        }
        if (all && !turn.speaker.equals("Speaker unclear")) {
            if (clean.equals(turn.speaker)) groups.remove(turn.speaker);
            else groups.put(turn.speaker, clean);
            for (Turn current : turns) {
                if (current.speaker.equals(turn.speaker)) individual.remove(current.key());
            }
        } else if (clean.equals(groups.optString(turn.speaker, turn.speaker))) {
            individual.remove(turn.key());
        } else {
            individual.put(turn.key(), clean);
        }
    }

    String json() throws Exception {
        return new JSONObject().put("fingerprint", fingerprint).put("groups", groups).put("individual", individual).toString();
    }

    String renderTranscript(String transcript) {
        String[] lines = transcript.split("\\n", -1);
        for (Turn turn : turns) {
            if (!name(turn).equals(turn.speaker)) {
                lines[turn.line] = turn.time + " " + name(turn) + ": " + turn.speech;
            }
        }
        return String.join("\n", lines);
    }

    String renderSummary(String summary) {
        Matcher matcher = REFERENCE.matcher(summary);
        StringBuffer output = new StringBuffer();
        while (matcher.find()) {
            String time = matcher.group(1);
            String speaker = matcher.group(2);
            String label = groups.optString(speaker, speaker);
            if (time != null) {
                Turn unique = null;
                for (Turn turn : turns) {
                    if (!turn.time.equals(time) || !turn.speaker.equals(speaker)) continue;
                    if (unique != null) {
                        unique = null;
                        break;
                    }
                    unique = turn;
                }
                if (unique != null) label = name(unique);
            }
            if (!label.equals(speaker)) {
                matcher.appendReplacement(output, Matcher.quoteReplacement(time == null ? label : time + " " + label));
            }
        }
        matcher.appendTail(output);
        return output.toString();
    }
}


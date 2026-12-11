package net.notesync;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

final class TemplateResults {
    static final class Entry {
        final String title, body, fingerprint;
        final boolean generated;
        Entry(String title, String body, String fingerprint, boolean generated) {
            this.title = title;
            this.body = body;
            this.fingerprint = fingerprint;
            this.generated = generated;
        }
    }

    static List<Entry> read(String saved) {
        List<Entry> results = new ArrayList<>();
        if (saved.isEmpty()) return results;
        try {
            JSONArray items = new JSONArray(saved);
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                results.add(new Entry(item.getString("title"), item.getString("body"), item.getString("fingerprint"), item.optBoolean("generated", false)));
            }
        } catch (Exception ignored) { }
        return results;
    }

    static String append(String saved, String title, String body, String transcript) throws Exception {
        String fingerprint = fingerprint(transcript);
        List<Entry> results = read(saved);
        results.removeIf(item -> item.title.equals(title) && item.fingerprint.equals(fingerprint));
        results.add(new Entry(title, body, fingerprint, true));
        JSONArray items = new JSONArray();
        for (Entry item : results) {
            items.put(new JSONObject().put("title", item.title).put("body", item.body)
                    .put("fingerprint", item.fingerprint).put("generated", item.generated));
        }
        return items.toString();
    }

    static String fingerprint(String transcript) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(transcript.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte value : bytes) {
                hex.append(Character.forDigit((value >>> 4) & 15, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}


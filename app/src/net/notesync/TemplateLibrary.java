package net.notesync;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

final class TemplateLibrary {
    private static final int LIMIT = 256 * 1024;
    private static final int MAX_ENTRIES = 60;
    static final Set<String> KINDS = new HashSet<>(Arrays.asList(
            "overview", "detail", "quote", "action", "decision", "question", "risk", "date",
            "people", "metric", "positive", "timeline", "definition", "example"));

    static final class Section {
        final String title, kind;
        Section(String title, String kind) {
            this.title = title;
            this.kind = kind;
        }
    }

    static final class Template {
        final String name, category, description, author, prompt;
        final List<Section> sections;
        Template(String name, String category, String description, String author, String prompt, List<Section> sections) {
            this.name = name;
            this.category = category;
            this.description = description;
            this.author = author;
            this.prompt = prompt;
            this.sections = sections;
        }

        String instructions() {
            StringBuilder result = new StringBuilder(prompt);
            if (!sections.isEmpty()) {
                result.append("\nUse these sections in order. Omit sections with no supported information. "
                        + "Preserve speaker labels when attribution matters. Never guess a person's name, role or deadline.");
                for (Section section : sections) result.append("\n- ").append(section.title);
            }
            return result.toString();
        }

        JSONObject json() throws Exception {
            JSONArray serialized = new JSONArray();
            for (Section section : sections) serialized.put(new JSONObject().put("title", section.title)
                    .put("kind", section.kind));
            return new JSONObject().put("name", name).put("category", category)
                    .put("description", description).put("author", author)
                    .put("prompt", prompt).put("sections", serialized);
        }
    }

    static List<Template> parse(String input) throws Exception {
        if (input.getBytes(StandardCharsets.UTF_8).length > LIMIT) throw new IOException("Template pack is too large.");
        JSONObject pack = new JSONObject(input);
        if (pack.getInt("version") != 1) throw new IOException("Unsupported template-pack version.");
        JSONArray entries = pack.getJSONArray("templates");
        if (entries.length() < 1 || entries.length() > MAX_ENTRIES) throw new IOException("A pack must contain 1 to 60 templates.");
        List<Template> templates = new ArrayList<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject row = entries.getJSONObject(i);
            String name = field(row, "name", 90, true);
            String category = field(row, "category", 45, true);
            String description = field(row, "description", 300, false);
            String author = field(row, "author", 80, false);
            String prompt = field(row, "prompt", 3000, false);
            JSONArray rawSections = row.getJSONArray("sections");
            if (rawSections.length() < 1 || rawSections.length() > 12) throw new IOException(name + " needs 1 to 12 template sections.");
            List<Section> sections = new ArrayList<>();
            for (int j = 0; j < rawSections.length(); j++) {
                JSONObject section = rawSections.getJSONObject(j);
                String kind = field(section, "kind", 16, true);
                if (!KINDS.contains(kind)) throw new IOException("Unknown section type in " + name + ".");
                sections.add(new Section(field(section, "title", 90, true), kind));
            }
            templates.add(new Template(name, category, description, author, prompt, sections));
        }
        return templates;
    }

    static String serialize(List<Template> templates) throws Exception {
        if (templates.size() > MAX_ENTRIES) throw new IOException("Your collection can hold up to 60 imported templates.");
        JSONArray items = new JSONArray();
        for (Template template : templates) items.put(template.json());
        String pack = new JSONObject().put("version", 1).put("templates", items).toString(2);
        if (pack.getBytes(StandardCharsets.UTF_8).length > LIMIT) throw new IOException("Template pack is too large.");
        return pack;
    }

    private static String field(JSONObject row, String key, int limit, boolean required) throws Exception {
        String value = required ? row.getString(key).trim() : row.optString(key, "").trim();
        if (value.length() > limit || (required && value.isEmpty())) throw new IOException("Invalid template field " + key + ".");
        if (!key.equals("prompt") && value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IOException("Invalid characters in template field " + key + ".");
        }
        return value;
    }

    static String read(InputStream input) throws IOException {
        if (input == null) throw new IOException("Template pack could not be opened.");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (bytes.size() + count > LIMIT) throw new IOException("Template pack is too large.");
            bytes.write(buffer, 0, count);
        }
        String value = bytes.toString("UTF-8");
        return value.startsWith("\ufeff") ? value.substring(1) : value;
    }

    static String publicPack(String address) throws IOException {
        URL url = new URL(address);
        if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null || url.getHost().isEmpty()) {
            throw new IOException("Enter a direct public HTTPS link to a template pack.");
        }
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(12_000);
        connection.setRequestProperty("Accept", "application/json");
        try {
            if (connection.getResponseCode() != 200) throw new IOException("Could not load this pack. Use a direct public HTTPS link.");
            try (InputStream input = connection.getInputStream()) { return read(input); }
        } finally { connection.disconnect(); }
    }
}

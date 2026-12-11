package net.notesync;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

final class ProcessingClient {
    private static final String OPENAI = "https://api.openai.com/v1/";
    private static final String LOCAL = "http://127.0.0.1:8876/";
    private static final long CLOUD_LIMIT = 24_000_000;
    private final String key;

    ProcessingClient(String key) {
        this.key = key;
    }

    String transcribe(File audio, String extension) throws Exception {
        if (key.isEmpty()) {
            HttpURLConnection connection = open(LOCAL + "transcribe", "application/octet-stream");
            try {
                connection.setFixedLengthStreamingMode(audio.length());
                try (OutputStream stream = connection.getOutputStream()) { copy(audio, stream); }
                return request(connection).getString("text");
            } finally { connection.disconnect(); }
        }
        if (audio.length() > CLOUD_LIMIT) {
            throw new IOException("This file exceeds the cloud upload limit. Use the Windows engine for long recordings.");
        }
        String boundary = "NoteSync" + UUID.randomUUID();
        String head = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n"
                + "gpt-transcribe\r\n--" + boundary
                + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"recording." + extension
                + "\"\r\nContent-Type: application/octet-stream\r\n\r\n";
        byte[] prefix = head.getBytes(StandardCharsets.UTF_8);
        byte[] footer = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = open(OPENAI + "audio/transcriptions", "multipart/form-data; boundary=" + boundary);
        try {
            connection.setFixedLengthStreamingMode(prefix.length + audio.length() + footer.length);
            try (OutputStream stream = connection.getOutputStream()) {
                stream.write(prefix);
                copy(audio, stream);
                stream.write(footer);
            }
            return request(connection).getString("text");
        } finally { connection.disconnect(); }
    }

    String summarize(String transcript, String format) throws Exception {
        if (key.isEmpty()) throw new IOException("An OpenAI key is required for cloud summaries.");
        JSONArray messages = new JSONArray()
                .put(new JSONObject().put("role", "system").put("content", SummaryPrompts.system()))
                .put(new JSONObject().put("role", "user").put("content",
                        SummaryPrompts.finalRequest(SummaryPrompts.source(transcript), format, false)));
        JSONObject response = json(OPENAI + "chat/completions", new JSONObject()
                .put("model", "gpt-4.1-mini").put("messages", messages)
                .put("max_completion_tokens", format == null ? 550 : 1500));
        return response.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
    }
    private JSONObject json(String target, JSONObject payload) throws Exception {
        HttpURLConnection connection = open(target, "application/json; charset=utf-8");
        try {
            byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream stream = connection.getOutputStream()) { stream.write(body); }
            return request(connection);
        } finally { connection.disconnect(); }
    }

    private HttpURLConnection open(String target, String contentType) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(target).openConnection();
        connection.setRequestMethod("POST");
        connection.setInstanceFollowRedirects(false);
        connection.setDoOutput(true);
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(key.isEmpty() ? 900_000 : 180_000);
        connection.setRequestProperty("Content-Type", contentType);
        if (!key.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + key);
        return connection;
    }

    private JSONObject request(HttpURLConnection connection) throws Exception {
        int status = connection.getResponseCode();
        boolean success = status >= 200 && status < 300;
        InputStream source = success ? connection.getInputStream() : connection.getErrorStream();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (source != null) {
            try (InputStream stream = source) { streamCopy(stream, bytes, 8_000_000); }
        }
        String body = bytes.toString("UTF-8");
        if (!success) {
            String detail = "";
            try {
                JSONObject data = new JSONObject(body);
                JSONObject error = data.optJSONObject("error");
                if (error != null) {
                    String code = error.optString("code", "");
                    if (code.matches("[a-zA-Z0-9_-]{1,64}")) detail = " · " + code;
                } else if (key.isEmpty()) detail = " · " + data.optString("error");
            } catch (Exception ignored) { }
            throw new IOException("Processing failed (HTTP " + status + ")" + detail
                    + (status == 401 ? ". Check the OpenAI API key." : ""));
        }
        return new JSONObject(body);
    }

    private static void copy(File source, OutputStream destination) throws IOException {
        try (InputStream stream = new FileInputStream(source)) {
            streamCopy(stream, destination, Long.MAX_VALUE);
        }
    }

    private static void streamCopy(InputStream source, OutputStream destination, long limit) throws IOException {
        byte[] buffer = new byte[65536];
        long total = 0;
        int count;
        while ((count = source.read(buffer)) != -1) {
            total += count;
            if (total > limit) throw new IOException("The processing response exceeded the size limit.");
            destination.write(buffer, 0, count);
        }
    }
}


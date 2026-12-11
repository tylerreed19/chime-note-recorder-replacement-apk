package net.notesync;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class PhoneSummary {
    static String generate(Context context, String transcript, String format, Consumer<String> status) throws Exception {
        if (!SummaryModel.supported(context)) throw new IOException("On-phone AI summaries require a 64-bit ARM phone.");
        if (!SummaryModel.ready(context)) throw new IOException("Set up on-phone AI summaries first.");
        String source = SummaryPrompts.source(transcript);
        List<String> parts = SummaryPrompts.chunks(source);
        if (parts.isEmpty()) throw new IOException("There is no transcript to summarize.");
        boolean condensed = parts.size() > 1;
        if (condensed) {
            int pass = 1;
            while (parts.size() > 1) {
                List<String> notes = new ArrayList<>();
                for (int i = 0; i < parts.size(); i++) {
                    status.accept("Summarizing part " + (i + 1) + " of " + parts.size() + "…");
                    notes.add(run(context, SummaryPrompts.segmentRequest(parts.get(i), i + 1, parts.size()), 180));
                }
                source = String.join("\n\n", notes);
                List<String> next = SummaryPrompts.chunks(source);
                if (pass++ >= 4 && next.size() > 1) {
                    throw new IOException("This transcript is too long for on-phone synthesis. Try the OpenAI engine.");
                }
                parts = next;
            }
            source = parts.get(0);
        }
        status.accept("Writing the AI summary…");
        return run(context, SummaryPrompts.finalRequest(source, format, condensed), format == null ? 320 : 700);
    }

    private static String run(Context context, String request, int tokens) throws Exception {
        File nativeDir = new File(context.getApplicationInfo().nativeLibraryDir);
        File binary = new File(nativeDir, "libnotesync-summary.so");
        File prompt = File.createTempFile("summary-prompt-", ".txt", context.getCacheDir());
        File output = null;
        File errors = null;
        Process child = null;
        try {
            output = File.createTempFile("summary-output-", ".txt", context.getCacheDir());
            errors = File.createTempFile("summary-errors-", ".txt", context.getCacheDir());
            try (FileOutputStream stream = new FileOutputStream(prompt)) {
                stream.write(SummaryPrompts.qwen(request).getBytes(StandardCharsets.UTF_8));
            }
            int threads = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() / 2));
            ProcessBuilder builder = new ProcessBuilder(binary.getAbsolutePath(),
                    "--model", SummaryModel.file(context).getAbsolutePath(), "--file", prompt.getAbsolutePath(),
                    "--ctx-size", "8192", "--n-predict", Integer.toString(tokens),
                    "--threads", Integer.toString(threads), "--no-warmup", "--temp", "0.2", "--seed", "42",
                    "--no-context-shift", "--no-conversation", "--no-display-prompt", "--no-escape");
            builder.environment().put("LD_LIBRARY_PATH", nativeDir.getAbsolutePath());
            builder.directory(nativeDir).redirectOutput(output).redirectError(errors);
            child = builder.start();
            child.getOutputStream().close();
            if (!child.waitFor(300, TimeUnit.SECONDS)) throw new IOException("On-phone AI summarization timed out.");
            if (child.exitValue() != 0) throw new IOException("The on-phone AI engine stopped (code "
                    + child.exitValue() + "). Try again or select OpenAI in Processing.");
            String result = cleanOutput(readOutput(output));
            if (result.isEmpty()) throw new IOException("The AI model returned an empty summary.");
            return result;
        } finally {
            if (child != null && child.isAlive()) child.destroyForcibly();
            prompt.delete();
            if (output != null) output.delete();
            if (errors != null) errors.delete();
        }
    }

    static String cleanOutput(String text) {
        return text.replace("<|im_end|>", "").replace("<|endoftext|>", "")
                .replaceFirst("\\s*\\[end of text]\\s*$", "").trim()
                .replaceFirst("(?i)^(?:hello|hi)[,!.]\\s+", "");
    }

    private static String readOutput(File output) throws IOException {
        try (FileInputStream input = new FileInputStream(output);
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] block = new byte[8192];
            int count;
            while ((count = input.read(block)) != -1) {
                if (bytes.size() + count > 262144) throw new IOException("The AI response exceeded its size limit.");
                bytes.write(block, 0, count);
            }
            return bytes.toString("UTF-8");
        }
    }
}



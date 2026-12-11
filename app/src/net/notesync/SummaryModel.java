package net.notesync;

import android.content.Context;
import android.os.StatFs;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.function.IntConsumer;

final class SummaryModel {
    private static final long SIZE = 1_117_320_736L;
    private static final String SHA = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e";
    private static final String URL_STRING = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/"
            + "91cad51170dc346986eccefdc2dd33a9da36ead9/qwen2.5-1.5b-instruct-q4_k_m.gguf";

    static File file(Context context) { return new File(context.getFilesDir(), "qwen2.5-summary-q4.gguf"); }

    static boolean ready(Context context) {
        File model = file(context);
        return model.isFile() && model.length() == SIZE;
    }

    static boolean supported(Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, "libnotesync-summary.so").isFile();
    }

    static void download(Context context, IntConsumer progress) throws Exception {
        if (ready(context)) return;
        File target = file(context);
        File partial = new File(target.getParentFile(), target.getName() + ".part");
        long offset = partial.isFile() ? partial.length() : 0;
        if (offset > SIZE) {
            if (!partial.delete()) throw new IOException("Could not reset the model download.");
            offset = 0;
        }
        if (new StatFs(context.getFilesDir().getAbsolutePath()).getAvailableBytes() < SIZE - offset + 64L * 1024 * 1024) {
            throw new IOException("Free at least 1.2 GB on the phone for the AI summary model.");
        }
        if (offset < SIZE) transfer(partial, offset, progress);
        progress.accept(-1);
        if (partial.length() != SIZE) throw new IOException("The model download ended early. Retry to resume.");
        if (!SHA.equals(hash(partial))) {
            partial.delete();
            throw new IOException("The downloaded model failed verification. Try downloading it again.");
        }
        if (!partial.renameTo(target)) throw new IOException("Could not install the verified AI summary model.");
        progress.accept(100);
    }

    private static void transfer(File partial, long offset, IntConsumer progress) throws IOException {
        HttpURLConnection connection = connect(new URL(URL_STRING), offset);
        try {
            int code = connection.getResponseCode();
            if (code == 206 && offset > 0) {
                String range = connection.getHeaderField("Content-Range");
                if (range == null || !range.startsWith("bytes " + offset + "-") || !range.endsWith("/" + SIZE)) {
                    throw new IOException("The server returned an unexpected model download range.");
                }
            } else if (code == 200) offset = 0;
            else throw new IOException("The model download failed (HTTP " + code + "). Retry to resume.");
            long total = offset;
            int shown = -1;
            try (InputStream input = new BufferedInputStream(connection.getInputStream(), 65536);
                 FileOutputStream output = new FileOutputStream(partial, offset > 0)) {
                byte[] block = new byte[65536];
                int count;
                while ((count = input.read(block)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("Model setup stopped.");
                    if (total + count > SIZE) throw new IOException("The model download exceeded its expected size.");
                    output.write(block, 0, count);
                    total += count;
                    int percent = (int) (total * 100 / SIZE);
                    if (percent != shown) {
                        shown = percent;
                        progress.accept(percent);
                    }
                }
            }
        } finally { connection.disconnect(); }
    }

    private static HttpURLConnection connect(URL url, long offset) throws IOException {
        for (int hop = 0; hop < 8; hop++) {
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null || !trusted(url.getHost())) {
                throw new IOException("The model download redirected to an unexpected server.");
            }
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(40_000);
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (offset > 0) connection.setRequestProperty("Range", "bytes=" + offset + "-");
            try {
                int code = connection.getResponseCode();
                if (code < 300 || code > 399) return connection;
                String location = connection.getHeaderField("Location");
                if (location == null) throw new IOException("The model server did not provide a download location.");
                url = new URL(url, location);
            } catch (IOException failure) {
                connection.disconnect();
                throw failure;
            }
            connection.disconnect();
        }
        throw new IOException("The model server returned too many redirects.");
    }

    private static boolean trusted(String host) {
        String name = host.toLowerCase(Locale.ROOT);
        return name.equals("huggingface.co") || name.endsWith(".huggingface.co")
                || name.equals("hf.co") || name.endsWith(".hf.co")
                || name.equals("xethub.hf.co") || name.endsWith(".xethub.hf.co");
    }

    private static String hash(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[262144];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        StringBuilder hex = new StringBuilder();
        for (byte value : digest.digest()) {
            hex.append(Character.forDigit((value >>> 4) & 15, 16));
            hex.append(Character.forDigit(value & 15, 16));
        }
        return hex.toString();
    }
}

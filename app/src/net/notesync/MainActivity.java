package net.notesync;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.*;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

@SuppressLint("MissingPermission")
public final class MainActivity extends Activity implements RecorderLink.Listener {
    private static final int PAPER = 0xfff5f6ef, INK = 0xff172e27, GREEN = 0xff175a46,
            PALE = 0xffe1ece3, MUTED = 0xff50665d, WHITE = 0xffffffff;
    private static final int IMPORT = 10, AUDIO = 11, NOTES = 12, PERMISSION = 13, RAW = 14, TEMPLATE_IMPORT = 15, TEMPLATE_EXPORT = 16;

    private enum Page { LIBRARY, RECORDER, DETAIL }
    private enum Engine { PHONE, WINDOWS, OPENAI }
    private enum AnalysisKind { TRANSCRIPT, SUMMARY, TEMPLATE }
    private AnalysisKind analysisKind = AnalysisKind.TRANSCRIPT;
    private Engine engine = Engine.PHONE;
    private static final class Clip {
        final File folder;
        final String title, extension, originalName;
        Clip(File folder, String title, String extension, String originalName) {
            this.folder = folder;
            this.title = title;
            this.extension = extension;
            this.originalName = originalName;
        }
        File file(String name) { return new File(folder, name); }
        File audio() { return file("audio." + extension); }
        File transcript() { return file("transcript.txt"); }
        File summary() { return file("ai-summary.txt"); }
        File legacySummary() { return file("summary.txt"); }
        File speakers() { return file("speaker-names.json"); }
        File results() { return file("template-results.json"); }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, BluetoothDevice> found = new LinkedHashMap<>();
    private final List<RecorderLink.Recording> recordings = new ArrayList<>();
    private Page page = Page.LIBRARY;
    private RecorderLink recorder;
    private BluetoothLeScanner scanner;
    private ScanCallback scan;
    private LinearLayout root, body;
    private ScrollView scroll;
    private TextView deviceText, taskText;
    private Button playButton;
    private MediaPlayer player;
    private File analysisClip, previewFile;
    private boolean analysisActive, transferActive;
    private String analysisText = "", transferText = "", transferName = "", previewName = "", playingPreview = "";
    private int analysisPercent = -1, transferPercent = -1, shownTemplate = -1;
    private InlineProgress analysisView, transferView;
    private LinearLayout templateSection, standardSummarySection;
    private boolean revealTemplate, revealStandard;
    private boolean connected, showAll, closed;
    private int jobs;
    private String status = "Connect your recorder to view its files.", task = "", apiKey = "";
    private File library;
    private final List<TemplateLibrary.Template> starter = new ArrayList<>();
    private final List<TemplateLibrary.Template> imported = new ArrayList<>();
    private String templateExport;
    private Clip selected, exportClip;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        recorder = new RecorderLink(this, this);
        library = new File(getFilesDir(), "recordings");
        library.mkdirs();
        try (InputStream input = getAssets().open("starter-templates.json")) {
            starter.addAll(TemplateLibrary.parse(TemplateLibrary.read(input)));
            String saved = read(templateFile());
            if (!saved.isEmpty()) imported.addAll(TemplateLibrary.parse(saved));
        } catch (Exception failure) {
            task = "Could not load templates. " + message(failure);
        }
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        root = column();
        root.setBackgroundColor(PAPER);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return insets;
        });
        setContentView(root);
        draw();
    }

    private void draw() {
        int position = scroll == null ? 0 : scroll.getScrollY();
        analysisView = null;
        templateSection = null;
        standardSummarySection = null;
        transferView = null;
        root.removeAllViews();
        LinearLayout top = column();
        top.setPadding(dp(20), dp(12), dp(20), dp(5));
        root.addView(top);
        LinearLayout title = row(top);
        title.addView(text("Note Sync", 31, INK, true), new LinearLayout.LayoutParams(0, dp(52), 1));
        button(title, "Processing", false, this::settings, false);
        LinearLayout tabs = row(top);
        button(tabs, "Library", page != Page.RECORDER, () -> navigate(Page.LIBRARY), true);
        button(tabs, "Recorder", page == Page.RECORDER, () -> navigate(Page.RECORDER), true);
        taskText = text(task, 14, GREEN, false);
        taskText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        taskText.setVisibility(task.isEmpty() ? View.GONE : View.VISIBLE);
        top.addView(taskText);
        scroll = new ScrollView(this);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        body = column();
        body.setPadding(dp(20), dp(15), dp(20), dp(32));
        scroll.addView(body);
        if (page == Page.RECORDER) recorderPage();
        else if (page == Page.DETAIL && selected != null) detail();
        else localLibrary();
        ScrollView current = scroll;
        if (revealTemplate && templateSection != null) {
            LinearLayout section = templateSection;
            revealTemplate = false;
            current.post(() -> current.smoothScrollTo(0, section.getTop()));
        } else if (revealStandard && standardSummarySection != null) {
            LinearLayout section = standardSummarySection;
            revealStandard = false;
            current.post(() -> current.smoothScrollTo(0, section.getTop()));
        } else current.post(() -> current.scrollTo(0, position));
    }

    private void navigate(Page next) {
        stopPlayer();
        if (scroll != null) scroll.scrollTo(0, 0);
        page = next;
        draw();
    }

    private void open(Clip clip) {
        if (selected == null || !selected.folder.equals(clip.folder)) shownTemplate = -1;
        revealStandard = false;
        revealTemplate = false;
        selected = clip;
        navigate(Page.DETAIL);
    }

    private void localLibrary() {
        body.addView(text("Recordings", 24, INK, true));
        button(body, "Import audio", true, this::pickAudio, false);
        button(body, "Template library", false, this::manageTemplates, false);
        if (rawRecovery().isFile()) button(body, "Export last raw download", false, this::exportRaw, false);
        List<Clip> clips = listClips();
        if (clips.isEmpty()) {
            LinearLayout blank = card();
            blank.addView(text("Your library is empty", 18, INK, true));
            blank.addView(text("Download from the Recorder tab or import an audio file.", 15, MUTED, false));
        }
        for (Clip clip : clips) {
            LinearLayout item = card();
            item.addView(text(clip.title, 18, INK, true));
            recordingDate(item, clip.originalName);
            String progress = clip.summary().isFile() ? "Summary ready · "
                    : clip.transcript().isFile() ? "Transcribed · " : "";
            item.addView(text(progress + size(clip.audio().length()), 14, MUTED, false));
            button(item, "Open recording", false, () -> open(clip), false);
        }
    }

    private void recorderPage() {
        body.addView(text("Bluetooth recorder", 24, INK, true));
        deviceText = text(status, 15, MUTED, false);
        deviceText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(deviceText);
        LinearLayout controls = row(body);
        if (connected) {
            button(controls, "Refresh files", true, recorder::refresh, true);
            button(controls, "Disconnect", false, () -> {
                recorder.close();
                status("Recorder disconnected.");
            }, true);
        } else {
            button(controls, scan == null ? "Scan nearby" : "Stop scan", true, () -> {
                if (scan == null) startScan();
                else {
                    endScan();
                    status("Scan stopped.");
                    draw();
                }
            }, true);
            button(controls, showAll ? "Recorders only" : "All nearby", false, () -> {
                showAll = !showAll;
                endScan();
                startScan();
            }, true);
            for (BluetoothDevice candidate : found.values()) {
                String name = candidate.getName();
                button(body, (name == null ? "Unnamed Bluetooth device" : name) + " · "
                        + candidate.getAddress(), false, () -> {
                    endScan();
                    found.clear();
                    recorder.connect(candidate);
                    draw();
                }, false);
            }
        }
        for (RecorderLink.Recording entry : recordings) {
            LinearLayout item = card();
            String title = remoteTitle(entry.name);
            item.addView(text(title, 17, INK, true));
            recordingDate(item, entry.name);
            if (!title.equals(entry.name)) item.addView(text(entry.name, 13, MUTED, false));
            if (entry.name.equals(transferName) && !transferText.isEmpty()) {
                transferView = new InlineProgress(item);
                transferView.show(transferText, transferPercent, transferActive);
            }
            if (!transferActive) {
                LinearLayout actions = row(item);
                if (recorder.supportsPreview()) {
                    button(actions, entry.name.equals(playingPreview) ? "Stop preview" : "Preview",
                            false, () -> preview(entry), true);
                }
                button(actions, "Download", true, () -> recorder.download(entry, false), true);
                button(item, "Rename in Note Sync", false, () -> renameRemote(entry), false);
            }
        }
    }

    private void detail() {
        Clip clip = selected;
        String canonical = read(clip.transcript());
        SpeakerNames names = loadNames(clip, canonical);
        String current = TemplateResults.fingerprint(canonical);
        List<TemplateResults.Entry> results = TemplateResults.read(read(clip.results()));
        button(body, "Back to library", false, () -> navigate(Page.LIBRARY), false);
        body.addView(text(clip.title, 24, INK, true));
        recordingDate(body, clip.originalName);
        LinearLayout controls = row(body);
        playButton = button(controls, player == null ? "Play audio" : "Stop audio", false, () -> play(clip), true);
        button(controls, "Export audio", false, () -> export(clip, AUDIO), true);

        LinearLayout transcript = card();
        transcript.addView(text("Transcript", 20, INK, true));
        if (!canonical.isEmpty()) transcript.addView(selectable(names.renderTranscript(canonical)));
        if (!names.turns().isEmpty()) button(transcript, "Edit speaker names", false, () -> chooseTurn(clip), false);
        showAnalysis(transcript, clip, AnalysisKind.TRANSCRIPT);
        if (!analysisActive || !clip.folder.equals(analysisClip)) {
            button(transcript, canonical.isEmpty() ? "Transcribe" : "Transcribe again", true,
                    () -> transcribe(clip, -1), false);
            button(transcript, "Transcribe with speaker labels", false, () -> speakerOptions(clip), false);
        }

        LinearLayout summary = card();
        standardSummarySection = summary;
        summary.addView(text("AI summary", 20, INK, true));
        if (clip.summary().isFile()) {
            summary.addView(selectable(names.renderSummary(read(clip.summary()))));
        } else if (clip.legacySummary().isFile()) {
            summary.addView(text("Previous extracted notes", 14, MUTED, true));
            summary.addView(selectable(names.renderSummary(read(clip.legacySummary()))));
        } else {
            summary.addView(text("Generate a summary after transcribing.", 14, MUTED, false));
        }
        showAnalysis(summary, clip, AnalysisKind.SUMMARY);
        if (!canonical.isEmpty() && (!analysisActive || !clip.folder.equals(analysisClip))) {
            button(summary, clip.summary().isFile() ? "Regenerate AI summary" : "Generate AI summary",
                    true, () -> generateSummary(clip, null), false);
        }

        if (!canonical.isEmpty()) {
            LinearLayout formats = card();
            templateSection = formats;
            formats.addView(text("Template results", 20, INK, true));
            showAnalysis(formats, clip, AnalysisKind.TEMPLATE);
            if (!analysisActive || !clip.folder.equals(analysisClip)) {
                button(formats, "Apply a template", false, () -> templates(clip), false);
            }
            if (results.isEmpty()) {
                formats.addView(text("Applied templates appear here.", 14, MUTED, false));
            } else {
                int visible = shownTemplate >= 0 && shownTemplate < results.size() ? shownTemplate : results.size() - 1;
                for (int i = 0; i < results.size(); i++) {
                    TemplateResults.Entry entry = results.get(i);
                    int index = i;
                    String label = entry.title + (entry.generated ? "" : " · Extracted notes")
                            + (current.equals(entry.fingerprint) ? "" : " · Earlier transcript");
                    button(formats, label, i == visible, () -> {
                        shownTemplate = index;
                        draw();
                    }, false);
                }
                TemplateResults.Entry entry = results.get(visible);
                formats.addView(selectable(current.equals(entry.fingerprint) ? names.renderSummary(entry.body) : entry.body));
            }
            LinearLayout share = row(body);
            button(share, "Share text", true, () -> shareText(clip), true);
            button(share, "Export notes", false, () -> export(clip, NOTES), true);
        }
        button(body, "Rename recording", false, () -> rename(clip), false);
    }
    private void startScan() {
        String[] permissions = Build.VERSION.SDK_INT >= 31
                ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        for (String permission : permissions) {
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(permissions, PERMISSION);
                return;
            }
        }
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null || !adapter.isEnabled() || adapter.getBluetoothLeScanner() == null) {
            status("Turn on Bluetooth and scan again.");
            return;
        }
        recorder.close();
        found.clear();
        scanner = adapter.getBluetoothLeScanner();
        scan = new ScanCallback() {
            @Override public void onScanResult(int type, ScanResult result) {
                ui.post(() -> {
                    if (scan != this || closed) return;
                    BluetoothDevice candidate = result.getDevice();
                    String name = candidate.getName();
                    boolean recognized = name != null && (name.toLowerCase(Locale.ROOT).contains("chime")
                            || name.equals("HE-V01") || name.equals("HE_V01"));
                    if (!recognized && result.getScanRecord() != null && result.getScanRecord().getServiceUuids() != null) {
                        for (ParcelUuid uuid : result.getScanRecord().getServiceUuids()) {
                            for (RecorderProtocol profile : RecorderProtocol.values()) {
                                if (uuid.getUuid().equals(profile.service)) recognized = true;
                            }
                        }
                    }
                    if ((recognized || showAll) && !found.containsKey(candidate.getAddress())) {
                        found.put(candidate.getAddress(), candidate);
                        if (page == Page.RECORDER) draw();
                    }
                });
            }
            @Override public void onScanFailed(int error) {
                ui.post(() -> {
                    if (scan != this || closed) return;
                    endScan();
                    status("Bluetooth scan failed (" + error + ").");
                    draw();
                });
            }
        };
        ScanCallback active = scan;
        try {
            scanner.startScan(null, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build(), active);
            status("Scanning nearby. Wake the recorder and close the stock app.");
        } catch (RuntimeException failure) {
            endScan();
            status("Bluetooth scan could not start. Check Bluetooth and permissions.");
        }
        draw();
        ui.postDelayed(() -> {
            if (scan != active || closed) return;
            endScan();
            status(found.isEmpty() ? "No recorder found. Wake it and scan again." : "Select your recorder.");
            if (page == Page.RECORDER) draw();
        }, 12_000);
    }

    private void endScan() {
        if (scan != null && scanner != null) {
            try { scanner.stopScan(scan); } catch (RuntimeException ignored) { }
        }
        scanner = null;
        scan = null;
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != PERMISSION) return;
        for (int grant : grants) {
            if (grant != PackageManager.PERMISSION_GRANTED) {
                status("Bluetooth permission is required to find the recorder.");
                return;
            }
        }
        if (grants.length > 0) startScan();
    }

    @Override public void status(String value) {
        status = value;
        if (page == Page.RECORDER && deviceText != null) deviceText.setText(value);
    }

    @Override public void connected(boolean value) {
        connected = value;
        if (!value) {
            recordings.clear();
            transferActive = false;
        }
        updateScreenAwake();
        if (!closed && page == Page.RECORDER) draw();
    }

    @Override public void files(List<RecorderLink.Recording> entries) {
        recordings.clear();
        recordings.addAll(entries);
        if (!closed && page == Page.RECORDER) draw();
    }

    @Override public void transfer(RecorderLink.Recording recording, boolean preview, String description,
                                   int percent, boolean active) {
        boolean redraw = !recording.name.equals(transferName) || transferActive != active;
        transferName = recording.name;
        transferText = description;
        transferPercent = percent;
        transferActive = active;
        if (closed || page != Page.RECORDER) return;
        if (redraw || transferView == null) draw();
        else transferView.show(description, percent, active);
    }

    @Override public void received(RecorderLink.Recording recording, RecorderProtocol protocol, File raw, boolean preview) {
        String title = remoteTitle(recording.name);
        job("", true, false, error -> transfer(recording, preview, error, -1, false), () -> {
            try {
                if (preview) {
                    if (!ChimeOpus.hasHeader(raw)) throw new IOException("Preview is unavailable for this audio format.");
                    File playable = File.createTempFile("preview-", ".ogg", getCacheDir());
                    try { ChimeOpus.wrap(raw, playable); }
                    catch (IOException failure) {
                        playable.delete();
                        throw failure;
                    }
                    return () -> {
                        if (previewFile != null) {
                            stopPlayer();
                            previewFile.delete();
                        }
                        previewName = recording.name;
                        previewFile = playable;
                        transfer(recording, true, "15-second preview ready.", 100, false);
                        if (page == Page.RECORDER) playPreview(recording.name);
                    };
                }
                Clip saved = save(title, recording.name, raw, protocol);
                return () -> {
                    transfer(recording, false, "Downloaded", 100, false);
                    open(saved);
                };
            } catch (Exception | LinkageError failure) {
                if (!preview && raw.renameTo(rawRecovery())) {
                    throw new IOException("Audio conversion failed. Raw download retained. " + message(failure), failure);
                }
                throw failure;
            } finally {
                raw.delete();
            }
        });
    }

    private void recordingDate(LinearLayout parent, String originalName) {
        String date = RecordingDates.display(originalName, Locale.getDefault());
        if (!date.isEmpty()) parent.addView(text(date, 14, MUTED, false));
    }

    private String remoteKey(String originalName) {
        return recorder.identity() + "|" + originalName;
    }

    private String remoteTitle(String originalName) {
        return getSharedPreferences("recorder-titles", MODE_PRIVATE).getString(remoteKey(originalName), originalName);
    }

    private void renameRemote(RecorderLink.Recording entry) {
        String key = remoteKey(entry.name);
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(120)});
        input.setText(remoteTitle(entry.name));
        new AlertDialog.Builder(this).setTitle("Rename in Note Sync")
                .setMessage("This name is used in the recorder list and future downloads. The recorder keeps its original filename.")
                .setView(input).setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (dialog, button) -> {
                    String title = input.getText().toString().trim();
                    android.content.SharedPreferences.Editor edits = getSharedPreferences("recorder-titles", MODE_PRIVATE).edit();
                    if (title.isEmpty() || title.equals(entry.name)) edits.remove(key);
                    else edits.putString(key, title);
                    edits.apply();
                    draw();
                }).show();
    }

    private void preview(RecorderLink.Recording entry) {
        if (entry.name.equals(playingPreview)) {
            stopPlayer();
            draw();
        } else if (entry.name.equals(previewName) && previewFile != null && previewFile.isFile()) {
            playPreview(entry.name);
        } else {
            stopPlayer();
            recorder.download(entry, true);
        }
    }

    private void playPreview(String name) {
        stopPlayer();
        playingPreview = name;
        playFile(previewFile);
        if (page == Page.RECORDER) draw();
    }

    private SpeakerNames loadNames(Clip clip, String transcript) {
        return new SpeakerNames(transcript, read(clip.speakers()));
    }

    private void chooseTurn(Clip clip) {
        SpeakerNames names = loadNames(clip, read(clip.transcript()));
        List<SpeakerNames.Turn> turns = names.turns();
        String[] display = new String[turns.size()];
        for (int i = 0; i < turns.size(); i++) {
            SpeakerNames.Turn turn = turns.get(i);
            String sample = turn.speech.length() > 72 ? turn.speech.substring(0, 72) + "…" : turn.speech;
            display[i] = turn.time + " " + names.name(turn) + "\n" + sample;
        }
        new AlertDialog.Builder(this).setTitle("Choose a speaker turn")
                .setItems(display, (dialog, index) -> editSpeaker(clip, turns.get(index)))
                .setNegativeButton("Close", null).show();
    }

    private void editSpeaker(Clip clip, SpeakerNames.Turn target) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(80)});
        input.setText(loadNames(clip, read(clip.transcript())).name(target));
        LinearLayout layout = column();
        layout.setPadding(dp(20), 0, dp(20), 0);
        layout.addView(text(target.time + " " + target.speech, 15, MUTED, false));
        layout.addView(input);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("Edit speaker name")
                .setView(layout).setNeutralButton("Cancel", null)
                .setPositiveButton("Just this instance", (d, w) -> saveSpeaker(clip, target, input.getText().toString(), false));
        if (!target.speaker.equals("Speaker unclear")) {
            dialog.setNegativeButton("All instances", (d, w) -> saveSpeaker(clip, target, input.getText().toString(), true));
        }
        dialog.show();
    }

    private void saveSpeaker(Clip clip, SpeakerNames.Turn target, String value, boolean all) {
        job("Saving speaker name…", false, () -> {
            SpeakerNames names = loadNames(clip, read(clip.transcript()));
            SpeakerNames.Turn current = null;
            for (SpeakerNames.Turn turn : names.turns()) if (turn.key().equals(target.key())) current = turn;
            if (current == null || !current.speech.equals(target.speech)) {
                throw new IOException("The transcript changed. Choose the speaker turn again.");
            }
            names.rename(current, value, all);
            write(clip.speakers(), names.json());
            return () -> setTask(all ? "Speaker name updated throughout the recording." : "Speaker name updated for this turn.");
        });
    }

    private String notesText(Clip clip) {
        String transcript = read(clip.transcript());
        SpeakerNames names = loadNames(clip, transcript);
        String fingerprint = TemplateResults.fingerprint(transcript);
        StringBuilder notes = new StringBuilder(clip.title).append("\n\nTranscript\n\n")
                .append(names.renderTranscript(transcript));
        if (clip.summary().isFile()) notes.append("\n\nAI summary\n\n").append(names.renderSummary(read(clip.summary())));
        else if (clip.legacySummary().isFile()) notes.append("\n\nExtracted notes\n\n")
                .append(names.renderSummary(read(clip.legacySummary())));
        for (TemplateResults.Entry entry : TemplateResults.read(read(clip.results()))) {
            boolean current = fingerprint.equals(entry.fingerprint);
            notes.append("\n\n").append(entry.title);
            if (!entry.generated) notes.append(" (extracted notes)");
            if (!current) notes.append(" (earlier transcript)");
            notes.append("\n\n").append(current ? names.renderSummary(entry.body) : entry.body);
        }
        return notes.toString();
    }

    private void shareText(Clip clip) {
        String notes = notesText(clip);
        if (notes.length() > 350_000) {
            setTask("This text is too large for Android's share sheet. Use Export notes for the complete text.");
            return;
        }
        Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, clip.title).putExtra(Intent.EXTRA_TEXT, notes);
        startActivity(Intent.createChooser(share, "Share recording notes"));
    }

    private void pickAudio() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/mp4", "video/webm", "application/ogg", "application/octet-stream"})
                .addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(picker, IMPORT);
    }

    private File rawRecovery() { return new File(getFilesDir(), "last-undecoded.bin"); }

    private void exportRaw() {
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "chime-raw-recording.bin"), RAW);
    }

    private void export(Clip clip, int mode) {
        exportClip = clip;
        String name = clip.title.replace('/', '_').replace((char) 92, '_');
        String extension = mode == AUDIO ? "." + clip.extension : ".txt";
        if (!name.toLowerCase(Locale.ROOT).endsWith(extension)) name += extension;
        String mime = mode == NOTES ? "text/plain" : "application/octet-stream";
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(mime)
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, name), mode);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (request == TEMPLATE_IMPORT) {
            job("Reading template pack…", true, () -> {
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    List<TemplateLibrary.Template> pack = TemplateLibrary.parse(TemplateLibrary.read(input));
                    return () -> confirmImport(pack);
                }
            });
        } else if (request == TEMPLATE_EXPORT && templateExport != null) {
            String pack = templateExport;
            templateExport = null;
            job("Saving template pack…", true, () -> {
                try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) throw new IOException("Template pack destination could not be opened.");
                    output.write(pack.getBytes(StandardCharsets.UTF_8));
                }
                return () -> setTask("Template pack saved. You can share this JSON file.");
            });
        } else if (request == IMPORT) {
            job("Importing audio…", true, () -> {
                File raw = File.createTempFile("import-", ".part", getCacheDir());
                try {
                    try (InputStream source = getContentResolver().openInputStream(uri);
                         FileOutputStream target = new FileOutputStream(raw)) {
                        if (source == null) throw new IOException("The selected file could not be opened.");
                        copy(source, target);
                    }
                    Clip saved = save(displayName(uri), raw, null);
                    return () -> open(saved);
                } finally {
                    raw.delete();
                }
            });
        } else if (request == RAW) {
            job("Exporting raw audio…", true, () -> {
                try (InputStream input = new FileInputStream(rawRecovery());
                     OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) throw new IOException("The export destination could not be opened.");
                    copy(input, output);
                }
                return () -> setTask("Raw download exported.");
            });
        } else if ((request == AUDIO || request == NOTES) && exportClip != null) {
            Clip clip = exportClip;
            exportClip = null;
            job("Exporting…", true, () -> {
                try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) throw new IOException("The export destination could not be opened.");
                    if (request == AUDIO) {
                        try (InputStream input = new FileInputStream(clip.audio())) { copy(input, output); }
                    } else {
                        output.write(notesText(clip).getBytes(StandardCharsets.UTF_8));
                    }
                }
                return () -> setTask("Export saved.");
            });
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
        }
        return "Imported recording";
    }

    private Clip save(String title, File raw, RecorderProtocol profile) throws Exception {
        return save(title, title, raw, profile);
    }

    private Clip save(String title, String originalName, File raw, RecorderProtocol profile) throws Exception {
        if (raw.length() == 0) throw new IOException("The audio file is empty.");
        String extension = AudioFiles.detect(raw);
        boolean wrap = extension == null && ChimeOpus.hasHeader(raw);
        if (!wrap && profile == RecorderProtocol.NOTE && extension == null) {
            throw new IOException("This recorder audio format is outside the Community build. " +
                    "Export a standard audio file with the manufacturer app and import it here.");
        }
        if (wrap) extension = "ogg";
        if (extension == null) extension = AudioFiles.importedFormat(originalName);
        if (extension == null) throw new IOException("This recording uses an unsupported audio format.");
        String id = UUID.randomUUID().toString();
        File stage = new File(library, "." + id);
        if (!stage.mkdir()) throw new IOException("Could not create a library entry.");
        Clip clip = new Clip(stage, title, extension, originalName);
        try {
            if (wrap) ChimeOpus.wrap(raw, clip.audio());
            else {
                try (InputStream input = new FileInputStream(raw); OutputStream output = new FileOutputStream(clip.audio())) {
                    copy(input, output);
                }
            }
            saveTitle(clip, title);
            File destination = new File(library, id);
            if (!stage.renameTo(destination)) throw new IOException("Could not save the recording to your library.");
            return new Clip(destination, title, extension, originalName);
        } finally {
            File[] leftovers = stage.listFiles();
            if (leftovers != null) for (File leftover : leftovers) leftover.delete();
            if (stage.exists()) stage.delete();
        }
    }

    private static void saveTitle(Clip clip, String title) throws Exception {
        write(clip.file("recording.json"), new JSONObject().put("title", title)
                .put("extension", clip.extension).put("originalName", clip.originalName).toString());
    }

    private List<Clip> listClips() {
        List<Clip> clips = new ArrayList<>();
        File[] folders = library.listFiles(file -> file.isDirectory() && !file.getName().startsWith("."));
        if (folders == null) return clips;
        for (File folder : folders) {
            try {
                JSONObject metadata = new JSONObject(read(new File(folder, "recording.json")));
                Clip clip = new Clip(folder, metadata.getString("title"), metadata.getString("extension"), metadata.optString("originalName", metadata.getString("title")));
                if (clip.audio().isFile()) clips.add(clip);
            } catch (Exception ignored) { }
        }
        clips.sort(Comparator.comparingLong((Clip clip) -> clip.audio().lastModified()).reversed());
        return clips;
    }

    private void rename(Clip clip) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(clip.title);
        new AlertDialog.Builder(this).setTitle("Rename recording").setView(input)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", (dialog, which) -> {
                    String title = input.getText().toString().trim();
                    if (title.isEmpty()) return;
                    job("Renaming…", false, () -> {
                        saveTitle(clip, title);
                        return () -> open(new Clip(clip.folder, title, clip.extension, clip.originalName));
                    });
                }).show();
    }

    private void settings() {
        String[] engines = {"This phone · offline Whisper and AI summaries",
                "Windows · Whisper through USB debugging, AI summaries on phone",
                "OpenAI · cloud transcription and AI summaries"};
        new AlertDialog.Builder(this).setTitle("Processing engine")
                .setSingleChoiceItems(engines, engine.ordinal(), (dialog, choice) -> {
                    dialog.dismiss();
                    if (choice == Engine.OPENAI.ordinal()) configureKey();
                    else {
                        engine = Engine.values()[choice];
                        apiKey = "";
                        setTask(engine == Engine.PHONE ? "On-phone processing selected." : "Windows engine selected.");
                    }
                }).setNegativeButton("Close", null).show();
    }
    private void configureKey() {
        EditText input = new EditText(this);
        input.setHint("OpenAI API key");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSaveEnabled(false);
        LinearLayout layout = column();
        layout.setPadding(dp(20), dp(4), dp(20), dp(4));
        layout.addView(text("Audio and transcripts are sent to OpenAI when you process them. API charges may apply. The key stays in memory for this app session.", 15, MUTED, false));
        layout.addView(input);
        new AlertDialog.Builder(this).setTitle("Use OpenAI").setView(layout)
                .setNegativeButton("Cancel", null).setPositiveButton("Use key", (dialog, which) -> {
                    String supplied = input.getText().toString().trim();
                    if (!supplied.isEmpty()) {
                        apiKey = supplied;
                        engine = Engine.OPENAI;
                        setTask("OpenAI engine selected for this session.");
                    }
                }).show();
    }

    private void speakerOptions(Clip clip) {
        String[] counts = {"Detect automatically", "1 speaker", "2 speakers", "3 speakers",
                "4 speakers", "5 speakers", "6 speakers", "7 speakers", "8 speakers"};
        new AlertDialog.Builder(this).setTitle("Speaker count · processed on this phone")
                .setItems(counts, (dialog, count) -> transcribe(clip, count))
                .setNegativeButton("Cancel", null).show();
    }

    private File templateFile() { return new File(getFilesDir(), "imported-templates.json"); }

    private void templates(Clip clip) {
        openCategories(clip);
    }

    private void openCategories(Clip clip) {
        Map<String, List<TemplateLibrary.Template>> library = new LinkedHashMap<>();
        for (TemplateLibrary.Template template : starter) {
            library.computeIfAbsent(template.category, ignored -> new ArrayList<>()).add(template);
        }
        if (!imported.isEmpty()) library.put("My templates", new ArrayList<>(imported));
        List<String> groups = new ArrayList<>(library.keySet());
        groups.add("Import or share templates");
        new AlertDialog.Builder(this).setTitle("Summary templates")
                .setItems(groups.toArray(new String[0]), (dialog, choice) -> {
                    String group = groups.get(choice);
                    if (library.containsKey(group)) {
                        chooseTemplate(group, library.get(group), template -> describeTemplate(template, clip));
                    } else manageTemplates();
                }).setNegativeButton("Close", null).show();
    }

    private void chooseTemplate(String title, List<TemplateLibrary.Template> templates,
                                java.util.function.Consumer<TemplateLibrary.Template> selected) {
        String[] labels = new String[templates.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = templates.get(i).name;
        new AlertDialog.Builder(this).setTitle(title).setItems(labels,
                (dialog, choice) -> selected.accept(templates.get(choice))).setNegativeButton("Close", null).show();
    }

    private void describeTemplate(TemplateLibrary.Template template, Clip clip) {
        StringBuilder description = new StringBuilder(template.description);
        if (!template.author.isEmpty()) description.append("\nBy ").append(template.author);
        for (TemplateLibrary.Section section : template.sections) description.append("\n• ").append(section.title);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(template.name)
                .setMessage(description.toString()).setNeutralButton("Save a copy", (d, w) -> copyTemplate(template));
        if (clip == null) {
            dialog.setPositiveButton("Export JSON", (d, w) -> exportTemplates(Collections.singletonList(template)));
        } else {
            dialog.setPositiveButton("Use template", (d, w) -> generateSummary(clip, template));
        }
        dialog.setNegativeButton("Back", (d, w) -> openCategories(clip)).show();
    }

    private void manageTemplates() {
        String[] options = {"Browse templates", "Import JSON file", "Import from public link",
                "Export starter pack", "Export my templates", "Remove an imported template"};
        new AlertDialog.Builder(this).setTitle("Template library").setItems(options, (dialog, option) -> {
            switch (option) {
                case 0: openCategories(null); break;
                case 1:
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                            .addCategory(Intent.CATEGORY_OPENABLE), TEMPLATE_IMPORT);
                    break;
                case 2: importLink(); break;
                case 3: exportTemplates(starter); break;
                case 4: exportTemplates(imported); break;
                case 5:
                    if (imported.isEmpty()) setTask("Your template library has no imported templates.");
                    else chooseTemplate("Remove template", imported, this::removeTemplate);
                    break;
                default: break;
            }
        }).setNegativeButton("Close", null).show();
    }

    private void importLink() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("https://…/templates.json");
        new AlertDialog.Builder(this).setTitle("Import a public template pack").setView(input)
                .setNegativeButton("Cancel", null).setPositiveButton("Preview", (dialog, button) -> {
                    String address = input.getText().toString().trim();
                    job("Loading public template pack…", false, () -> {
                        List<TemplateLibrary.Template> pack = TemplateLibrary.parse(TemplateLibrary.publicPack(address));
                        return () -> confirmImport(pack);
                    });
                }).show();
    }

    private void confirmImport(List<TemplateLibrary.Template> pack) {
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < Math.min(pack.size(), 12); i++) {
            TemplateLibrary.Template template = pack.get(i);
            names.append("• ").append(template.name);
            if (!template.author.isEmpty()) names.append(" · ").append(template.author);
            names.append('\n');
        }
        if (pack.size() > 12) names.append("… and ").append(pack.size() - 12).append(" more");
        new AlertDialog.Builder(this).setTitle("Import " + pack.size() + " templates?")
                .setMessage(names.toString()).setNegativeButton("Cancel", null)
                .setPositiveButton("Import", (dialog, button) -> addTemplates(pack)).show();
    }

    private void addTemplates(List<TemplateLibrary.Template> pack) {
        try {
            List<TemplateLibrary.Template> collection = new ArrayList<>(imported);
            Set<String> seen = new HashSet<>();
            for (TemplateLibrary.Template template : collection) seen.add(template.json().toString());
            for (TemplateLibrary.Template template : pack) {
                if (seen.add(template.json().toString())) collection.add(template);
            }
            int added = collection.size() - imported.size();
            if (added == 0) {
                setTask("These templates are already in your collection.");
                return;
            }
            saveTemplates(collection);
            setTask(added == 1 ? "Template added to My templates." : added + " templates added to My templates.");
        } catch (Exception failure) { setTask(message(failure)); }
    }

    private void copyTemplate(TemplateLibrary.Template template) {
        LinearLayout form = column();
        form.setPadding(dp(20), 0, dp(20), 0);
        EditText title = new EditText(this);
        title.setSingleLine(true);
        title.setText(template.name + " (copy)");
        title.setHint("Template name");
        EditText prompt = new EditText(this);
        prompt.setText(template.prompt);
        prompt.setHint("Optional instructions for OpenAI");
        form.addView(title);
        form.addView(prompt);
        new AlertDialog.Builder(this).setTitle("Save a template copy").setView(form)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", (dialog, button) -> {
                    String name = title.getText().toString().trim();
                    String instructions = prompt.getText().toString().trim();
                    TemplateLibrary.Template copy = new TemplateLibrary.Template(name, template.category,
                            template.description, "", instructions, template.sections);
                    try {
                        addTemplates(TemplateLibrary.parse(TemplateLibrary.serialize(Collections.singletonList(copy))));
                    } catch (Exception failure) { setTask(message(failure)); }
                }).show();
    }

    private void removeTemplate(TemplateLibrary.Template template) {
        new AlertDialog.Builder(this).setTitle("Remove " + template.name + "?")
                .setNegativeButton("Cancel", null).setPositiveButton("Remove", (dialog, button) -> {
                    List<TemplateLibrary.Template> remaining = new ArrayList<>(imported);
                    remaining.remove(template);
                    try {
                        saveTemplates(remaining);
                        setTask("Template removed.");
                    } catch (Exception failure) { setTask(message(failure)); }
                }).show();
    }

    private void saveTemplates(List<TemplateLibrary.Template> collection) throws Exception {
        write(templateFile(), collection.isEmpty() ? "" : TemplateLibrary.serialize(collection));
        imported.clear();
        imported.addAll(collection);
    }

    private void exportTemplates(List<TemplateLibrary.Template> templates) {
        if (templates.isEmpty()) {
            setTask("There are no templates to export.");
            return;
        }
        try {
            templateExport = TemplateLibrary.serialize(templates);
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_TITLE, "note-sync-templates.json"), TEMPLATE_EXPORT);
        } catch (Exception failure) { setTask(message(failure)); }
    }

    private void showAnalysis(LinearLayout card, Clip clip, AnalysisKind kind) {
        if (analysisKind != kind || !clip.folder.equals(analysisClip)) return;
        analysisView = new InlineProgress(card);
        analysisView.show(analysisText, analysisPercent, analysisActive);
    }

    private boolean beginAnalysis(Clip clip, AnalysisKind kind, String label) {
        if (jobs > 0) {
            setTask("Wait for the current operation to finish.");
            return false;
        }
        analysisClip = clip.folder;
        analysisKind = kind;
        analysisActive = true;
        analysisText = label;
        analysisPercent = -1;
        setTask("");
        draw();
        return true;
    }

    private void analysisStatus(String label, int percent) {
        ui.post(() -> { if (!closed) updateAnalysis(label, percent); });
    }

    private String summarize(Clip clip, String canonical, TemplateLibrary.Template template,
                             boolean cloud, ProcessingClient client) throws Exception {
        String speakerAware = loadNames(clip, canonical).renderTranscript(canonical);
        String format = template == null ? null : template.instructions();
        return cloud ? client.summarize(speakerAware, format)
                : PhoneSummary.generate(this, speakerAware, format, status -> analysisStatus(status, -1));
    }

    private void generateSummary(Clip clip, TemplateLibrary.Template template) {
        boolean cloud = engine == Engine.OPENAI;
        String key = cloud ? apiKey : "";
        if (!cloud && !SummaryModel.supported(this)) {
            setTask("On-phone AI summaries require a 64-bit ARM phone. You can select OpenAI in Processing.");
            return;
        }
        if (!cloud && !SummaryModel.ready(this)) {
            new AlertDialog.Builder(this).setTitle("Set up on-phone AI summaries")
                    .setMessage("Download the 1.12 GB AI model once. It will summarize on this phone after setup. This download does not send any recordings or transcripts.")
                    .setNegativeButton("Later", null)
                    .setPositiveButton("Download and summarize",
                            (dialog, button) -> startSummary(clip, template, false, "", true)).show();
        } else startSummary(clip, template, cloud, key, false);
    }

    private void startSummary(Clip clip, TemplateLibrary.Template template, boolean cloud, String key, boolean install) {
        String status = install ? "Downloading the AI summary model…" : cloud ? "Summarizing with OpenAI…"
                : "Preparing the on-phone AI model…";
        if (!beginAnalysis(clip, template == null ? AnalysisKind.SUMMARY : AnalysisKind.TEMPLATE, status)) return;
        job("", false, false, this::finishAnalysis, () -> {
            if (install) {
                SummaryModel.download(this, percent -> analysisStatus(percent < 0 ? "Verifying the AI model…"
                        : "Downloading the AI summary model…", percent));
            }
            String transcript = read(clip.transcript());
            if (transcript.trim().isEmpty()) throw new IOException("Transcribe the recording before summarizing it.");
            String summary = summarize(clip, transcript, template, cloud, new ProcessingClient(key));
            if (summary.trim().isEmpty()) throw new IOException("The AI model returned an empty summary.");
            if (template == null) {
                write(clip.summary(), summary);
                return () -> showSummary(clip, false, "AI summary saved.");
            }
            write(clip.results(), TemplateResults.append(read(clip.results()), template.name, summary, transcript));
            return () -> showSummary(clip, true, template.name + " saved in Template results.");
        });
    }

    private void showSummary(Clip clip, boolean fromTemplate, String message) {
        if (page == Page.DETAIL && selected != null && selected.folder.equals(clip.folder)) {
            if (fromTemplate) {
                shownTemplate = -1;
                revealTemplate = true;
            } else revealStandard = true;
        }
        finishAnalysis(message);
    }

    private void transcribe(Clip clip, int speakers) {
        Engine selectedEngine = speakers >= 0 ? Engine.PHONE : engine;
        boolean cloud = selectedEngine == Engine.OPENAI;
        String key = cloud ? apiKey : "";
        String location = cloud ? " with OpenAI" : selectedEngine == Engine.WINDOWS ? " on Windows" : " on this phone";
        if (!beginAnalysis(clip, AnalysisKind.TRANSCRIPT, (speakers >= 0 ? "Finding speakers" : "Transcribing") + location + "…")) return;
        job("", false, false, this::finishAnalysis, () -> {
            ProcessingClient client = new ProcessingClient(key);
            try {
                String transcript;
                if (speakers >= 0) {
                    transcript = PhoneSpeakers.transcribe(getAssets(), clip.audio(), speakers, status -> analysisStatus(status, -1));
                } else if (selectedEngine == Engine.PHONE) {
                    transcript = PhoneWhisper.transcribe(getAssets(), clip.audio(),
                            percent -> { if (percent >= 0) analysisStatus("Transcribing on this phone…", percent); });
                } else {
                    transcript = client.transcribe(clip.audio(), clip.extension);
                }
                if (transcript.trim().isEmpty()) throw new IOException(speakers >= 0
                        ? "No speaker turns were transcribed. Try regular transcription." : "No speech was detected.");
                if (!transcript.equals(read(clip.transcript()))) {
                    for (File old : new File[]{clip.summary(), clip.legacySummary()}) {
                        if (old.isFile() && !old.delete()) throw new IOException("Could not clear the previous summary.");
                    }
                }
                write(clip.transcript(), transcript);
                if (clip.summary().isFile()) return () -> finishAnalysis("Transcript saved.");
                if (!cloud && (!SummaryModel.supported(this) || !SummaryModel.ready(this))) {
                    return () -> finishAnalysis("Transcript saved. Generate an AI summary when you're ready.");
                }
                analysisStatus("Transcript saved. Writing the AI summary…", -1);
                try {
                    String summary = summarize(clip, transcript, null, cloud, client);
                    if (summary.trim().isEmpty()) return () -> finishAnalysis("Transcript saved. The AI summary was empty.");
                    write(clip.summary(), summary);
                    return () -> finishAnalysis("Transcript and AI summary saved.");
                } catch (Exception failure) {
                    return () -> finishAnalysis("Transcript saved. AI summary failed. " + message(failure));
                }
            } catch (java.net.ConnectException failure) {
                if (selectedEngine == Engine.WINDOWS) throw new IOException(
                        "Windows engine is unreachable. Start it with the phone connected through USB debugging.", failure);
                throw failure;
            } catch (java.net.SocketTimeoutException failure) {
                throw new IOException("Transcription timed out. Try again.", failure);
            }
        });
    }

    private interface Operation { Runnable run() throws Exception; }

    private void updateAnalysis(String label, int percent) {
        analysisText = label;
        analysisPercent = percent;
        if (analysisView != null) analysisView.show(label, percent, analysisActive);
    }

    private void finishAnalysis(String label) {
        analysisActive = false;
        updateAnalysis(label, -1);
    }

    private final class InlineProgress {
        private final LinearLayout panel;
        private final TextView label;
        private final ProgressBar bar;

        InlineProgress(LinearLayout parent) {
            panel = column();
            panel.setPadding(dp(12), dp(8), dp(12), dp(10));
            panel.setBackground(background(PALE, 12));
            label = text("", 15, INK, true);
            label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            bar = new ProgressBar(MainActivity.this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setProgressTintList(ColorStateList.valueOf(GREEN));
            bar.setIndeterminateTintList(ColorStateList.valueOf(GREEN));
            panel.addView(label);
            panel.addView(bar, new LinearLayout.LayoutParams(-1, dp(9)));
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
            layout.setMargins(0, dp(8), 0, dp(8));
            parent.addView(panel, layout);
        }

        void show(String description, int percent, boolean active) {
            panel.setVisibility(description.isEmpty() ? View.GONE : View.VISIBLE);
            String caption = active && percent >= 0 ? description + "  " + percent + "%" : description;
            if (!caption.contentEquals(label.getText())) label.setText(caption);
            bar.setVisibility(active ? View.VISIBLE : View.GONE);
            bar.setIndeterminate(percent < 0);
            if (percent >= 0) bar.setProgress(percent);
        }
    }

    private void job(String label, boolean queue, Operation operation) {
        job(label, queue, true, this::setTask, operation);
    }

    private void job(String label, boolean queue, boolean header, java.util.function.Consumer<String> onError,
                     Operation operation) {
        if (jobs > 0 && !queue) {
            setTask("Wait for the current operation to finish.");
            return;
        }
        jobs++;
        updateScreenAwake();
        worker.execute(() -> {
            if (header) ui.post(() -> { if (!closed) setTask(label); });
            try {
                Runnable result = operation.run();
                ui.post(() -> {
                    jobs--;
                    if (!closed) updateScreenAwake();
                    if (closed) return;
                    if (header) setTask("");
                    result.run();
                    draw();
                });
            } catch (Exception | LinkageError failure) {
                ui.post(() -> {
                    jobs--;
                    if (!closed) updateScreenAwake();
                    if (!closed) {
                        onError.accept(message(failure));
                        draw();
                    }
                });
            }
        });
    }

    private static String message(Throwable failure) {
        String detail = failure.getMessage();
        return detail == null || detail.isEmpty() ? failure.getClass().getSimpleName() : detail;
    }

    private void updateScreenAwake() {
        if (connected || jobs > 0) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void setTask(String value) {
        task = value;
        if (taskText != null) {
            taskText.setText(value);
            taskText.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void play(Clip clip) {
        if (player != null) {
            stopPlayer();
            return;
        }
        playFile(clip.audio());
    }

    private void playFile(File audio) {
        try {
            player = new MediaPlayer();
            player.setDataSource(audio.getAbsolutePath());
                        player.setOnCompletionListener(media -> {
                if (player == media) {
                    stopPlayer();
                    if (page == Page.RECORDER) draw();
                }
            });
            player.setOnErrorListener((media, what, extra) -> {
                if (player == media) {
                    stopPlayer();
                    setTask("Android could not play this audio file.");
                }
                return true;
            });
            player.setOnPreparedListener(media -> { if (player == media) media.start(); });
            player.prepareAsync();
            if (playButton != null && page == Page.DETAIL) playButton.setText("Stop audio");
        } catch (Exception failure) {
            stopPlayer();
            setTask("Playback failed. " + message(failure));
        }
    }

    private void stopPlayer() {
        playingPreview = "";
        if (player != null) {
            player.release();
            player = null;
        }
        if (playButton != null) playButton.setText("Play audio");
    }

    @Override protected void onDestroy() {
        closed = true;
        endScan();
        recorder.close();
        stopPlayer();
        if (previewFile != null) previewFile.delete();
        worker.shutdown();
        super.onDestroy();
    }

    private static void write(File target, String value) throws IOException {
        AtomicFile file = new AtomicFile(target);
        FileOutputStream output = file.startWrite();
        try {
            output.write(value.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
        } catch (IOException failure) {
            file.failWrite(output);
            throw failure;
        }
    }

    private static String read(File file) {
        try {
            return new String(new AtomicFile(file).readFully(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            return "";
        }
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] bytes = new byte[65536];
        int count;
        while ((count = input.read(bytes)) != -1) output.write(bytes, 0, count);
    }

    private String size(long count) { return android.text.format.Formatter.formatShortFileSize(this, count); }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(view);
        return view;
    }

    private LinearLayout card() {
        LinearLayout view = column();
        view.setBackground(background(WHITE, 18));
        view.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.setMargins(0, dp(12), 0, 0);
        body.addView(view, layout);
        return view;
    }

    private TextView text(String label, int size, int color, boolean strong) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setTypeface(Typeface.create(strong ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        view.setPadding(0, dp(3), 0, dp(3));
        return view;
    }

    private TextView selectable(String label) {
        TextView view = text(label, 16, INK, false);
        view.setTextIsSelectable(true);
        view.setLineSpacing(dp(3), 1);
        return view;
    }

    private Button button(LinearLayout parent, String label, boolean primary, Runnable action, boolean weighted) {
        Button view = new Button(this);
        view.setAllCaps(false);
        view.setText(label);
        view.setTextSize(14);
        view.setTextColor(primary ? WHITE : GREEN);
        view.setMinHeight(dp(48));
        view.setPadding(dp(12), dp(5), dp(12), dp(5));
        view.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x33175a46),
                background(primary ? GREEN : PALE, 12), null));
        boolean horizontal = parent.getOrientation() == LinearLayout.HORIZONTAL;
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(weighted ? 0 : horizontal ? -2 : -1,
                -2, weighted ? 1 : 0);
        layout.setMargins(horizontal ? dp(3) : 0, dp(5), horizontal ? dp(3) : 0, dp(5));
        parent.addView(view, layout);
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}

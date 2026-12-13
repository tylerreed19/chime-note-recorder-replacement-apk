# Chime Note Recorder Replacement APK

**Note Sync Community** is a free Android app that turns recordings into transcripts with optional speaker labels and AI summaries. **You can import your own audio without owning a Chime Note.** It also replaces the stock CHIME voice recorder app when it gets stuck on “Transcoding.”

## Install and import your own audio

1. Open [GitHub Releases](../../releases) and download **NoteSync-Community.apk**. GitHub lists the v0.4.0 APK at **236 MB**. It includes the models for offline transcription and speaker labeling.
2. Install the APK on an ARM Android phone. In the app, open **Library → Import audio** and select a recording. Common formats include **MP3, M4A, WAV, FLAC, and Ogg/Opus**, subject to Android codec support.
3. Open the recording to play it, then tap **Transcribe** or **Transcribe with speaker labels**. You can rename a speaker for one turn or throughout the recording.
4. Tap **Generate AI summary** for a plain-language recap or **Apply a template** for a specific format. Completed templates appear below the standard summary under **Template results**.
5. Tap **Share text** to send plain text through Android’s share menu, or export audio and notes to files.

The app includes **22 templates**, including Meeting Minutes, Detailed Summary, and Phone Call Recap. You can also import and export template packs as JSON.

## Models and what works offline

| Feature | Model and offline use |
| --- | --- |
| Transcription | The APK bundles multilingual [Whisper Base](https://github.com/openai/whisper#available-models-and-languages) and Silero voice activity detection. It detects the spoken language automatically and transcribes offline after installation. |
| Speaker labels | Bundled pyannote segmentation and NVIDIA TitaNet-S identify speaker turns offline. You can supply a speaker count and rename labels for one turn or throughout the recording. |
| AI summaries and templates | [Qwen2.5-1.5B-Instruct](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF), quantized to 4-bit Q4_K_M, runs locally through llama.cpp on a 64-bit ARM Android phone. The first on-device summary requires a one-time **1.12 GB** model download. After setup, standard summaries and template results work offline. |

The summary model is multilingual. This release uses English summary prompts and has no summary-language selector. The default **This phone** mode processes recordings and transcripts on the phone. Optional OpenAI cloud processing requires internet access and your own API key.

## Connect a Chime Note recorder

**Hardware tested** — Chime Note X 64 GB voice recorder, model **OBSL1** (FCC ID **2BFHH-OBSL1**). [Recorder manual](https://manuals.plus/chime/note-x-smart-ai-powered-recorder-and-live-translator-manual)

**Stock recorder app** — [CHIME on Google Play](https://play.google.com/store/apps/details?id=com.qiaimunote.record), package `com.qiaimunote.record`.

Close the stock CHIME app, wake the recorder, and scan from **Recorder**. Browse the files over Bluetooth, preview up to 15 seconds, or download the full recording to the library. Bluetooth transfer and preview were tested on one OBSL1 recorder. Firmware and hardware variants may behave differently. A display name you set in Note Sync applies to its own list. This project is independent of the recorder manufacturer.

A Windows Whisper backend is also available as an optional transcription mode.

## Build on Windows

Install JDK 21, Python 3.10+, Android SDK Platform 35, Android Build Tools 36.0.0, and PowerShell 7. Set JAVA_HOME and ANDROID_HOME. From the source folder run:

~~~powershell
./prepare-dependencies.ps1
./build.ps1
~~~

The dependency script checks SHA-256 hashes against its manifest. The default build produces an unsigned APK in the dist directory. To sign it, pass a local Android keystore with the build script's -Keystore and -KeyAlias options. Keep the signing key private and reuse it for updates. The optional Windows backend requires ADB and a locally cached faster-whisper model. Third-party notices are included in the APK under assets/licenses.

When reporting a bug, include your Android version, the audio format or recorder model, and which step failed. A description is sufficient.

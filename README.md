# Note Sync Community

An independent Android companion for the Chime Note voice recorder. Transfer recordings over Bluetooth, play them in the phone library, and generate transcripts and notes. The recording stays in the app for the full workflow.

## Install and try it

1. In this repository's **Releases** section, open the latest Community preview and download **NoteSync-Community.apk** from its assets.
2. Install the APK on an ARM Android phone. Close the manufacturer's app and wake the recorder before scanning in **Recorder**.
3. Pick a short recording. Tap **Preview** to hear up to 15 seconds where supported, or download the recording to your library.
4. Open the recording and tap **Transcribe** or **Transcribe with speaker labels**. Speaker names can be changed for one turn or throughout the recording.
5. Tap **Generate AI summary** or **Apply a template**. On a 64-bit ARM phone, the first on-device summary needs a one-time 1.12 GB model download. After setup, transcription and AI summaries can run offline.
6. **Share text** opens Android's share sheet. Exporting audio or notes creates a file.

The app includes 22 starter templates such as Meeting Minutes, Detailed Summary and Phone Call Recap. Templates can be imported or exported as JSON. Imported packs carry template definitions only.

## Compatibility and processing

- This is a community preview. The standard Chime Note Bluetooth file-list and transfer path was verified against one recorder. Firmware and hardware variants may behave differently.
- The Community build handles the Chime-framed Opus format verified on that recorder and standard audio formats Android supports. An unsupported recorder format can still be imported after exporting it as standard audio from the manufacturer's app.
- Note Sync can save display names for synced recordings. The original recorder files keep their names.
- Recordings and transcripts stay on the phone by default. The **Processing** menu also offers optional OpenAI processing with your own API key and Windows-based Whisper transcription. The on-phone AI summary model is downloaded separately.
- This is an independent project with no affiliation with the recorder manufacturer.

## Build on Windows

Install JDK 21, Python 3.10 or later, Android SDK Platform 35, Android Build Tools 36.0.0, and PowerShell 7. Set JAVA_HOME and ANDROID_HOME to your JDK and Android SDK locations. Android Studio's SDK Manager can install the SDK components.

Run these commands from the repository directory.

~~~powershell
./prepare-dependencies.ps1
./build.ps1
~~~

The dependency script checks SHA-256 hashes against the pinned manifest. The default build produces an unsigned APK in the dist directory. To sign it, create a local Android keystore, then pass its path and alias using the build script's -Keystore and -KeyAlias options. Keep the signing key outside the repository. A release already signed with one key must continue to use that key for Android to accept in-place updates.

Platform Tools and Python faster-whisper are additionally needed for the optional Windows processing backend. Its start script requires ADB and a local cached Whisper model. The phone and OpenAI processing options work independently of that backend.

Third-party components include sherpa-onnx, Whisper, Silero VAD, pyannote segmentation, NVIDIA TitaNet-S, ONNX Runtime, Kotlin, llama.cpp, and the separately downloaded Qwen2.5 model. Their notices are available under assets/licenses inside the APK.

- [Android SDK Manager](https://developer.android.com/studio/intro/update#sdk-manager)
- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)
- [llama.cpp Android runtime](https://github.com/ggml-org/llama.cpp/releases/tag/b13171)
- [Qwen2.5 summary model](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF)

When reporting a bug, include the recorder model, Android version, and which step failed. A description is sufficient. Share sample audio only if you intend it to be public.


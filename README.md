# Chime Note Recorder Replacement APK

**Does the stock CHIME app get stuck on “Transcoding,” fail to transcribe, or leave you unable to use your recordings?** Note Sync Community gives your Chime Note voice recorder a replacement Android app for Bluetooth downloads, playback, offline transcription, editable speaker labels, and AI summaries.

- **Recorder tested:** Chime Note X 64 GB voice recorder, model **OBSL1**, FCC ID **2BFHH-OBSL1**. [Recorder manual](https://manuals.plus/chime/note-x-smart-ai-powered-recorder-and-live-translator-manual)
- **Stock recorder app:** [CHIME on Google Play](https://play.google.com/store/apps/details?id=com.qiaimunote.record), Android package **com.qiaimunote.record**.

## Install the Community preview

1. Open [GitHub Releases](../../releases) and download **NoteSync-Community.apk**.
2. Install it on an ARM Android phone. Close the stock CHIME app, wake the recorder, and scan from **Recorder**.
3. Preview or download a short recording to test your recorder. Choose **Transcribe** or **Transcribe with speaker labels**. You can rename a speaker for one turn or throughout the recording.
4. Choose **Generate AI summary** or **Apply a template**. The first on-device summary needs a one-time 1.12 GB model download on a 64-bit ARM phone. Processing can run offline after setup.
5. Use **Share text** for Android’s share sheet, or export audio and notes to files.

The app includes 22 templates, including Meeting Minutes, Detailed Summary, and Phone Call Recap. You can also import and export template packs as JSON.

## Compatibility

The Bluetooth transfer and 15-second preview were tested on one OBSL1 recorder. Firmware and hardware variants may behave differently. Note Sync can rename recordings in its own list. The original recorder files keep their names. Recordings and transcripts stay on the phone by default. OpenAI processing and a Windows Whisper transcription backend are optional. This is an independent project with no affiliation with the recorder manufacturer.

## Build on Windows

Install JDK 21, Python 3.10+, Android SDK Platform 35, Android Build Tools 36.0.0, and PowerShell 7. Set JAVA_HOME and ANDROID_HOME. From the source folder run:

~~~powershell
./prepare-dependencies.ps1
./build.ps1
~~~

The dependency script checks SHA-256 hashes against its manifest. The default build produces an unsigned APK in the dist directory. To sign it, pass a local Android keystore with the build script's -Keystore and -KeyAlias options. Keep the signing key private and reuse it for updates. The optional Windows backend requires ADB and a locally cached faster-whisper model. Third-party notices are included in the APK under assets/licenses.

When reporting a bug, include the recorder model, Android version, and which step failed. A description is sufficient.

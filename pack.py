"""Package Note Sync Community with the open speech and inference components."""
from pathlib import Path
import sys
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

base, dex_dir, work, source, output = map(Path, sys.argv[1:])
speech_assets = {
    "base-encoder.int8.onnx": work / "whisper/sherpa-onnx-whisper-base/base-encoder.int8.onnx",
    "base-decoder.int8.onnx": work / "whisper/sherpa-onnx-whisper-base/base-decoder.int8.onnx",
    "base-tokens.txt": work / "whisper/sherpa-onnx-whisper-base/base-tokens.txt",
    "silero_vad_v5.onnx": work / "silero_vad_v5.onnx",
    "pyannote-segmentation.onnx": work / "sherpa-onnx-pyannote-segmentation-3-0/model.onnx",
    "nemo_en_titanet_small.onnx": work / "nemo_en_titanet_small.onnx",
}
with ZipFile(base) as resources, ZipFile(
    work / "sherpa-onnx-2.0.4.aar"
) as speech, ZipFile(work / "kotlin-stdlib.jar") as kotlin, ZipFile(output, "w") as app:
    for entry in resources.infolist():
        app.writestr(entry, resources.read(entry))
    for dex in sorted(dex_dir.glob("classes*.dex")):
        app.write(dex, dex.name, compress_type=ZIP_DEFLATED)
    for abi in ("arm64-v8a", "armeabi-v7a"):
        for library in ("libsherpa-onnx-jni.so", "libonnxruntime.so"):
            app.writestr(f"lib/{abi}/{library}", speech.read(f"jni/{abi}/{library}"), compress_type=ZIP_STORED)
    llama = work / "llama-b13171-bin-android-arm64/llama-b13171"
    app.write(llama / "llama-completion", "lib/arm64-v8a/libnotesync-summary.so",
              compress_type=ZIP_DEFLATED, compresslevel=3)
    inference_libraries = [
        "libllama-completion-impl.so", "libllama-common.so", "libllama.so",
        "libggml.so", "libggml-base.so",
    ]
    inference_libraries += [item.name for item in sorted(llama.glob("libggml-cpu-android*.so"))]
    for name in inference_libraries:
        app.write(llama / name, f"lib/arm64-v8a/{name}", compress_type=ZIP_DEFLATED, compresslevel=3)
    app.write(work / "llama-license.txt", "assets/licenses/llama.cpp.txt")
    app.write(work / "qwen-license.txt", "assets/licenses/qwen2.5.txt")
    for name, path in speech_assets.items():
        app.write(path, f"assets/speech/{name}", compress_type=ZIP_DEFLATED, compresslevel=3)
    for name in ("sherpa", "whisper", "silero", "kotlin", "onnxruntime"):
        app.write(work / f"{name}-license.txt", f"assets/licenses/{name}.txt")
    app.write(work / "onnxruntime-notices.txt", "assets/licenses/onnxruntime-notices.txt")
    app.write(work / "sherpa-onnx-pyannote-segmentation-3-0/LICENSE", "assets/licenses/pyannote.txt")
    app.write(work / "nvidia-nemo-license.txt", "assets/licenses/nvidia-nemo-license.txt")
    app.write(work / "cc-by-4.0.txt", "assets/licenses/cc-by-4.0.txt")
    app.writestr("assets/licenses/nvidia-titanet-attribution.txt",
                 "NVIDIA TitaNet-S speaker embedding model, NVIDIA Corporation. "
                 "ONNX conversion distributed by the sherpa-onnx project.\n"
                 "https://catalog.ngc.nvidia.com/orgs/nvidia/teams/nemo/models/titanet_small\n"
                 "https://github.com/NVIDIA-NeMo/Speech/blob/main/LICENSE\n")
    app.write(source / "app/assets/starter-templates.json", "assets/starter-templates.json")
    for name in kotlin.namelist():
        if name.startswith("META-INF/") and ("LICENSE" in name or "NOTICE" in name):
            app.writestr(f"assets/licenses/kotlin-{Path(name).name}", kotlin.read(name))

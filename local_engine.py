"""Loopback-only companion for Note Sync's Windows processing option."""
import argparse
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from pathlib import Path
import re
import tempfile

from faster_whisper import WhisperModel

PORT = 8876
MAX_AUDIO = 512 * 1024 * 1024
MAX_TEXT = 8 * 1024 * 1024
SENTENCE_END = re.compile(r"(?<=[.!?。！？])\s+|[\r\n]+")
ACTION = re.compile(r"\b(?:need to|will|should|follow up|by (?:monday|tuesday|wednesday|thursday|friday)|action item)\b", re.I)
DECISION = re.compile(r"\b(?:decid(?:e|ed)|agre(?:e|ed)|approved|confirmed|settled)\b", re.I)


def summarize(text, template):
    """Quote selected parts of the transcript without generating new claims."""
    sentences = [
        phrase.strip() for phrase in SENTENCE_END.split(text.strip()) if phrase.strip()
    ]
    if not sentences:
        return ""
    if template.startswith("Meeting"):
        sections = [
            ("Meeting overview", sentences[:3]),
            ("Possible decisions", [line for line in sentences if DECISION.search(line)][:8]),
            ("Possible action items", [line for line in sentences if ACTION.search(line) and not line.endswith(("?", "？"))][:8]),
            ("Questions", [line for line in sentences if line.endswith(("?", "？"))][:8]),
        ]
    elif template.startswith("Interview"):
        sections = [
            ("Interview overview", sentences[:3]),
            ("Questions", [line for line in sentences if line.endswith(("?", "？"))][:8]),
            ("Selected quotes", evenly_spaced(sentences, 7)),
        ]
    elif template.startswith("Lecture"):
        sections = [
            ("Opening", sentences[:3]),
            ("Selected lecture excerpts", evenly_spaced(sentences, 10)),
            ("Questions from the recording", [line for line in sentences if line.endswith(("?", "？"))][:8]),
        ]
    else:
        sections = [("Key excerpts", evenly_spaced(sentences, 8))]
    return "\n\n".join(
        heading + "\n" + "\n".join("- " + line for line in lines)
        for heading, lines in sections if lines
    )


def evenly_spaced(sentences, maximum):
    if len(sentences) <= maximum:
        return sentences
    return [sentences[(len(sentences) - 1) * index // (maximum - 1)] for index in range(maximum)]


class Engine(HTTPServer):
    def __init__(self, port, model):
        super().__init__(("127.0.0.1", port), Handler)
        self.model_name = model
        self.model = None

    def transcribe(self, path):
        if self.model is None:
            print(f"Loading Whisper {self.model_name} from local cache", flush=True)
            self.model = WhisperModel(
                self.model_name, device="cpu", compute_type="int8", local_files_only=True
            )
        segments, _ = self.model.transcribe(str(path), vad_filter=True, beam_size=3)
        return "\n".join(segment.text.strip() for segment in segments)


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(45)

    def do_POST(self):
        # Reject requests from browser pages, including pages on the same PC.
        expected_hosts = {f"127.0.0.1:{self.server.server_port}"}
        if self.headers.get("Origin") or self.headers.get("Host") not in expected_hosts:
            self.respond(403, error="Only Note Sync loopback requests are accepted.")
            return
        if self.path == "/transcribe":
            limit, content_type = MAX_AUDIO, "application/octet-stream"
        elif self.path == "/summarize":
            limit, content_type = MAX_TEXT, "application/json"
        else:
            self.respond(404, error="Unknown processing route.")
            return
        if self.headers.get_content_type() != content_type:
            self.respond(415, error="Unsupported request format.")
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            self.respond(400, error="Invalid request size.")
            return
        if not 0 < length <= limit:
            self.respond(413, error="The request exceeds the Windows engine's size limit or is empty.")
            return
        try:
            if self.path == "/summarize":
                request = json.loads(self.read_body(length))
                text = summarize(request["text"], request["template"])
            else:
                with tempfile.TemporaryDirectory(prefix="notesync-") as folder:
                    path = Path(folder, "recording")
                    with path.open("wb") as audio:
                        remaining = length
                        while remaining:
                            chunk = self.read_body(min(remaining, 65536))
                            audio.write(chunk)
                            remaining -= len(chunk)
                    text = self.server.transcribe(path)
        except (ValueError, KeyError, TypeError, EOFError):
            self.respond(400, error="The Windows engine could not read that request.")
        except Exception as exc:
            print(f"Processing failed ({type(exc).__name__}): {exc}", flush=True)
            self.respond(422, error="Audio processing failed. Check the engine console and verify the Whisper model is cached.")
        else:
            self.respond(200, text=text)

    def read_body(self, length):
        body = self.rfile.read(length)
        if len(body) != length:
            raise EOFError
        return body

    def respond(self, status, **payload):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        try:
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", default="base", help="Cached faster-whisper model or local model directory")
    args = parser.parse_args()
    with Engine(PORT, args.model) as engine:
        print(f"Note Sync Windows engine listening on 127.0.0.1:{PORT}", flush=True)
        try:
            engine.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()


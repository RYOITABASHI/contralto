#!/usr/bin/env python3
"""Mock of Contralto's remote TTS API (docs/tts-server.md) for testing the app without the AI server.

Python standard library only. POST /v1/tts answers with a sine tone (length proportional to the text) as raw
s16le PCM in chunked transfer encoding, with the contract's headers; GET /v1/health answers 200.

    python server/tts-mock/tts_mock.py [--port 8092] [--bind 127.0.0.1] [--rate 44100]
        [--first-delay S]      wait S seconds before the first audio (headers are sent first)
        [--fail CODE]          answer every /v1/tts with this HTTP status (e.g. 503)
        [--reject-lang zh,..]  answer 422 for these languages (MioTTS has no Chinese)
        [--stall-after S]      stop sending (connection kept open) after S seconds of audio
        [--realtime]           pace the chunks at playback speed (default: as fast as possible)

Phone: `adb reverse tcp:8092 tcp:8092`, then set the TTS URL to http://127.0.0.1:8092.
"""
import argparse
import json
import math
import struct
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LANG_HZ = {"ja": 440.0, "en": 523.25, "zh": 659.25}


def tone(seconds, rate, hz):
    """s16le mono sine with 10 ms fades (no clicks)."""
    n = int(seconds * rate)
    fade = max(1, int(0.01 * rate))
    out = bytearray()
    for i in range(n):
        env = min(1.0, i / fade, (n - 1 - i) / fade)
        out += struct.pack("<h", int(12000 * env * math.sin(2 * math.pi * hz * i / rate)))
    return bytes(out)


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    args = None

    def log_message(self, fmt, *a):
        sys.stderr.write("[tts-mock] " + (fmt % a) + "\n")

    def _json(self, code, obj):
        body = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _chunk(self, data):
        self.wfile.write(b"%x\r\n" % len(data) + data + b"\r\n")
        self.wfile.flush()

    def do_GET(self):
        if self.path.rstrip("/") == "/v1/health":
            return self._json(200, {"status": "ok", "langs": ["ja", "en", "zh"], "voices": ["default"],
                                    "sample_rate": self.args.rate})
        self._json(404, {"error": "not found"})

    def do_POST(self):
        if self.path.rstrip("/") != "/v1/tts":
            return self._json(404, {"error": "not found"})
        a = self.args
        try:
            req = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))) or b"{}")
        except ValueError:
            return self._json(400, {"error": "bad json"})
        text, lang = str(req.get("text", "")), str(req.get("lang", "ja"))
        fmt = req.get("format", "pcm16")
        if not text.strip():
            return self._json(400, {"error": "empty text"})
        if fmt != "pcm16":
            return self._json(415, {"error": "format %s not supported" % fmt})
        if lang in a.reject_lang:
            return self._json(422, {"error": "lang %s not supported" % lang})
        if a.fail:
            return self._json(a.fail, {"error": "mock failure"})
        self.log_message("tts lang=%s voice=%s chars=%d", lang, req.get("voice"), len(text))

        seconds = min(20.0, 0.4 + 0.12 * len(text))
        pcm = tone(seconds, a.rate, LANG_HZ.get(lang, 440.0))
        self.send_response(200)
        self.send_header("Content-Type", "audio/pcm")
        self.send_header("X-Audio-Sample-Rate", str(a.rate))
        self.send_header("X-Audio-Channels", "1")
        self.send_header("X-Audio-Format", "s16le")
        self.send_header("Transfer-Encoding", "chunked")
        self.end_headers()
        self.wfile.flush()
        try:
            if a.first_delay:
                time.sleep(a.first_delay)
            step = int(a.rate * 0.1) * 2 + 1  # ~100 ms, odd on purpose: chunks split samples
            sent = 0
            for off in range(0, len(pcm), step):
                if a.stall_after is not None and sent >= a.stall_after * a.rate * 2:
                    self.log_message("stalling")
                    time.sleep(3600)
                part = pcm[off:off + step]
                self._chunk(part)
                sent += len(part)
                if a.realtime:
                    time.sleep(len(part) / 2 / a.rate)
            self.wfile.write(b"0\r\n\r\n")
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError):
            self.log_message("client went away")  # cancelled by the app (STOP / next reply)


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--port", type=int, default=8092)
    p.add_argument("--bind", default="127.0.0.1")
    p.add_argument("--rate", type=int, default=44100)
    p.add_argument("--first-delay", type=float, default=0.0)
    p.add_argument("--fail", type=int, default=0)
    p.add_argument("--reject-lang", type=lambda s: [x for x in s.split(",") if x], default=[])
    p.add_argument("--stall-after", type=float, default=None)
    p.add_argument("--realtime", action="store_true")
    Handler.args = p.parse_args(argv)
    srv = ThreadingHTTPServer((Handler.args.bind, Handler.args.port), Handler)
    srv.daemon_threads = True
    print("tts-mock on http://%s:%d" % (Handler.args.bind, Handler.args.port), flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()

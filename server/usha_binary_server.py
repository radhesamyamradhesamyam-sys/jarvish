"""
1Usha Multi-Threaded Companion Server (Python 3)

Accepts authenticated JSON POST tasks from the 1Usha Android app:
  - {"type": "VIDEO_EDIT", "payload": "input.mp4"}
  - {"type": "RUN_CODE", "payload": "status"}
  - {"type": "N8N_WORKFLOW", "payload": "https://n8n.example.com/webhook/..."}

Environment variables:
  USHA_SERVER_PORT         Port to bind (default: 8080)
  USHA_SERVER_HOST         Host to bind (default: 127.0.0.1; set 0.0.0.0 behind TLS/VPN)
  USHA_SERVER_TOKEN        Shared secret checked via X-1Usha-Token header (recommended)
  USHA_MEDIA_DIR           Base directory for VIDEO_EDIT files (default: ./media)
  USHA_ALLOWED_N8N_HOSTS   Comma-separated allowlist of permitted n8n webhook hostnames
"""

from __future__ import annotations

import hmac
import ipaddress
import json
import os
import socket
import subprocess
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MAX_BODY_BYTES = 64 * 1024
PORT = int(os.environ.get("USHA_SERVER_PORT", "8080"))
HOST = os.environ.get("USHA_SERVER_HOST", "127.0.0.1")
SERVER_TOKEN = os.environ.get("USHA_SERVER_TOKEN", "").strip()
MEDIA_DIR = os.path.realpath(os.environ.get("USHA_MEDIA_DIR", "./media"))
ALLOWED_N8N_HOSTS = {
    h.strip().lower()
    for h in os.environ.get("USHA_ALLOWED_N8N_HOSTS", "").split(",")
    if h.strip()
}

# Strict allowlist for safe read-only remote diagnostics (no shell interpretation)
ALLOWED_DIAGNOSTICS: dict[str, list[str]] = {
    "status": ["uname", "-a"],
    "uptime": ["uptime"],
    "date": ["date"],
    "disk": ["df", "-h", "."],
    "ffmpeg_version": ["ffmpeg", "-version"],
}


def resolve_safe_media_path(filename: str) -> str | None:
    os.makedirs(MEDIA_DIR, exist_ok=True)
    candidate = os.path.realpath(os.path.join(MEDIA_DIR, os.path.basename(filename or "input.mp4")))
    if not candidate.startswith(MEDIA_DIR + os.sep):
        return None
    return candidate


def is_safe_webhook_url(raw_url: str) -> bool:
    try:
        parsed = urllib.parse.urlparse(raw_url.strip())
    except ValueError:
        return False

    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        return False

    hostname = parsed.hostname.lower()
    if not ALLOWED_N8N_HOSTS or hostname not in ALLOWED_N8N_HOSTS:
        return False

    try:
        infos = socket.getaddrinfo(hostname, parsed.port or (443 if parsed.scheme == "https" else 80))
    except socket.gaierror:
        return False

    for info in infos:
        ip_str = info[4][0]
        ip_obj = ipaddress.ip_address(ip_str)
        if ip_obj.is_private or ip_obj.is_loopback or ip_obj.is_link_local or ip_obj.is_reserved:
            return False
    return True


class UshaBinaryServer(BaseHTTPRequestHandler):
    def log_message(self, format: str, *args: object) -> None:
        print(f"[1UshaServer] {self.address_string()} - {format % args}")

    def _is_authorized(self) -> bool:
        if not SERVER_TOKEN:
            return True
        provided = self.headers.get("X-1Usha-Token", "").strip()
        return hmac.compare_digest(provided, SERVER_TOKEN)

    def _respond(self, data: dict[str, object], status_code: int = 200) -> None:
        response = json.dumps(data).encode("utf-8")
        self.send_response(status_code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(response)))
        self.end_headers()
        self.wfile.write(response)

    def do_GET(self) -> None:
        if self.path == "/health":
            if not self._is_authorized():
                self._respond({"status": "UNAUTHORIZED", "reply": "Missing or invalid X-1Usha-Token header."}, 401)
                return
            self._respond({"status": "OK", "reply": "1Usha companion server is online."})
            return
        self._respond({"status": "NOT_FOUND", "reply": "Use GET /health or POST /."}, 404)

    def do_POST(self) -> None:
        if not self._is_authorized():
            self._respond({"status": "UNAUTHORIZED", "reply": "Missing or invalid X-1Usha-Token header."}, 401)
            return

        raw_length = self.headers.get("Content-Length", "0")
        try:
            length = int(raw_length)
        except ValueError:
            self._respond({"status": "ERROR", "reply": "Invalid Content-Length header."}, 400)
            return

        if length < 0 or length > MAX_BODY_BYTES:
            self._respond({"status": "ERROR", "reply": "Request body exceeds 64 KB limit."}, 413)
            return

        try:
            body = json.loads(self.rfile.read(length).decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            self._respond({"status": "ERROR", "reply": "Request body must be valid JSON."}, 400)
            return

        task_type = str(body.get("type", "")).strip().upper()
        payload = str(body.get("payload", "")).strip()

        # 1. VIDEO EDITING (FFmpeg Fast Cinematic Filter inside confined MEDIA_DIR)
        if task_type == "VIDEO_EDIT":
            input_path = resolve_safe_media_path(payload or "input.mp4")
            output_path = resolve_safe_media_path("output_cinema.mp4")
            if not input_path or not output_path or not os.path.isfile(input_path):
                self._respond(
                    {"status": "ERROR", "reply": "Input video file not found inside USHA_MEDIA_DIR."},
                    400,
                )
                return
            cmd = [
                "ffmpeg",
                "-y",
                "-i",
                input_path,
                "-vf",
                "eq=contrast=1.15:saturation=1.2",
                output_path,
            ]
            try:
                subprocess.Popen(cmd, shell=False)
            except FileNotFoundError:
                self._respond({"status": "ERROR", "reply": "ffmpeg is not installed on this server."}, 500)
                return
            self._respond(
                {
                    "status": "RUNNING",
                    "reply": "Sir, server par video editing shuru ho gayi hai. Aap mujhse baat jaari rakh sakte hain.",
                }
            )
            return

        # 2. SAFE DIAGNOSTICS (strict allowlist, no shell execution)
        if task_type == "RUN_CODE":
            key = payload.lower() or "status"
            cmd = ALLOWED_DIAGNOSTICS.get(key)
            if not cmd:
                allowed = ", ".join(sorted(ALLOWED_DIAGNOSTICS.keys()))
                self._respond(
                    {"status": "REJECTED", "reply": f"Allowed server commands: {allowed}."},
                    403,
                )
                return
            try:
                completed = subprocess.run(
                    cmd,
                    shell=False,
                    capture_output=True,
                    text=True,
                    timeout=5,
                    check=False,
                )
                output = (completed.stdout or completed.stderr).strip()[:200]
                self._respond({"status": "DONE", "reply": f"Server output: {output}"})
            except (FileNotFoundError, subprocess.TimeoutExpired) as exc:
                self._respond({"status": "ERROR", "reply": f"Command unavailable: {exc}"}, 500)
            return

        # 3. N8N WORKFLOW TRIGGER (HTTPS/HTTP allowlisted host, direct urllib POST)
        if task_type == "N8N_WORKFLOW":
            if not is_safe_webhook_url(payload):
                self._respond(
                    {
                        "status": "REJECTED",
                        "reply": "Webhook URL must be HTTPS/HTTP and listed in USHA_ALLOWED_N8N_HOSTS.",
                    },
                    403,
                )
                return
            req = urllib.request.Request(
                payload,
                data=b'{"source":"1usha"}',
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            try:
                with urllib.request.urlopen(req, timeout=6) as resp:
                    code = resp.status
                self._respond(
                    {
                        "status": "TRIGGERED",
                        "reply": f"Sir, n8n automation workflow chalu kar diya gaya hai (HTTP {code}).",
                    }
                )
            except urllib.error.URLError as exc:
                self._respond({"status": "ERROR", "reply": f"Webhook trigger failed: {exc.reason}"}, 502)
            return

        self._respond({"status": "OK", "reply": f"Server ne task receive kar liya hai: {payload}"})


if __name__ == "__main__":
    if not SERVER_TOKEN:
        print("[1UshaServer] WARNING: USHA_SERVER_TOKEN is empty. Set it before exposing over a network.")
    server = ThreadingHTTPServer((HOST, PORT), UshaBinaryServer)
    print(f"1Usha Multi-Threaded Server running on http://{HOST}:{PORT} ...")
    server.serve_forever()

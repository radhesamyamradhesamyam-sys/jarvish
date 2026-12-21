"""Windows PC companion worker for Jarvish (JarvishPcLink & JarvishMasterOrchestrator).

Run on your Windows PC:
    python server/windows_pc_worker.py

Optional environment variables:
    JARVISH_PROJECT_DIR  Path to your Android project (default: C:\\Projects\\Jarvish)
    JARVISH_PC_HOST      Bind address (default: 0.0.0.0)
    JARVISH_PC_PORT      Port to listen on (default: 9090)
    JARVISH_PC_TOKEN     Optional shared secret checked against X-1Usha-Token header
"""

import hmac
import json
import os
import subprocess
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOST = os.environ.get("JARVISH_PC_HOST", "0.0.0.0")
PORT = int(os.environ.get("JARVISH_PC_PORT", "9090"))
PROJECT_DIR = os.environ.get("JARVISH_PROJECT_DIR", r"C:\Projects\Jarvish")
AUTH_TOKEN = os.environ.get("JARVISH_PC_TOKEN", "").strip()
MAX_BODY_BYTES = 64 * 1024


class WindowsPCWorker(BaseHTTPRequestHandler):
    def _send_json(self, status_code: int, payload: dict) -> None:
        raw = json.dumps(payload).encode("utf-8")
        self.send_response(status_code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _is_authorized(self) -> bool:
        if not AUTH_TOKEN:
            return True
        provided = (self.headers.get("X-1Usha-Token") or "").strip()
        return hmac.compare_digest(provided, AUTH_TOKEN)

    def do_GET(self) -> None:
        if self.path.rstrip("/") == "/health":
            self._send_json(200, {"status": "ONLINE", "reply": "Windows PC worker ready hai Sir."})
            return
        self._send_json(404, {"reply": "Not found."})

    def do_POST(self) -> None:
        if not self._is_authorized():
            self._send_json(401, {"reply": "Unauthorized token, Sir."})
            return

        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            self._send_json(400, {"reply": "Invalid Content-Length."})
            return

        if length < 0 or length > MAX_BODY_BYTES:
            self._send_json(400, {"reply": "Request body size invalid."})
            return

        try:
            raw_body = self.rfile.read(length).decode("utf-8")
            data = json.loads(raw_body) if raw_body.strip() else {}
            if not isinstance(data, dict):
                raise ValueError("JSON object expected")
        except (UnicodeDecodeError, ValueError):
            self._send_json(400, {"reply": "Invalid JSON payload."})
            return

        cmd_text = str(data.get("raw") or data.get("command") or "").strip()
        cmd = cmd_text.lower()

        if cmd == "ping":
            reply = "Windows PC online hai Sir, command ke liye taiyar hoon."
        elif "build" in cmd or "apk" in cmd:
            gradlew_path = os.path.join(PROJECT_DIR, "gradlew.bat")
            if not os.path.isfile(gradlew_path):
                reply = f"Project path par gradlew.bat nahi mila: {PROJECT_DIR}"
            else:
                subprocess.Popen(
                    ["cmd", "/c", "gradlew.bat", "assembleDebug"],
                    cwd=PROJECT_DIR,
                    shell=False,
                )
                reply = "Ji Sir, Windows PC par APK build shuru kar diya gaya hai."
        elif "chrome" in cmd:
            subprocess.Popen(["cmd", "/c", "start", "", "chrome"], shell=False)
            reply = "Sir, Windows par Chrome khol diya hai."
        elif "code" in cmd or "studio" in cmd:
            subprocess.Popen(["cmd", "/c", "start", "", "code"], shell=False)
            reply = "Sir, Windows par code editor khol diya hai."
        else:
            reply = f"Windows PC online hai Sir. Command mila: {cmd_text}"

        self._send_json(200, {"reply": reply})


if __name__ == "__main__":
    print(f"Jarvish Windows PC Worker listening on http://{HOST}:{PORT}")
    print(f"Project dir: {PROJECT_DIR}")
    ThreadingHTTPServer((HOST, PORT), WindowsPCWorker).serve_forever()

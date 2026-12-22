import json
import logging
import os
import sqlite3
import threading
import time
import uuid
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
from typing import Any

from dotenv import load_dotenv
from fastapi import APIRouter, FastAPI, HTTPException
from google import genai
from google.genai import types
from pydantic import BaseModel, Field

load_dotenv()

logger = logging.getLogger("jarvis-agency")
logging.basicConfig(level=logging.INFO)

DB_PATH = os.environ.get("JARVIS_AGENCY_DB", "jarvis_agency.db")
AGENCY_MODEL = os.environ.get("JARVIS_AGENCY_MODEL", "gemini-2.5-flash")
ALLOWED_ROLES = {
    "SOCIAL_MANAGER",
    "CONTENT_WRITER",
    "GRAPHIC_DESIGNER",
    "WEB_APP_DEV",
    "ANIMATOR",
    "ALL",
}
POLL_INTERVAL_SECONDS = 60
RETRY_DELAY_SECONDS = 600  # Retry failed day execution after 10 minutes

_db_lock = threading.Lock()
_scheduler_lock = threading.Lock()
_scheduler_started = False
_wake_event = threading.Event()
_ai_client: genai.Client | None = None

agency_router = APIRouter()


def _get_ai_client() -> genai.Client:
    global _ai_client
    if _ai_client is None:
        api_key = os.environ.get("GEMINI_API_KEY")
        if not api_key:
            raise RuntimeError("GEMINI_API_KEY environment variable is not set.")
        _ai_client = genai.Client(api_key=api_key)
    return _ai_client


def _connect_db() -> sqlite3.Connection:
    conn = sqlite3.connect(DB_PATH, timeout=30.0, check_same_thread=False)
    conn.execute("PRAGMA journal_mode=WAL;")
    return conn


def init_agency_db() -> None:
    with _db_lock:
        conn = _connect_db()
        try:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS agency_projects (
                    project_id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    instructions TEXT NOT NULL DEFAULT '',
                    agent_role TEXT NOT NULL,
                    duration_days INTEGER NOT NULL,
                    current_day INTEGER NOT NULL DEFAULT 0,
                    progress_percent INTEGER NOT NULL DEFAULT 0,
                    status TEXT NOT NULL DEFAULT 'ACTIVE',
                    next_run_ts REAL NOT NULL,
                    deliverables_json TEXT NOT NULL DEFAULT '[]'
                )
                """
            )
            # Upgrade older table schemas cleanly if `instructions` column is missing
            cols = {
                row[1]
                for row in conn.execute("PRAGMA table_info(agency_projects)").fetchall()
            }
            if "instructions" not in cols:
                conn.execute(
                    "ALTER TABLE agency_projects ADD COLUMN instructions TEXT NOT NULL DEFAULT ''"
                )
            conn.commit()
        finally:
            conn.close()


init_agency_db()


class AgencyOrderRequest(BaseModel):
    title: str = Field(..., min_length=1, max_length=120)
    instructions: str = Field(default="", max_length=4000)
    agent_role: str = "ALL"  # SOCIAL_MANAGER, CONTENT_WRITER, GRAPHIC_DESIGNER, WEB_APP_DEV, ANIMATOR, ALL
    duration_days: int = Field(default=7, ge=1, le=90)


def _extract_json_dict(raw_text: str) -> dict[str, Any]:
    cleaned = raw_text.strip()
    if cleaned.startswith("```"):
        cleaned = cleaned.replace("```json", "").replace("```", "").strip()
    start = cleaned.find("{")
    end = cleaned.rfind("}")
    if start != -1 and end > start:
        cleaned = cleaned[start : end + 1]
    parsed = json.loads(cleaned)
    if not isinstance(parsed, dict):
        raise ValueError("Expected JSON object deliverable.")
    return parsed


def execute_daily_agent_work(
    project_id: str,
    title: str,
    instructions: str,
    role: str,
    day_num: int,
    total_days: int,
) -> dict[str, Any]:
    client = _get_ai_client()
    prompt = f"""
You are JARVIS Autonomous Agency ({role} Division).
Project ID: {project_id}
Project Title: {title}
Boss Instructions: {instructions or "Deliver high-impact, production-ready work matching the project title."}
Executing Day {day_num} of {total_days}.

Produce today's complete, production-ready deliverables in structured JSON:
- If SOCIAL_MANAGER: Create today's Instagram, LinkedIn, and X posts, hashtags, and best posting times.
- If CONTENT_WRITER: Write a complete high-converting blog/script/ad copy for Day {day_num}.
- If GRAPHIC_DESIGNER: Output exact visual prompts, color palette, typography, and thumbnail/poster layout specs.
- If WEB_APP_DEV: Output modular code updates, bug fixes, and deployment checklist.
- If ANIMATOR: Output scene-by-scene 2D/3D animation frames, camera angles, Hindi/Hinglish dialogues, and exact SFX cues.
- If ALL: Coordinate brief high-value deliverables across all divisions above.

Return ONLY valid JSON with keys: "summary", "deliverable_content", "next_day_plan".
""".strip()

    res = client.models.generate_content(
        model=AGENCY_MODEL,
        contents=prompt,
        config=types.GenerateContentConfig(
            response_mime_type="application/json",
            temperature=0.4,
        ),
    )
    return _extract_json_dict(res.text or "{}")


def _run_due_projects_once() -> None:
    now_ts = time.time()
    with _db_lock:
        conn = _connect_db()
        try:
            due_rows = conn.execute(
                """
                SELECT project_id, title, instructions, agent_role, duration_days, current_day, deliverables_json
                FROM agency_projects
                WHERE status = 'ACTIVE' AND next_run_ts <= ?
                """,
                (now_ts,),
            ).fetchall()
        finally:
            conn.close()

    for row in due_rows:
        pid, title, instructions, role, total_days, curr_day, deliv_raw = row
        next_day = curr_day + 1
        try:
            deliverables = json.loads(deliv_raw or "[]")
            if not isinstance(deliverables, list):
                deliverables = []
            today_work = execute_daily_agent_work(
                project_id=pid,
                title=title,
                instructions=instructions,
                role=role,
                day_num=next_day,
                total_days=total_days,
            )
            today_work["day"] = next_day
            today_work["completed_at"] = datetime.now(timezone.utc).isoformat()
            deliverables.append(today_work)

            progress = min(100, int((next_day / max(1, total_days)) * 100))
            new_status = "COMPLETED" if next_day >= total_days else "ACTIVE"
            next_run = (datetime.now(timezone.utc) + timedelta(hours=24)).timestamp()

            with _db_lock:
                conn = _connect_db()
                try:
                    conn.execute(
                        """
                        UPDATE agency_projects
                        SET current_day = ?, progress_percent = ?, status = ?, next_run_ts = ?, deliverables_json = ?
                        WHERE project_id = ?
                        """,
                        (
                            next_day,
                            progress,
                            new_status,
                            next_run,
                            json.dumps(deliverables, ensure_ascii=False),
                            pid,
                        ),
                    )
                    conn.commit()
                finally:
                    conn.close()
            logger.info("Agency project %s completed Day %s/%s (%s)", pid, next_day, total_days, new_status)
        except Exception as exc:
            logger.warning("Agency project %s Day %s failed; retrying later: %s", pid, next_day, exc)
            retry_ts = time.time() + RETRY_DELAY_SECONDS
            with _db_lock:
                conn = _connect_db()
                try:
                    conn.execute(
                        "UPDATE agency_projects SET next_run_ts = ? WHERE project_id = ?",
                        (retry_ts, pid),
                    )
                    conn.commit()
                finally:
                    conn.close()


def multi_day_scheduler_worker() -> None:
    logger.info("JARVIS 24x7 Multi-Day Autonomous Agency scheduler started.")
    while True:
        try:
            _run_due_projects_once()
        except Exception as exc:
            logger.exception("Agency scheduler tick error: %s", exc)
        _wake_event.wait(timeout=POLL_INTERVAL_SECONDS)
        _wake_event.clear()


def start_agency_scheduler() -> None:
    global _scheduler_started
    with _scheduler_lock:
        if _scheduler_started:
            return
        _scheduler_started = True
        threading.Thread(
            target=multi_day_scheduler_worker,
            name="jarvis-agency-scheduler",
            daemon=True,
        ).start()


@agency_router.post("/start-multi-day-project")
async def start_project(order: AgencyOrderRequest):
    normalized_role = order.agent_role.strip().upper()
    if normalized_role not in ALLOWED_ROLES:
        raise HTTPException(
            status_code=400,
            detail=f"Unsupported agent_role '{order.agent_role}'. Allowed: {sorted(ALLOWED_ROLES)}",
        )
    pid = str(uuid.uuid4())[:8]
    with _db_lock:
        conn = _connect_db()
        try:
            conn.execute(
                """
                INSERT INTO agency_projects (
                    project_id, title, instructions, agent_role,
                    duration_days, current_day, progress_percent,
                    status, next_run_ts, deliverables_json
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    pid,
                    order.title.strip(),
                    order.instructions.strip(),
                    normalized_role,
                    order.duration_days,
                    0,
                    0,
                    "ACTIVE",
                    time.time(),
                    "[]",
                ),
            )
            conn.commit()
        finally:
            conn.close()

    _wake_event.set()
    return {
        "project_id": pid,
        "status": "ACTIVE",
        "message": (
            f"जी सर, '{order.title.strip()}' ({normalized_role}) को "
            f"{order.duration_days} दिन के लिए 24x7 ऑटोनॉमस मोड पर शुरू कर दिया गया है।"
        ),
    }


@agency_router.get("/all-projects")
async def list_all_projects():
    with _db_lock:
        conn = _connect_db()
        try:
            rows = conn.execute(
                """
                SELECT project_id, title, agent_role, duration_days,
                       current_day, progress_percent, status, deliverables_json
                FROM agency_projects
                ORDER BY rowid DESC
                """
            ).fetchall()
        finally:
            conn.close()
    return [
        {
            "project_id": r[0],
            "title": r[1],
            "agent_role": r[2],
            "duration_days": r[3],
            "current_day": r[4],
            "progress_percent": r[5],
            "status": r[6],
            "deliverables": json.loads(r[7] or "[]"),
        }
        for r in rows
    ]


@agency_router.post("/agency-projects/{project_id}/pause")
async def pause_project(project_id: str):
    with _db_lock:
        conn = _connect_db()
        try:
            cur = conn.execute(
                "UPDATE agency_projects SET status = 'PAUSED' WHERE project_id = ? AND status = 'ACTIVE'",
                (project_id,),
            )
            conn.commit()
            if cur.rowcount == 0:
                raise HTTPException(status_code=404, detail="Active project not found.")
        finally:
            conn.close()
    return {"project_id": project_id, "status": "PAUSED"}


@agency_router.post("/agency-projects/{project_id}/resume")
async def resume_project(project_id: str):
    with _db_lock:
        conn = _connect_db()
        try:
            cur = conn.execute(
                "UPDATE agency_projects SET status = 'ACTIVE', next_run_ts = ? WHERE project_id = ? AND status = 'PAUSED'",
                (time.time(), project_id),
            )
            conn.commit()
            if cur.rowcount == 0:
                raise HTTPException(status_code=404, detail="Paused project not found.")
        finally:
            conn.close()
    _wake_event.set()
    return {"project_id": project_id, "status": "ACTIVE"}


@asynccontextmanager
async def _lifespan(_app: FastAPI):
    start_agency_scheduler()
    yield


app = FastAPI(title="JARVIS 24x7 Multi-Day Autonomous Agency", lifespan=_lifespan)
app.include_router(agency_router)

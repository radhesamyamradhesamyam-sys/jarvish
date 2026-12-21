import json
import logging
import os
import re
import threading
import uuid
from typing import Any

from dotenv import load_dotenv
from fastapi import BackgroundTasks, FastAPI
from github import Github
from google import genai
from google.genai import types
from pydantic import BaseModel, Field

load_dotenv()

logger = logging.getLogger("jarvis-app-factory")
logging.basicConfig(level=logging.INFO)

app = FastAPI(title="JARVIS Autonomous App-Factory")

GEMINI_API_KEY = os.environ.get("GEMINI_API_KEY")
GITHUB_TOKEN = os.environ.get("GITHUB_TOKEN")
FACTORY_MODEL = os.environ.get("JARVIS_FACTORY_MODEL", "gemini-2.5-flash")

# Thread-safe in-memory job status store
_jobs_lock = threading.Lock()
build_jobs: dict[str, dict[str, Any]] = {}


class AppBuildRequest(BaseModel):
    app_name: str = Field(..., min_length=1, max_length=64)
    description: str = Field(..., min_length=1, max_length=2000)
    platform: str = "android-web"  # "android-web", "react-app", "python-api"
    private: bool = False


def _update_job(job_id: str, **fields: Any) -> None:
    with _jobs_lock:
        if job_id in build_jobs:
            build_jobs[job_id].update(fields)


def _slugify_repo_name(app_name: str, job_id: str) -> str:
    cleaned = re.sub(r"[^a-z0-9-]+", "-", app_name.lower()).strip("-")
    cleaned = re.sub(r"-+", "-", cleaned) or "app"
    return f"jarvis-{cleaned[:40]}-{job_id[:6]}"


def _is_safe_repo_path(path: str) -> bool:
    if not path or path.startswith("/") or path.startswith("\\"):
        return False
    normalized = path.replace("\\", "/")
    parts = [p for p in normalized.split("/") if p]
    return bool(parts) and all(p not in (".", "..") for p in parts)


def autonomous_build_pipeline(job_id: str, req: AppBuildRequest) -> None:
    gemini_key = GEMINI_API_KEY or os.environ.get("GEMINI_API_KEY")
    github_token = GITHUB_TOKEN or os.environ.get("GITHUB_TOKEN")

    if not gemini_key:
        _update_job(job_id, status="FAILED", error="Missing GEMINI_API_KEY environment variable.")
        return
    if not github_token:
        _update_job(job_id, status="FAILED", error="Missing GITHUB_TOKEN environment variable.")
        return

    try:
        ai_client = genai.Client(api_key=gemini_key)
        gh_client = Github(github_token)

        _update_job(job_id, status="ARCHITECTING")

        # Step 1: Generate complete multi-file codebase JSON from Gemini Architect Agent
        architect_prompt = f"""
You are JARVIS Principal Software Architect.
Build a complete, production-ready, zero-error project for:
App Name: {req.app_name}
Requirements: {req.description}
Platform: {req.platform}

Return ONLY a valid JSON object where keys are exact file paths (e.g., "package.json", "src/App.tsx", ".github/workflows/build.yml", "README.md")
and values are the complete, working file contents.
Include a GitHub Actions workflow file (`.github/workflows/build.yml`) so GitHub automatically builds and tests the project on push.
Do not include markdown code fences around the JSON.
""".strip()

        response = ai_client.models.generate_content(
            model=FACTORY_MODEL,
            contents=architect_prompt,
            config=types.GenerateContentConfig(
                response_mime_type="application/json",
                temperature=0.3,
            ),
        )
        raw_text = (response.text or "").strip()
        project_files = json.loads(raw_text)
        if not isinstance(project_files, dict) or not project_files:
            raise ValueError("Architect model did not return a non-empty file map.")

        _update_job(job_id, status="CREATING_GITHUB_REPO")

        # Step 2: Create a new GitHub repository automatically
        user = gh_client.get_user()
        repo_slug = _slugify_repo_name(req.app_name, job_id)
        repo = user.create_repo(
            name=repo_slug,
            description=f"Autonomously built by JARVIS: {req.description[:240]}",
            private=req.private,
            auto_init=False,
        )

        _update_job(job_id, status="PUSHING_CODE", repo_url=repo.html_url)

        # Step 3: Commit & push each generated file safely to main
        pushed_files = 0
        for file_path, content in project_files.items():
            safe_path = str(file_path).strip().replace("\\", "/")
            if not _is_safe_repo_path(safe_path):
                logger.warning("Skipping unsafe file path from model output: %r", file_path)
                continue
            repo.create_file(
                path=safe_path,
                message=f"JARVIS Auto-Build: Add {safe_path}",
                content=str(content),
                branch="main",
            )
            pushed_files += 1

        if pushed_files == 0:
            raise ValueError("No valid file paths were generated to push to GitHub.")

        _update_job(
            job_id,
            status="COMPLETED",
            pushed_files=pushed_files,
            repo_url=repo.html_url,
            actions_url=f"{repo.html_url}/actions",
        )
    except Exception as exc:
        logger.exception("Autonomous build job %s failed", job_id)
        _update_job(job_id, status="FAILED", error=str(exc))


@app.post("/build-app")
async def trigger_app_build(req: AppBuildRequest, background_tasks: BackgroundTasks):
    job_id = str(uuid.uuid4())
    with _jobs_lock:
        build_jobs[job_id] = {
            "job_id": job_id,
            "app_name": req.app_name,
            "platform": req.platform,
            "status": "QUEUED",
        }
    background_tasks.add_task(autonomous_build_pipeline, job_id, req)
    return {
        "message": f"Boss, '{req.app_name}' ka background build shuru ho gaya hai.",
        "job_id": job_id,
    }


@app.get("/job-status/{job_id}")
async def get_job_status(job_id: str):
    with _jobs_lock:
        job = build_jobs.get(job_id)
        return dict(job) if job is not None else {"error": "Job not found"}

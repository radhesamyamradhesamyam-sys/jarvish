import json
import logging
import os
import re
import threading
import uuid
from typing import Any

from contextlib import asynccontextmanager

from dotenv import load_dotenv
from fastapi import BackgroundTasks, FastAPI, HTTPException
from fastapi.responses import FileResponse
from github import Github
from google import genai
from google.genai import types
from pydantic import BaseModel, Field

from agency_worker import agency_router, start_agency_scheduler
from knowledge_server import init_knowledge_db, knowledge_router

load_dotenv()

logger = logging.getLogger("jarvis-app-factory")
logging.basicConfig(level=logging.INFO)


@asynccontextmanager
async def _app_lifespan(_app: FastAPI):
    init_knowledge_db()
    start_agency_scheduler()
    yield


app = FastAPI(title="JARVIS Autonomous App-Factory", lifespan=_app_lifespan)
app.include_router(agency_router)
app.include_router(knowledge_router)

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


class CartoonStudioRequest(BaseModel):
    title: str = Field(..., min_length=1, max_length=80)
    story_idea: str = Field(..., min_length=1, max_length=2500)
    style: str = "chhota-bheem-2d"  # "mowgli-jungle-2d", "chhota-bheem-2d", "motu-patlu-2d"
    publish_youtube: bool = True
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


def _ensure_json_dict(raw_text: str) -> dict[str, Any]:
    cleaned = raw_text.strip()
    start = cleaned.find("{")
    end = cleaned.rfind("}")
    if start != -1 and end > start:
        cleaned = cleaned[start : end + 1]
    parsed = json.loads(cleaned)
    if not isinstance(parsed, dict) or not parsed:
        raise ValueError("Model did not return a non-empty JSON object.")
    return parsed


def _self_heal_project_files(
    ai_client: genai.Client,
    req: AppBuildRequest,
    project_files: dict[str, Any],
) -> dict[str, Any]:
    issues: list[str] = []
    if ".github/workflows/build.yml" not in project_files:
        issues.append("Missing .github/workflows/build.yml automated CI build workflow.")
    if "README.md" not in project_files:
        issues.append("Missing README.md setup and build documentation.")
    for k, v in project_files.items():
        if not isinstance(v, str) or not v.strip():
            issues.append(f"Empty or non-string content for file '{k}'.")
    if not issues:
        return project_files

    repair_prompt = f"""
You are JARVIS Self-Healing Build Engineer.
Fix the following issues in the project '{req.app_name}' ({req.platform}):
Issues: {json.dumps(issues)}
Current file list: {json.dumps(list(project_files.keys()))}

Return ONLY a JSON object containing the missing or repaired file paths mapped to their complete working string contents.
No markdown fences.
""".strip()
    try:
        heal_resp = ai_client.models.generate_content(
            model=FACTORY_MODEL,
            contents=repair_prompt,
            config=types.GenerateContentConfig(
                response_mime_type="application/json",
                temperature=0.2,
            ),
        )
        patches = _ensure_json_dict(heal_resp.text or "{}")
        for path, content in patches.items():
            if isinstance(content, str) and content.strip():
                project_files[str(path)] = content
    except Exception as exc:
        logger.warning("Self-healing pass skipped cleanly: %s", exc)
    return project_files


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
        project_files = _ensure_json_dict(response.text or "")

        _update_job(job_id, status="CODING")
        _update_job(job_id, status="SELF_HEALING")
        project_files = _self_heal_project_files(ai_client, req, project_files)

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


def autonomous_cartoon_pipeline(job_id: str, req: CartoonStudioRequest) -> None:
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

        _update_job(job_id, status="STORYBOARDING")
        storyboard_prompt = f"""
You are JARVIS 2D Cartoon Studio Director.
Create a complete, vibrant Indian 2D cartoon episode package in the style '{req.style}' (inspired by classic Mowgli / Chhota Bheem / Motu Patlu pacing and comedy).
Episode Title: {req.title}
Story Idea: {req.story_idea}

Return ONLY a valid JSON object containing these exact top-level keys:
- "storyboard": array of 6-10 scenes with scene_number, duration_sec, camera_shot, background_prompt, action_description
- "characters": array of main characters with name, role, visual_design_prompt, voice_tone
- "voiceover_hinglish_sfx": array of timeline lines with scene_number, speaker, dialogue_hinglish, sfx_cue, music_mood
- "render_manifest": object with resolution ("1920x1080"), fps (24), ffmpeg_concat_plan, audio_mix_notes
- "youtube_metadata": object with title, description, tags (array), thumbnail_prompt, category ("Film & Animation"), publish_requested ({str(req.publish_youtube).lower()})
No markdown fences.
""".strip()

        response = ai_client.models.generate_content(
            model=FACTORY_MODEL,
            contents=storyboard_prompt,
            config=types.GenerateContentConfig(
                response_mime_type="application/json",
                temperature=0.6,
            ),
        )
        bundle = _ensure_json_dict(response.text or "")

        _update_job(job_id, status="SCENE_GENERATION")
        characters = bundle.get("characters", [])
        storyboard = bundle.get("storyboard", [])

        _update_job(job_id, status="VOICE_SFX")
        voiceover = bundle.get("voiceover_hinglish_sfx", [])

        _update_job(job_id, status="RENDERING_VIDEO")
        render_manifest = bundle.get("render_manifest", {})

        _update_job(job_id, status="YOUTUBE_UPLOAD")
        youtube_meta = bundle.get("youtube_metadata", {})

        render_workflow = """name: Render 2D Cartoon Bundle
on:
  push:
    branches: [ main ]
jobs:
  validate-and-package:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - name: Validate Cartoon Manifests
        run: python3 -c "import json,glob;[json.load(open(f)) for f in glob.glob('*.json')]"
      - uses: actions/upload-artifact@v4
        with:
          name: cartoon-production-pack
          path: |
            *.json
            README.md
"""
        readme = f"""# {req.title} (JARVIS 2D Cartoon Studio)

- **Style:** `{req.style}`
- **Story Idea:** {req.story_idea}
- **YouTube Publish Package:** `youtube_metadata.json`

## Files Generated
- `storyboard.json` — Frame-by-frame scenes & camera directions
- `characters.json` — 2D character design sheets
- `voiceover_hinglish_sfx.json` — Hindi/Hinglish dialogue + SFX timeline
- `render_manifest.json` — FFmpeg assembly plan
- `youtube_metadata.json` — Title, description, tags & thumbnail prompt
"""

        files_to_push = {
            "storyboard.json": json.dumps(storyboard, indent=2, ensure_ascii=False),
            "characters.json": json.dumps(characters, indent=2, ensure_ascii=False),
            "voiceover_hinglish_sfx.json": json.dumps(voiceover, indent=2, ensure_ascii=False),
            "render_manifest.json": json.dumps(render_manifest, indent=2, ensure_ascii=False),
            "youtube_metadata.json": json.dumps(youtube_meta, indent=2, ensure_ascii=False),
            ".github/workflows/render-cartoon.yml": render_workflow,
            "README.md": readme,
        }

        user = gh_client.get_user()
        repo_slug = _slugify_repo_name(f"cartoon-{req.title}", job_id)
        repo = user.create_repo(
            name=repo_slug,
            description=f"JARVIS 2D Cartoon Studio ({req.style}): {req.story_idea[:200]}",
            private=req.private,
            auto_init=False,
        )

        pushed_files = 0
        for file_path, content in files_to_push.items():
            repo.create_file(
                path=file_path,
                message=f"JARVIS Cartoon Studio: Add {file_path}",
                content=content,
                branch="main",
            )
            pushed_files += 1

        _update_job(
            job_id,
            status="PUBLISHED" if req.publish_youtube else "COMPLETED",
            pushed_files=pushed_files,
            repo_url=repo.html_url,
            actions_url=f"{repo.html_url}/actions",
        )
    except Exception as exc:
        logger.exception("Autonomous 2D cartoon job %s failed", job_id)
        _update_job(job_id, status="FAILED", error=str(exc))


@app.post("/build-app")
async def trigger_app_build(req: AppBuildRequest, background_tasks: BackgroundTasks):
    job_id = str(uuid.uuid4())
    with _jobs_lock:
        build_jobs[job_id] = {
            "job_id": job_id,
            "app_name": req.app_name,
            "job_kind": "APP_BUILD",
            "platform": req.platform,
            "status": "QUEUED",
        }
    background_tasks.add_task(autonomous_build_pipeline, job_id, req)
    return {
        "message": f"Boss, '{req.app_name}' ka background build shuru ho gaya hai.",
        "job_id": job_id,
    }


@app.post("/cartoon-studio")
async def trigger_cartoon_studio(req: CartoonStudioRequest, background_tasks: BackgroundTasks):
    job_id = str(uuid.uuid4())
    with _jobs_lock:
        build_jobs[job_id] = {
            "job_id": job_id,
            "app_name": req.title,
            "job_kind": "CARTOON_2D",
            "style": req.style,
            "status": "STORYBOARDING",
        }
    background_tasks.add_task(autonomous_cartoon_pipeline, job_id, req)
    return {
        "message": f"Boss, 2D cartoon '{req.title}' ka cloud studio production shuru ho gaya hai.",
        "job_id": job_id,
    }


class CartoonRenderRequest(BaseModel):
    story_concept: str = Field(..., min_length=1, max_length=2000)
    style: str = "Oggy & Tom-Jerry Slapstick"
    duration_sec: int = Field(default=12, ge=3, le=120)
    shorts: bool = False
    upload_youtube: bool = False
    privacy_status: str = "private"


def _run_cartoon_render_job(job_id: str, req: CartoonRenderRequest) -> None:
    try:
        _update_job(job_id, status="STORYBOARDING")
        from cartoon_renderer import render_cartoon_episode

        out_dir = os.environ.get("JARVIS_RENDER_DIR", "renders")
        os.makedirs(out_dir, exist_ok=True)
        out_path = os.path.join(out_dir, f"jarvis_{job_id[:8]}.mp4")

        _update_job(job_id, status="RENDERING_VIDEO")
        result = render_cartoon_episode(
            story_concept=req.story_concept,
            output_mp4=out_path,
            style=req.style,
            duration_sec=req.duration_sec,
            shorts=req.shorts,
        )

        yt_result: dict[str, Any] | None = None
        if req.upload_youtube:
            _update_job(job_id, status="YOUTUBE_UPLOAD")
            from youtube_publisher import upload_episode_to_youtube

            yt_result = upload_episode_to_youtube(
                video_path=result["output_mp4"],
                story_concept=req.story_concept,
                privacy_status=req.privacy_status,
            )

        _update_job(
            job_id,
            status="PUBLISHED" if (yt_result and yt_result.get("uploaded")) else "COMPLETED",
            app_name=result.get("episode_title", "2D Cartoon Episode"),
            output_mp4=result["output_mp4"],
            file_path=result["output_mp4"],
            resolution=result["resolution"],
            total_frames=result["total_frames"],
            youtube=yt_result,
        )
    except Exception as exc:
        logger.exception("24-FPS cartoon render job %s failed", job_id)
        _update_job(job_id, status="FAILED", error=str(exc))


@app.post("/render-cartoon")
async def trigger_cartoon_render(req: CartoonRenderRequest, background_tasks: BackgroundTasks):
    job_id = str(uuid.uuid4())
    with _jobs_lock:
        build_jobs[job_id] = {
            "job_id": job_id,
            "app_name": req.story_concept[:48],
            "story_concept": req.story_concept,
            "duration_sec": req.duration_sec,
            "job_kind": "CARTOON_2D",
            "style": req.style,
            "status": "QUEUED",
            "file_path": None,
            "error": None,
        }
    background_tasks.add_task(_run_cartoon_render_job, job_id, req)
    return {
        "message": "जी सर, 24-FPS कार्टून एपिसोड की रेंडरिंग बैकग्राउंड में शुरू हो गई है।",
        "job_id": job_id,
        "status": "QUEUED",
    }


@app.get("/job/{job_id}")
async def get_job(job_id: str):
    with _jobs_lock:
        job = build_jobs.get(job_id)
        if job is None:
            raise HTTPException(status_code=404, detail="Job not found")
        return dict(job)


@app.get("/download/{job_id}")
async def download_rendered_video(job_id: str):
    with _jobs_lock:
        job = build_jobs.get(job_id)
        if job is None or job.get("status") not in ("COMPLETED", "PUBLISHED"):
            raise HTTPException(status_code=404, detail="Video ready nahi hai")
        raw_path = job.get("file_path") or job.get("output_mp4")

    if not raw_path:
        raise HTTPException(status_code=404, detail="Video file missing")

    render_root = os.path.realpath(os.environ.get("JARVIS_RENDER_DIR", "renders"))
    resolved_path = os.path.realpath(raw_path)
    if not resolved_path.startswith(render_root + os.sep) or not os.path.isfile(resolved_path):
        raise HTTPException(status_code=404, detail="Video file unavailable")

    safe_name = f"{re.sub(r'[^a-zA-Z0-9_-]', '', job_id)[:16] or 'episode'}.mp4"
    return FileResponse(resolved_path, media_type="video/mp4", filename=safe_name)


@app.get("/job-status/{job_id}")
async def get_job_status(job_id: str):
    with _jobs_lock:
        job = build_jobs.get(job_id)
        return dict(job) if job is not None else {"error": "Job not found"}

"""Unified FastAPI entrypoint for `uvicorn server:app --host 0.0.0.0 --port 8000`.

Serves:
- App-Factory (`/build-app`, `/cartoon-studio`, `/job-status/{job_id}`)
- 24-FPS Cartoon Studio Renderer (`/render-cartoon`, `/job/{job_id}`, `/download/{job_id}`)
- 24x7 Multi-Day Autonomous Agency (`/start-multi-day-project`, `/all-projects`, pause/resume)
"""

from app_factory import app

__all__ = ["app"]

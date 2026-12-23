import json
import logging
import os
from typing import Any

from dotenv import load_dotenv
from google import genai
from google.genai import types
from PIL import Image, ImageDraw, ImageFont

load_dotenv()

logger = logging.getLogger("jarvis-youtube-publisher")

SEO_MODEL = os.environ.get("JARVIS_YOUTUBE_MODEL", "gemini-2.5-flash")
ALLOWED_PRIVACY = {"private", "unlisted", "public"}

_ai_client: genai.Client | None = None


def _get_ai_client() -> genai.Client:
    global _ai_client
    if _ai_client is None:
        api_key = os.environ.get("GEMINI_API_KEY")
        if not api_key:
            raise RuntimeError("GEMINI_API_KEY environment variable is not set.")
        _ai_client = genai.Client(api_key=api_key)
    return _ai_client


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
        raise ValueError("SEO response must be a JSON object.")
    return parsed


def _load_bold_font(size: int) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    candidates = [
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
        "/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf",
        "/usr/share/fonts/truetype/noto/NotoSansDevanagari-Bold.ttf",
        "assets/fonts/NotoSansDevanagari-Bold.ttf",
    ]
    for path in candidates:
        if os.path.exists(path):
            try:
                return ImageFont.truetype(path, size=size)
            except OSError:
                continue
    return ImageFont.load_default()


# 1. High-CTR Viral YouTube Metadata (Title, Description, Tags)
def generate_viral_youtube_seo(story_concept: str) -> dict[str, Any]:
    prompt = f"""
You are a top YouTube Kids & Comedy Animation Growth Strategist.
Create high-CTR viral YouTube metadata for a 24-FPS slapstick cartoon episode based on:
Concept: {story_concept}
Return ONLY valid JSON:
{{
  "title": "Catchy Hinglish + English Title under 70 chars with emojis",
  "description": "Engaging 3-line story summary + #shorts #cartoon #animation #comedy hashtags",
  "tags": ["cartoon", "hindi cartoon", "comedy animation", "slapstick", "kids comedy"],
  "thumbnail_hook": "3-4 WORD BOLD HOOK TEXT"
}}
""".strip()

    try:
        res = _get_ai_client().models.generate_content(
            model=SEO_MODEL,
            contents=prompt,
            config=types.GenerateContentConfig(
                response_mime_type="application/json",
                temperature=0.5,
            ),
        )
        seo = _extract_json_dict(res.text or "{}")
    except Exception as exc:
        logger.warning("YouTube SEO generation failed; using safe fallback: %s", exc)
        seo = {}

    title = str(seo.get("title") or story_concept).strip()[:95] or "New Comedy Cartoon Episode"
    description = str(
        seo.get("description")
        or f"{story_concept}\n\n#shorts #cartoon #animation #comedy #hindicartoon"
    ).strip()[:4900]
    raw_tags = seo.get("tags")
    tags = (
        [str(t).strip()[:30] for t in raw_tags if str(t).strip()][:15]
        if isinstance(raw_tags, list) and raw_tags
        else ["cartoon", "hindi cartoon", "comedy animation", "animation"]
    )
    hook = str(seo.get("thumbnail_hook") or "NEW EPISODE!").strip().upper()[:32]

    return {
        "title": title,
        "description": description,
        "tags": tags,
        "thumbnail_hook": hook,
    }


# 2. Custom High-Contrast Thumbnail Generator (1280x720)
def create_cartoon_thumbnail(hook_text: str, out_jpg: str = "thumb.jpg") -> str:
    width, height = 1280, 720
    img = Image.new("RGB", (width, height), (255, 214, 0))  # Bright eye-catching yellow
    draw = ImageDraw.Draw(img)

    # Dynamic comic burst border & center accent panel
    draw.rectangle([18, 18, width - 18, height - 18], outline=(211, 47, 47), width=18)
    draw.rectangle([42, 42, width - 42, height - 42], outline=(25, 118, 210), width=8)

    # Playful cartoon sunburst accents
    draw.ellipse([width // 2 - 220, 88, width // 2 + 220, 488], fill=(255, 241, 118), outline=(255, 152, 0), width=10)
    draw.ellipse([width // 2 - 140, 168, width // 2 + 140, 408], fill=(255, 87, 34), outline=(20, 20, 20), width=8)
    # Bold white play triangle in center
    draw.polygon(
        [(width // 2 - 42, 232), (width // 2 - 42, 344), (width // 2 + 56, 288)],
        fill=(255, 255, 255),
    )

    # High-contrast bottom banner with centered hook text
    banner_top, banner_bot = 515, 655
    draw.rounded_rectangle([64, banner_top, width - 64, banner_bot], radius=20, fill=(20, 20, 20))

    label = (hook_text or "NEW EPISODE!").strip().upper()
    font = _load_bold_font(size=64)
    bbox = draw.textbbox((0, 0), label, font=font)
    tw = bbox[2] - bbox[0]
    th = bbox[3] - bbox[1]
    if tw > width - 180:
        font = _load_bold_font(size=44)
        bbox = draw.textbbox((0, 0), label, font=font)
        tw = bbox[2] - bbox[0]
        th = bbox[3] - bbox[1]
    tx = max(84, (width - tw) // 2)
    ty = banner_top + max(10, (banner_bot - banner_top - th) // 2)
    draw.text((tx, ty), label, fill=(255, 255, 255), font=font)

    img.save(out_jpg, "JPEG", quality=92)
    return out_jpg


# 3. Direct YouTube Channel Upload via YouTube Data API v3
def upload_episode_to_youtube(
    video_path: str,
    story_concept: str,
    privacy_status: str = "private",
) -> dict[str, Any]:
    token_json = os.environ.get("YOUTUBE_OAUTH_TOKEN_JSON", "").strip()
    if not token_json:
        return {"uploaded": False, "reason": "YOUTUBE_OAUTH_TOKEN_JSON missing in server env."}

    if not video_path or not os.path.isfile(video_path):
        return {"uploaded": False, "reason": f"Video file not found: {video_path}"}

    resolved_privacy = privacy_status.strip().lower()
    if resolved_privacy not in ALLOWED_PRIVACY:
        resolved_privacy = "private"

    thumb_path = f"{video_path}_thumb.jpg"
    try:
        from google.oauth2.credentials import Credentials
        from googleapiclient.discovery import build
        from googleapiclient.http import MediaFileUpload

        seo = generate_viral_youtube_seo(story_concept)
        create_cartoon_thumbnail(seo["thumbnail_hook"], thumb_path)

        creds = Credentials.from_authorized_user_info(json.loads(token_json))
        youtube = build("youtube", "v3", credentials=creds)

        body = {
            "snippet": {
                "title": seo["title"],
                "description": seo["description"],
                "tags": seo["tags"],
                "categoryId": "1",  # Film & Animation
            },
            "status": {
                "privacyStatus": resolved_privacy,
                "selfDeclaredMadeForKids": True,
            },
        }
        media = MediaFileUpload(video_path, chunksize=-1, resumable=True, mimetype="video/mp4")
        response = youtube.videos().insert(
            part="snippet,status",
            body=body,
            media_body=media,
        ).execute()
        video_id = response.get("id")

        thumbnail_uploaded = False
        if video_id and os.path.isfile(thumb_path):
            try:
                youtube.thumbnails().set(
                    videoId=video_id,
                    media_body=MediaFileUpload(thumb_path, mimetype="image/jpeg"),
                ).execute()
                thumbnail_uploaded = True
            except Exception as thumb_exc:
                logger.warning("Thumbnail upload failed for video %s: %s", video_id, thumb_exc)

        return {
            "uploaded": True,
            "video_id": video_id,
            "youtube_url": f"https://youtu.be/{video_id}" if video_id else None,
            "title": seo["title"],
            "privacy_status": resolved_privacy,
            "thumbnail_uploaded": thumbnail_uploaded,
        }
    except Exception as exc:
        logger.exception("YouTube upload failed for %s", video_path)
        return {"uploaded": False, "reason": str(exc)}
    finally:
        if os.path.exists(thumb_path):
            try:
                os.remove(thumb_path)
            except OSError:
                pass

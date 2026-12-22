import json
import logging
import math
import os
import tempfile
import wave
from pathlib import Path
from typing import Any

import numpy as np
from dotenv import load_dotenv
from google import genai
from google.genai import types
from PIL import Image, ImageDraw, ImageFont

load_dotenv()

logger = logging.getLogger("jarvis-cartoon-renderer")

RENDER_MODEL = os.environ.get("JARVIS_CARTOON_MODEL", "gemini-2.5-flash")
FPS = 24
DEFAULT_WIDTH, DEFAULT_HEIGHT = 1280, 720
SHORTS_WIDTH, SHORTS_HEIGHT = 720, 1280
SFX_SAMPLE_RATE = 44100

_ai_client: genai.Client | None = None


def _get_ai_client() -> genai.Client:
    global _ai_client
    if _ai_client is None:
        api_key = os.environ.get("GEMINI_API_KEY")
        if not api_key:
            raise RuntimeError("GEMINI_API_KEY environment variable is not set.")
        _ai_client = genai.Client(api_key=api_key)
    return _ai_client


def _safe_rgb(value: Any, fallback: tuple[int, int, int]) -> tuple[int, int, int]:
    if isinstance(value, (list, tuple)) and len(value) >= 3:
        try:
            return (
                max(0, min(255, int(value[0]))),
                max(0, min(255, int(value[1]))),
                max(0, min(255, int(value[2]))),
            )
        except (TypeError, ValueError):
            return fallback
    return fallback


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
        raise ValueError("Exposure sheet response must be a JSON object.")
    return parsed


# ============================================================================
# 1. HUMAN-STYLE 24-FPS EXPOSURE SHEET (X-SHEET) DIRECTOR
# ============================================================================
def generate_studio_xsheet(
    story_concept: str,
    style: str = "Oggy & Tom-Jerry Slapstick",
    duration_sec: int = 15,
    width: int = DEFAULT_WIDTH,
    height: int = DEFAULT_HEIGHT,
) -> dict[str, Any]:
    duration_sec = max(3, min(120, int(duration_sec)))
    total_frames = duration_sec * FPS
    client = _get_ai_client()
    prompt = f"""
You are a Lead 2D Animation Director (Xilam / Hanna-Barbera / Green Gold standard).
Create a frame-by-frame 24-FPS Exposure Sheet (X-Sheet) for:
Concept: {story_concept}
Style: {style}
Canvas Size: {width}x{height} pixels (keep characters safely inside frame margins).
Total Duration: {duration_sec} seconds ({total_frames} frames at 24 FPS).

Include classic animation principles: Anticipation, Squash-and-Stretch, Overshoot, and Comic Timing.
Return ONLY valid JSON with this exact schema:
{{
  "episode_title": "Catchy YouTube Title",
  "bg_color_rgb": [135, 206, 235],
  "ground_color_rgb": [76, 175, 80],
  "keyframes": [
    {{
      "frame": 0,
      "char1_x": {int(width * 0.2)}, "char1_y": {int(height * 0.72)}, "char1_scale_x": 1.0, "char1_scale_y": 1.0, "char1_expr": "happy",
      "char2_x": {int(width * 0.76)}, "char2_y": {int(height * 0.72)}, "char2_scale_x": 1.0, "char2_scale_y": 1.0, "char2_expr": "sneaky",
      "prop_name": "hammer", "prop_x": {int(width * 0.48)}, "prop_y": {int(height * 0.68)},
      "dialogue_caption": "अरे आज तो पकड़ा गया!"
    }}
  ],
  "sfx_cues": [
    {{"frame": 24, "sfx_type": "tiptoe"}},
    {{"frame": 96, "sfx_type": "boing"}},
    {{"frame": 180, "sfx_type": "bonk"}}
  ]
}}
Ensure keyframes span from frame 0 to frame {total_frames - 1} with crisp comic beats.
""".strip()

    res = client.models.generate_content(
        model=RENDER_MODEL,
        contents=prompt,
        config=types.GenerateContentConfig(
            response_mime_type="application/json",
            temperature=0.35,
        ),
    )
    sheet = _extract_json_dict(res.text or "{}")

    keyframes = sheet.get("keyframes")
    if not isinstance(keyframes, list) or not keyframes:
        ground_y = int(height * 0.72)
        sheet["keyframes"] = [
            {
                "frame": 0,
                "char1_x": width * 0.22, "char1_y": ground_y,
                "char1_scale_x": 1.0, "char1_scale_y": 1.0, "char1_expr": "happy",
                "char2_x": width * 0.76, "char2_y": ground_y,
                "char2_scale_x": 1.0, "char2_scale_y": 1.0, "char2_expr": "sneaky",
                "prop_name": "hammer", "prop_x": width * 0.5, "prop_y": ground_y - 24,
                "dialogue_caption": "आज तो मज़ा आने वाला है!",
            },
            {
                "frame": total_frames // 2,
                "char1_x": width * 0.45, "char1_y": ground_y - 60,
                "char1_scale_x": 0.85, "char1_scale_y": 1.25, "char1_expr": "shocked",
                "char2_x": width * 0.58, "char2_y": ground_y,
                "char2_scale_x": 1.2, "char2_scale_y": 0.82, "char2_expr": "sneaky",
                "prop_name": "star", "prop_x": width * 0.5, "prop_y": ground_y - 120,
                "dialogue_caption": "धमाका!",
            },
            {
                "frame": max(1, total_frames - 1),
                "char1_x": width * 0.28, "char1_y": ground_y,
                "char1_scale_x": 1.15, "char1_scale_y": 0.88, "char1_expr": "bonk",
                "char2_x": width * 0.82, "char2_y": ground_y,
                "char2_scale_x": 1.0, "char2_scale_y": 1.0, "char2_expr": "happy",
                "prop_name": "star", "prop_x": width * 0.28, "prop_y": ground_y - 165,
                "dialogue_caption": "अगली बार नहीं छोड़ूँगा!",
            },
        ]
    else:
        sheet["keyframes"] = sorted(
            [k for k in keyframes if isinstance(k, dict) and "frame" in k],
            key=lambda item: float(item.get("frame", 0)),
        )
    return sheet


# ============================================================================
# 2. SMOOTH CUBIC-EASING IN-BETWEENER (Human Studio Interpolation)
# ============================================================================
def ease_in_out_cubic(t: float) -> float:
    t = max(0.0, min(1.0, t))
    return 4 * t * t * t if t < 0.5 else 1 - pow(-2 * t + 2, 3) / 2


def interpolate_frame_state(keyframes: list[dict[str, Any]], frame_idx: int) -> dict[str, Any]:
    if frame_idx <= keyframes[0]["frame"]:
        return keyframes[0]
    if frame_idx >= keyframes[-1]["frame"]:
        return keyframes[-1]
    for i in range(len(keyframes) - 1):
        k1, k2 = keyframes[i], keyframes[i + 1]
        if k1["frame"] <= frame_idx <= k2["frame"]:
            span = max(1, k2["frame"] - k1["frame"])
            t = ease_in_out_cubic((frame_idx - k1["frame"]) / span)

            def lerp(key: str, default: float) -> float:
                v1 = float(k1.get(key, default))
                v2 = float(k2.get(key, default))
                return v1 + (v2 - v1) * t

            return {
                "char1_x": lerp("char1_x", 250),
                "char1_y": lerp("char1_y", 500),
                "char1_scale_x": max(0.4, min(2.0, lerp("char1_scale_x", 1.0))),
                "char1_scale_y": max(0.4, min(2.0, lerp("char1_scale_y", 1.0))),
                "char1_expr": k1.get("char1_expr", "happy"),
                "char2_x": lerp("char2_x", 900),
                "char2_y": lerp("char2_y", 500),
                "char2_scale_x": max(0.4, min(2.0, lerp("char2_scale_x", 1.0))),
                "char2_scale_y": max(0.4, min(2.0, lerp("char2_scale_y", 1.0))),
                "char2_expr": k1.get("char2_expr", "sneaky"),
                "prop_name": k1.get("prop_name", ""),
                "prop_x": lerp("prop_x", 600),
                "prop_y": lerp("prop_y", 480),
                "dialogue_caption": k1.get("dialogue_caption", ""),
            }
    return keyframes[-1]


# ============================================================================
# 3. LAYERED CHARACTER, PROP & BACKGROUND PAINTER
# ============================================================================
def _load_caption_font(size: int) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    candidates = [
        "/usr/share/fonts/truetype/noto/NotoSansDevanagari-Bold.ttf",
        "/usr/share/fonts/truetype/lohit-devanagari/Lohit-Devanagari.ttf",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
        "assets/fonts/NotoSansDevanagari-Bold.ttf",
    ]
    for path in candidates:
        if os.path.exists(path):
            try:
                return ImageFont.truetype(path, size=size)
            except OSError:
                continue
    return ImageFont.load_default()


def _draw_sky_and_ground(
    draw: ImageDraw.ImageDraw,
    width: int,
    height: int,
    ground_y: int,
    ground_col: tuple[int, int, int],
    frame_idx: int,
) -> None:
    # Sun with warm halo
    sun_x, sun_y = int(width * 0.84), int(height * 0.16)
    draw.ellipse([sun_x - 58, sun_y - 58, sun_x + 58, sun_y + 58], fill=(255, 241, 158))
    draw.ellipse([sun_x - 42, sun_y - 42, sun_x + 42, sun_y + 42], fill=(255, 224, 92))

    # Drifting soft cartoon clouds
    for idx, (base_x, base_y, scale) in enumerate([(180, 120, 1.0), (540, 95, 1.25), (960, 155, 0.9)]):
        cx = (base_x + frame_idx * (0.6 + idx * 0.25)) % (width + 240) - 120
        r = int(34 * scale)
        draw.ellipse([cx - r * 1.4, base_y - r * 0.7, cx + r * 0.4, base_y + r * 0.7], fill=(255, 255, 255))
        draw.ellipse([cx - r * 0.7, base_y - r * 1.1, cx + r * 0.9, base_y + r * 0.7], fill=(255, 255, 255))
        draw.ellipse([cx + r * 0.2, base_y - r * 0.7, cx + r * 1.8, base_y + r * 0.7], fill=(255, 255, 255))

    # Rolling distant hills
    draw.ellipse([-width * 0.15, ground_y - 95, width * 0.55, ground_y + 120], fill=(102, 187, 106))
    draw.ellipse([width * 0.42, ground_y - 115, width * 1.18, ground_y + 120], fill=(88, 173, 94))

    # Foreground ground strip
    draw.rectangle([0, ground_y, width, height], fill=ground_col)
    draw.line([0, ground_y, width, ground_y], fill=(30, 90, 30), width=5)


def _draw_prop(draw: ImageDraw.ImageDraw, prop_name: str, px: float, py: float, frame_idx: int) -> None:
    name = (prop_name or "").strip().lower()
    if not name or name == "none":
        return
    bob = int(math.sin(frame_idx * 0.35) * 4)
    y = py + bob
    if "hammer" in name or "mallet" in name:
        draw.rectangle([px - 6, y - 48, px + 6, y + 18], fill=(141, 110, 99), outline=(20, 20, 20), width=3)
        draw.rounded_rectangle([px - 34, y - 74, px + 34, y - 34], radius=8, fill=(229, 57, 53), outline=(20, 20, 20), width=4)
    elif "ladoo" in name or "sweet" in name or "ball" in name:
        draw.ellipse([px - 22, y - 44, px + 22, y], fill=(255, 193, 7), outline=(140, 80, 0), width=3)
    elif "star" in name or "bonk" in name:
        pts = []
        for i in range(10):
            ang = math.radians(i * 36 + frame_idx * 8)
            rad = 28 if i % 2 == 0 else 12
            pts.append((px + math.cos(ang) * rad, y - 16 + math.sin(ang) * rad))
        draw.polygon(pts, fill=(255, 235, 59), outline=(200, 110, 0))
    else:
        draw.ellipse([px - 18, y - 36, px + 18, y], fill=(171, 71, 188), outline=(20, 20, 20), width=3)


def draw_expressive_character(
    draw: ImageDraw.ImageDraw,
    cx: float,
    cy: float,
    sx: float,
    sy: float,
    body_color: tuple[int, int, int],
    expr: str,
    frame_idx: int,
) -> None:
    rw = max(24, int(58 * sx))
    rh = max(30, int(72 * sy))
    bob = int(math.sin(frame_idx * 0.5) * 6)
    top_y = int(cy - rh * 2 + bob)
    bot_y = int(cy + bob)

    # Soft ground contact shadow
    draw.ellipse([cx - rw * 0.9, cy - 8, cx + rw * 0.9, cy + 14], fill=(40, 110, 45))

    # Ears for classic cartoon silhouette
    draw.polygon(
        [(cx - rw * 0.72, top_y + 22), (cx - rw * 0.45, top_y - 26), (cx - rw * 0.14, top_y + 12)],
        fill=body_color,
        outline=(20, 20, 20),
    )
    draw.polygon(
        [(cx + rw * 0.72, top_y + 22), (cx + rw * 0.45, top_y - 26), (cx + rw * 0.14, top_y + 12)],
        fill=body_color,
        outline=(20, 20, 20),
    )

    # Squash & Stretch body oval
    draw.ellipse([cx - rw, top_y, cx + rw, bot_y], fill=body_color, outline=(20, 20, 20), width=4)

    # Expressive Eyes (blink every 48 frames)
    eye_y = top_y + int(rh * 0.55)
    if frame_idx % 48 in (0, 1):
        draw.line([cx - 28, eye_y, cx - 8, eye_y], fill=(20, 20, 20), width=4)
        draw.line([cx + 8, eye_y, cx + 28, eye_y], fill=(20, 20, 20), width=4)
    else:
        draw.ellipse([cx - 30, eye_y - 14, cx - 6, eye_y + 14], fill=(255, 255, 255), outline=(20, 20, 20), width=3)
        draw.ellipse([cx + 6, eye_y - 14, cx + 30, eye_y + 14], fill=(255, 255, 255), outline=(20, 20, 20), width=3)
        pupil_shift = 4 if expr == "sneaky" else (-3 if expr == "shocked" else 0)
        draw.ellipse([cx - 22 + pupil_shift, eye_y - 6, cx - 12 + pupil_shift, eye_y + 6], fill=(15, 15, 15))
        draw.ellipse([cx + 14 + pupil_shift, eye_y - 6, cx + 24 + pupil_shift, eye_y + 6], fill=(15, 15, 15))

    # Mouth expression / lip-sync shape
    mouth_y = top_y + int(rh * 1.15)
    if expr in ("shocked", "bonk"):
        draw.ellipse([cx - 16, mouth_y - 14, cx + 16, mouth_y + 18], fill=(180, 30, 40), outline=(20, 20, 20), width=3)
    elif expr == "sneaky":
        draw.arc([cx - 22, mouth_y - 4, cx + 24, mouth_y + 16], start=5, end=155, fill=(20, 20, 20), width=4)
    else:
        draw.arc([cx - 24, mouth_y - 12, cx + 24, mouth_y + 16], start=10, end=170, fill=(20, 20, 20), width=4)


# ============================================================================
# 4. PROCEDURAL FOLEY SFX SYNTHESIZER (Fallback when WAV files are missing)
# ============================================================================
def _synthesize_sfx_pcm(sfx_type: str) -> np.ndarray:
    name = sfx_type.strip().lower()
    if name == "boing":
        dur = 0.45
        t = np.linspace(0, dur, int(SFX_SAMPLE_RATE * dur), endpoint=False)
        freq = 180 + 260 * np.sin(2 * np.pi * 6 * t) * np.exp(-3 * t) + 120 * t
        env = np.exp(-4.5 * t)
        return np.sin(2 * np.pi * np.cumsum(freq) / SFX_SAMPLE_RATE) * env * 0.65
    if name == "bonk":
        dur = 0.25
        t = np.linspace(0, dur, int(SFX_SAMPLE_RATE * dur), endpoint=False)
        freq = 420 * np.exp(-14 * t) + 95
        env = np.exp(-12 * t)
        return np.sin(2 * np.pi * np.cumsum(freq) / SFX_SAMPLE_RATE) * env * 0.75
    if name == "tiptoe":
        dur = 0.14
        t = np.linspace(0, dur, int(SFX_SAMPLE_RATE * dur), endpoint=False)
        env = np.exp(-22 * t)
        return np.sin(2 * np.pi * 780 * t) * env * 0.45
    # Default comic pop/whoosh
    dur = 0.22
    t = np.linspace(0, dur, int(SFX_SAMPLE_RATE * dur), endpoint=False)
    freq = 320 + 500 * np.exp(-9 * t)
    env = np.exp(-10 * t)
    return np.sin(2 * np.pi * np.cumsum(freq) / SFX_SAMPLE_RATE) * env * 0.5


def _build_master_sfx_wav(
    xsheet: dict[str, Any],
    duration_sec: int,
    output_wav: str,
    sfx_folder: str = "assets/sfx",
) -> None:
    total_samples = duration_sec * SFX_SAMPLE_RATE
    mix = np.zeros(total_samples, dtype=np.float32)

    for cue in xsheet.get("sfx_cues", []):
        if not isinstance(cue, dict):
            continue
        frame_val = int(cue.get("frame", 0))
        sfx_name = str(cue.get("sfx_type", "pop")).strip()
        start_sample = max(0, min(total_samples - 1, int((frame_val / FPS) * SFX_SAMPLE_RATE)))
        sfx_path = Path(sfx_folder) / f"{Path(sfx_name).name}.wav"

        clip_pcm: np.ndarray
        if sfx_path.is_file():
            try:
                with wave.open(str(sfx_path), "rb") as wf:
                    raw = np.frombuffer(wf.readframes(wf.getnframes()), dtype=np.int16).astype(np.float32) / 32768.0
                    if wf.getnchannels() > 1:
                        raw = raw[:: wf.getnchannels()]
                    clip_pcm = raw
            except Exception as exc:
                logger.warning("Falling back to synthetic SFX for %s: %s", sfx_name, exc)
                clip_pcm = _synthesize_sfx_pcm(sfx_name).astype(np.float32)
        else:
            clip_pcm = _synthesize_sfx_pcm(sfx_name).astype(np.float32)

        end_sample = min(total_samples, start_sample + clip_pcm.size)
        if end_sample > start_sample:
            mix[start_sample:end_sample] += clip_pcm[: end_sample - start_sample]

    peak = float(np.max(np.abs(mix))) if mix.size else 1.0
    if peak > 0.98:
        mix = (mix / peak) * 0.95
    pcm16 = (np.clip(mix, -1.0, 1.0) * 32767.0).astype(np.int16)

    with wave.open(output_wav, "wb") as out_wav:
        out_wav.setnchannels(1)
        out_wav.setsampwidth(2)
        out_wav.setframerate(SFX_SAMPLE_RATE)
        out_wav.writeframes(pcm16.tobytes())


# ============================================================================
# 5. FULL 24-FPS EPISODE RENDERER (HD 16:9 or VERTICAL 9:16 SHORTS)
# ============================================================================
def render_cartoon_episode(
    story_concept: str,
    output_mp4: str = "jarvis_episode_1080p.mp4",
    style: str = "Oggy & Tom-Jerry Slapstick",
    duration_sec: int = 12,
    shorts: bool = False,
) -> dict[str, Any]:
    width, height = (SHORTS_WIDTH, SHORTS_HEIGHT) if shorts else (DEFAULT_WIDTH, DEFAULT_HEIGHT)
    duration_sec = max(3, min(120, int(duration_sec)))
    ground_y = int(height * 0.72)

    xsheet = generate_studio_xsheet(
        story_concept=story_concept,
        style=style,
        duration_sec=duration_sec,
        width=width,
        height=height,
    )
    keyframes = xsheet["keyframes"]
    total_frames = duration_sec * FPS
    bg_col = _safe_rgb(xsheet.get("bg_color_rgb"), (135, 206, 235))
    ground_col = _safe_rgb(xsheet.get("ground_color_rgb"), (76, 175, 80))
    caption_font = _load_caption_font(size=28 if not shorts else 26)

    frames_rgb: list[np.ndarray] = []
    for f in range(total_frames):
        state = interpolate_frame_state(keyframes, f)
        img = Image.new("RGB", (width, height), bg_col)
        draw = ImageDraw.Draw(img)

        _draw_sky_and_ground(draw, width, height, ground_y, ground_col, f)
        _draw_prop(draw, str(state.get("prop_name", "")), float(state.get("prop_x", width * 0.5)), float(state.get("prop_y", ground_y - 20)), f)

        # Character 1 (Blue slapstick lead)
        draw_expressive_character(
            draw,
            float(state["char1_x"]),
            float(state["char1_y"]),
            float(state["char1_scale_x"]),
            float(state["char1_scale_y"]),
            (66, 165, 245),
            str(state["char1_expr"]),
            f,
        )
        # Character 2 (Orange mischievous buddy)
        draw_expressive_character(
            draw,
            float(state["char2_x"]),
            float(state["char2_y"]),
            float(state["char2_scale_x"]),
            float(state["char2_scale_y"]),
            (255, 167, 38),
            str(state["char2_expr"]),
            f,
        )

        # High-contrast centered caption banner
        caption = str(state.get("dialogue_caption", "")).strip()
        if caption:
            margin = 48 if shorts else 140
            bar_top = height - 92
            bar_bot = height - 28
            draw.rounded_rectangle([margin, bar_top, width - margin, bar_bot], radius=14, fill=(20, 20, 20))
            bbox = draw.textbbox((0, 0), caption, font=caption_font)
            tw = bbox[2] - bbox[0]
            th = bbox[3] - bbox[1]
            tx = max(margin + 16, (width - tw) // 2)
            ty = bar_top + max(6, (bar_bot - bar_top - th) // 2)
            draw.text((tx, ty), caption, fill=(255, 235, 59), font=caption_font)

        frames_rgb.append(np.array(img))

    # Build frame-accurate SFX WAV (real files if present, procedural synthesis fallback otherwise)
    tmp_wav_fd, temp_audio = tempfile.mkstemp(prefix="jarvis_sfx_", suffix=".wav")
    os.close(tmp_wav_fd)

    clip = None
    audio_clip = None
    final_video = None
    try:
        _build_master_sfx_wav(xsheet, duration_sec, temp_audio)

        try:
            from moviepy import AudioFileClip, ImageSequenceClip  # moviepy v2
            use_v2 = True
        except ImportError:
            from moviepy.editor import AudioFileClip, ImageSequenceClip  # moviepy v1
            use_v2 = False

        clip = ImageSequenceClip(frames_rgb, fps=FPS)
        audio_clip = AudioFileClip(temp_audio)
        final_video = clip.with_audio(audio_clip) if use_v2 else clip.set_audio(audio_clip)
        final_video.write_videofile(
            output_mp4,
            codec="libx264",
            audio_codec="aac",
            fps=FPS,
            logger=None,
        )
    finally:
        for handle in (final_video, audio_clip, clip):
            if handle is not None:
                try:
                    handle.close()
                except Exception:
                    pass
        if os.path.exists(temp_audio):
            try:
                os.remove(temp_audio)
            except OSError:
                pass

    return {
        "episode_title": xsheet.get("episode_title", story_concept[:48]),
        "output_mp4": output_mp4,
        "duration_sec": duration_sec,
        "fps": FPS,
        "resolution": f"{width}x{height}",
        "total_frames": total_frames,
    }

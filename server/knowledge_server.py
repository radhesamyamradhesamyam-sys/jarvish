"""Vector Knowledge Base & Google Search-grounded Q&A router for Jarvish.

Endpoints:
- POST /ask        -> Searches local SQLite vector memory first, then falls back to
                      Gemini + Google Search grounding and saves the learned Q&A.
- POST /ingest     -> Fetches curated public RSS/Atom feeds and stores concise
                      summaries with embeddings for fast local recall.
- POST /fetch      -> Fetches a public URL, summarizes it, and saves only title + summary + link.
- POST /fetch-page -> Fetches clean text from a public webpage (robots.txt aware).
- POST /web-search -> Runs optional Google Custom Search fallback for public URLs.
- GET  /stats      -> Returns the total number of stored knowledge entries.
"""

from __future__ import annotations

import hashlib
import hmac
import html
import logging
import os
import re
import sqlite3
import threading
import time
import xml.etree.ElementTree as ET
from typing import Any
from urllib.parse import urlparse

import numpy as np
import requests
from dotenv import load_dotenv
from fastapi import APIRouter, Header, HTTPException
from pydantic import BaseModel, Field

from web_fetcher import _safe_get_bounded, custom_search, fetch_page

load_dotenv()

logger = logging.getLogger("jarvis-knowledge")

DB_PATH = os.environ.get("JARVISH_DB", "jarvish_server.db")
BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
CHAT_MODEL = os.environ.get("JARVISH_CHAT_MODEL", "gemini-2.5-flash")
EMBED_MODEL = os.environ.get("JARVISH_EMBED_MODEL", "gemini-embedding-001")
HIT_SCORE = float(os.environ.get("JARVISH_HIT_SCORE", "0.72"))
MAX_FEED_BYTES = 2 * 1024 * 1024  # 2 MB cap per feed fetch
ATOM_NS = "{http://www.w3.org/2005/Atom}"

# Curated public RSS/Atom feeds (only public feeds allowed)
FEEDS: dict[str, list[str]] = {
    "tech": ["https://hnrss.org/frontpage"],
    "android": ["https://android-developers.googleblog.com/feeds/posts/default"],
}

_lock = threading.Lock()
_conn: sqlite3.Connection | None = None
_cache: dict[str, Any] = {"n": -1, "dim": -1, "mat": None, "meta": []}
_warned_missing_app_key = False

knowledge_router = APIRouter()


class AskIn(BaseModel):
    question: str = Field(..., min_length=1, max_length=2000)
    topic: str = Field(default="general", min_length=1, max_length=64)


class FetchPageIn(BaseModel):
    url: str = Field(..., min_length=1, max_length=2048)
    topic: str = Field(default="web", min_length=1, max_length=64)
    save_to_db: bool = False


class FetchIn(BaseModel):
    url: str = Field(..., min_length=1, max_length=2048)
    topic: str = Field(default="web", min_length=1, max_length=64)


class WebSearchIn(BaseModel):
    query: str = Field(..., min_length=1, max_length=500)
    n: int = Field(default=5, ge=1, le=10)


# ───────────── Auth & Config Helpers ─────────────


def _get_gemini_key() -> str:
    key = (os.environ.get("GEMINI_API_KEY") or "").strip()
    if not key:
        raise HTTPException(
            status_code=503,
            detail="GEMINI_API_KEY is not configured on the server.",
        )
    return key


def _require_app_key(x_app_key: str) -> None:
    global _warned_missing_app_key
    expected = os.environ.get("JARVISH_APP_KEY", "").strip()
    if not expected:
        if not _warned_missing_app_key:
            logger.warning(
                "JARVISH_APP_KEY is not set; /ask, /ingest, /fetch, /fetch-page, and /web-search are running without header authentication."
            )
            _warned_missing_app_key = True
        return
    if not x_app_key or not hmac.compare_digest(x_app_key, expected):
        raise HTTPException(status_code=401, detail="bad key")


# ───────────── Database ─────────────


def _get_conn() -> sqlite3.Connection:
    global _conn
    if _conn is None:
        conn = sqlite3.connect(DB_PATH, timeout=30.0, check_same_thread=False)
        conn.execute("PRAGMA journal_mode=WAL;")
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS knowledge (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                topic TEXT NOT NULL,
                text TEXT NOT NULL,
                source TEXT NOT NULL,
                hash TEXT UNIQUE NOT NULL,
                vec BLOB NOT NULL,
                created REAL NOT NULL,
                hits INTEGER NOT NULL DEFAULT 0
            )
            """
        )
        conn.commit()
        _conn = conn
    return _conn


def init_knowledge_db() -> None:
    with _lock:
        _get_conn()


# ───────────── Gemini REST Helpers ─────────────


def _post_gemini(url: str, payload: dict[str, Any]) -> dict[str, Any]:
    api_key = _get_gemini_key()
    try:
        resp = requests.post(
            url,
            json=payload,
            headers={"x-goog-api-key": api_key},
            timeout=60,
        )
        resp.raise_for_status()
        return resp.json()
    except requests.HTTPError as exc:
        logger.warning("Gemini API HTTP error (%s): %s", resp.status_code, exc)
        raise HTTPException(status_code=502, detail="Upstream AI request failed.") from exc
    except requests.RequestException as exc:
        logger.warning("Gemini API network error: %s", exc)
        raise HTTPException(status_code=502, detail="Upstream AI service unreachable.") from exc


def _extract_candidate_text(response_json: dict[str, Any]) -> tuple[str, dict[str, Any]]:
    candidates = response_json.get("candidates") or []
    if not candidates:
        raise HTTPException(status_code=502, detail="AI returned no response candidates.")
    cand = candidates[0]
    parts = cand.get("content", {}).get("parts") or []
    text = "".join(p.get("text", "") for p in parts if isinstance(p, dict)).strip()
    if not text:
        raise HTTPException(status_code=502, detail="AI returned an empty response.")
    return text, cand


def _is_safe_http_url(url: str) -> bool:
    try:
        parsed = urlparse(url)
        return parsed.scheme in ("http", "https") and bool(parsed.netloc)
    except Exception:
        return False


def embed(text: str) -> np.ndarray:
    data = _post_gemini(
        f"{BASE_URL}/{EMBED_MODEL}:embedContent",
        {
            "content": {"parts": [{"text": text[:6000]}]},
            "outputDimensionality": 768,
        },
    )
    values = data.get("embedding", {}).get("values")
    if not values:
        raise HTTPException(status_code=502, detail="Embedding response missing values.")
    vec = np.array(values, dtype=np.float32)
    norm = float(np.linalg.norm(vec))
    return vec / (norm if norm > 0.0 else 1.0)


def save(topic: str, text: str, source: str) -> bool:
    cleaned = text.strip()
    if len(cleaned) < 30:
        return False
    digest = hashlib.sha256(cleaned.lower().encode("utf-8")).hexdigest()
    vec = embed(cleaned)
    safe_topic = topic.strip()[:64] or "general"
    safe_source = source.strip()[:1000] or "unknown"
    with _lock:
        conn = _get_conn()
        try:
            conn.execute(
                "INSERT INTO knowledge(topic, text, source, hash, vec, created) VALUES (?, ?, ?, ?, ?, ?)",
                (safe_topic, cleaned, safe_source, digest, vec.tobytes(), time.time()),
            )
            conn.commit()
            _cache["n"] = -1  # invalidate cached embedding matrix
            return True
        except sqlite3.IntegrityError:
            return False


def search(q_vec: np.ndarray, k: int = 5) -> list[tuple[float, int, str, str, str]]:
    """Keeps the normalized embedding matrix in memory; rebuilds only when row count or dim changes."""
    target_dim = int(q_vec.shape[0])
    with _lock:
        conn = _get_conn()
        count = int(conn.execute("SELECT COUNT(*) FROM knowledge").fetchone()[0])
        if count != _cache["n"] or target_dim != _cache["dim"]:
            rows = conn.execute(
                "SELECT id, topic, text, source, vec FROM knowledge"
            ).fetchall()
            vecs: list[np.ndarray] = []
            meta: list[tuple[int, str, str, str]] = []
            for rid, topic, text, source, blob in rows:
                vec = np.frombuffer(blob, dtype=np.float32)
                if vec.shape != (target_dim,):
                    continue
                vecs.append(vec)
                meta.append((rid, topic, text, source))
            _cache["mat"] = np.vstack(vecs) if vecs else None
            _cache["meta"] = meta
            _cache["n"] = count
            _cache["dim"] = target_dim
        mat = _cache["mat"]
        meta = _cache["meta"]

    if mat is None or not meta:
        return []
    scores = mat @ q_vec
    top_idx = np.argsort(-scores)[:k]
    return [(float(scores[i]), *meta[i]) for i in top_idx]


def answer_from_context(question: str, context: str) -> str:
    data = _post_gemini(
        f"{BASE_URL}/{CHAT_MODEL}:generateContent",
        {
            "contents": [
                {
                    "parts": [
                        {
                            "text": (
                                "Sirf neeche diye context se jawab de. "
                                "Context me na ho to bol 'pata nahi'.\n\n"
                                f"CONTEXT:\n{context}\n\nSAWAAL: {question}"
                            )
                        }
                    ]
                }
            ],
            "generationConfig": {"temperature": 0.2},
        },
    )
    text, _ = _extract_candidate_text(data)
    return text


def answer_from_internet(question: str) -> tuple[str, list[str]]:
    """Gemini + Google Search grounding. Returns answer text and source URLs."""
    data = _post_gemini(
        f"{BASE_URL}/{CHAT_MODEL}:generateContent",
        {
            "contents": [{"parts": [{"text": question}]}],
            "tools": [{"google_search": {}}],
            "generationConfig": {"temperature": 0.2},
        },
    )
    text, cand = _extract_candidate_text(data)
    chunks = cand.get("groundingMetadata", {}).get("groundingChunks", []) or []
    sources: list[str] = []
    for chunk in chunks:
        web = chunk.get("web") if isinstance(chunk, dict) else None
        uri = web.get("uri") if isinstance(web, dict) else None
        if isinstance(uri, str) and _is_safe_http_url(uri) and uri not in sources:
            sources.append(uri)
        if len(sources) >= 5:
            break
    return text, sources


def answer_from_pages(question: str) -> tuple[str, list[str]] | None:
    """Fallback: fetch top public links from Custom Search and answer strictly from their text."""
    ctx: list[str] = []
    srcs: list[str] = []
    for url in custom_search(question)[:3]:
        page = fetch_page(url)
        if page:
            ctx.append(page["text"][:4000])
            srcs.append(page["url"])
    if not ctx:
        return None
    return answer_from_context(question, "\n---\n".join(ctx)), srcs


# ───────────── Feed Helpers ─────────────


def _strip_html(raw: str) -> str:
    unescaped = html.unescape(raw or "")
    cleaned = re.sub(r"<[^>]+>", " ", unescaped)
    return re.sub(r"\s+", " ", cleaned).strip()


def _fetch_bounded_feed(url: str) -> bytes | None:
    if not _is_safe_http_url(url):
        return None
    try:
        resp = _safe_get_bounded(
            url,
            max_bytes=MAX_FEED_BYTES,
            timeout=20,
            max_redirects=5,
            rate_limit=True,
            accept="application/rss+xml,application/atom+xml,application/xml,text/xml;q=0.9",
        )
        if resp is None or resp.status_code != 200:
            return None
        return resp.data
    except requests.RequestException as exc:
        logger.warning("Feed fetch failed (%s): %s", url, exc)
        return None


def _parse_feed_items(xml_bytes: bytes, fallback_url: str) -> list[tuple[str, str, str]]:
    # Reject XML entity declarations to guard against entity-expansion payloads
    lowered_head = xml_bytes[:8192].lower()
    if b"<!entity" in lowered_head:
        logger.warning("Rejected feed containing XML ENTITY declaration: %s", fallback_url)
        return []
    try:
        root = ET.fromstring(xml_bytes)
    except ET.ParseError as exc:
        logger.warning("Feed XML parse error (%s): %s", fallback_url, exc)
        return []

    items = root.findall(".//item") or root.findall(f".//{ATOM_NS}entry")
    parsed_items: list[tuple[str, str, str]] = []
    for item in items[:20]:
        def _field(tag: str) -> str:
            elem = item.find(tag)
            if elem is None:
                elem = item.find(f"{ATOM_NS}{tag}")
            return (elem.text or "").strip() if elem is not None else ""

        title = _strip_html(_field("title"))
        desc = _strip_html(_field("description") or _field("summary"))
        link = _field("link")
        if not link:
            link_elem = item.find(f"{ATOM_NS}link")
            link = (link_elem.get("href") or "").strip() if link_elem is not None else fallback_url
        if not _is_safe_http_url(link):
            link = fallback_url

        snippet = f"{title}. {desc[:500]}".strip()
        if snippet:
            parsed_items.append((snippet, link, title))
    return parsed_items


# ───────────── API Routes ─────────────


@knowledge_router.post("/ask")
def ask(body: AskIn, x_app_key: str = Header(default="")) -> dict[str, Any]:
    _require_app_key(x_app_key)
    question = body.question.strip()
    if not question:
        raise HTTPException(status_code=400, detail="empty")

    # 1) Search local SQLite vector store first
    q_vec = embed(question)
    top = search(q_vec)
    if top and top[0][0] >= HIT_SCORE:
        min_ctx_score = max(0.0, HIT_SCORE - 0.1)
        context = "\n---\n".join(item[3] for item in top if item[0] >= min_ctx_score)
        with _lock:
            _get_conn().execute(
                "UPDATE knowledge SET hits = hits + 1 WHERE id = ?",
                (top[0][1],),
            )
            _get_conn().commit()
        return {
            "answer": answer_from_context(question, context),
            "from": "database",
            "score": round(top[0][0], 3),
        }

    # 2) Fallback to Gemini + Google Search grounding, then Custom Search + page reader
    text: str | None = None
    sources: list[str] = []
    try:
        text, sources = answer_from_internet(question)
    except Exception as exc:
        logger.warning("Gemini search grounding failed; trying page fallback: %s", exc)
    if not text:
        alt = answer_from_pages(question)
        if not alt:
            raise HTTPException(status_code=502, detail="internet se jawab nahi mil paya")
        text, sources = alt
    save(body.topic, f"Q: {question}\nA: {text}", ";".join(sources) or "gemini-search")
    return {"answer": text, "from": "internet", "sources": sources}


@knowledge_router.post("/ingest")
def ingest(x_app_key: str = Header(default="")) -> dict[str, int]:
    """Intended for Cloud Scheduler (every 15-60 min) to ingest public RSS/Atom feeds."""
    _require_app_key(x_app_key)
    added = 0
    for topic, urls in FEEDS.items():
        for url in urls:
            xml_bytes = _fetch_bounded_feed(url)
            if not xml_bytes:
                continue
            for snippet, link, _title in _parse_feed_items(xml_bytes, url):
                try:
                    if save(topic, snippet, link):
                        added += 1
                except HTTPException:
                    raise
                except Exception as exc:
                    logger.warning("Skipping feed item from %s: %s", url, exc)
                    continue
    return {"added": added}


@knowledge_router.post("/fetch")
def fetch_and_summarize(body: FetchIn, x_app_key: str = Header(default="")) -> dict[str, str]:
    """Kisi bhi public link ka saar. Poora page nahi, sirf saar + link save hota hai."""
    _require_app_key(x_app_key)
    page = fetch_page(body.url)
    if not page:
        raise HTTPException(
            status_code=422,
            detail="page nahi khula, login/paywall hai, ya robots.txt ne roka",
        )
    summary = answer_from_context("Is page ki mukhya jaankari ka saaf saar do.", page["text"][:12000])
    save(body.topic, f"{page['title']}: {summary}", page["url"])
    return {"title": page["title"], "summary": summary, "source": page["url"]}


@knowledge_router.post("/fetch-page")
def fetch_public_page(body: FetchPageIn, x_app_key: str = Header(default="")) -> dict[str, Any]:
    _require_app_key(x_app_key)
    page = fetch_page(body.url)
    if page is None:
        raise HTTPException(
            status_code=404,
            detail="Page could not be fetched (blocked by robots.txt, non-public URL, unsupported format, or insufficient text).",
        )
    saved = False
    if body.save_to_db:
        snippet = f"{page['title']}\n\n{page['text'][:6000]}".strip()
        saved = save(body.topic, snippet, page["url"])
    return {**page, "saved": saved}


@knowledge_router.post("/web-search")
def web_search(body: WebSearchIn, x_app_key: str = Header(default="")) -> dict[str, Any]:
    _require_app_key(x_app_key)
    configured = bool(
        (os.environ.get("GOOGLE_CSE_KEY") or "").strip()
        and (os.environ.get("GOOGLE_CSE_CX") or "").strip()
    )
    urls = custom_search(body.query, body.n) if configured else []
    return {"query": body.query.strip(), "urls": urls, "configured": configured}


@knowledge_router.get("/stats")
def stats() -> dict[str, int]:
    with _lock:
        count = _get_conn().execute("SELECT COUNT(*) FROM knowledge").fetchone()[0]
    return {"items": int(count)}

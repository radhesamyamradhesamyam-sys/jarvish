"""Kisi bhi public webpage ka saaf text laata hai.
robots.txt maanta hai, har site par dheere chalta hai, aur private/internal URLs block karta hai.

Optional env vars:
- JARVISH_BOT_CONTACT: User-Agent contact string (e.g. email or URL)
- GOOGLE_CSE_KEY, GOOGLE_CSE_CX: Google Custom Search JSON API fallback ke liye
"""

from __future__ import annotations

import html
import io
import ipaddress
import logging
import os
import re
import socket
import threading
import time
import urllib.parse as up
import urllib.robotparser as rp
from collections import OrderedDict
from dataclasses import dataclass

import requests

logger = logging.getLogger("jarvis-web-fetcher")

MAX_BYTES = 3_000_000
MAX_ROBOTS_BYTES = 512_000
MIN_GAP = 1.0  # ek hi site par do request ke beech kam se kam 1 second
MAX_REDIRECTS = 5
MAX_ROBOTS_CACHE = 512
MAX_RATE_CACHE = 2048
MAX_PDF_PAGES = 30
MIN_TEXT_LENGTH = 100
DEFAULT_TIMEOUT = 20

_SKIP_STATUS_CODES = frozenset({401, 402, 403, 404, 410, 451})
_REDIRECT_STATUS_CODES = frozenset({301, 302, 303, 307, 308})
_BLOCKED_HOSTNAMES = frozenset({"localhost", "localhost.localdomain"})
_BLOCKED_HOST_SUFFIXES = (".localhost", ".local", ".internal")

_TITLE_RE = re.compile(r"<title\b[^>]*>(.*?)</title>", re.IGNORECASE | re.DOTALL)
_COMMENT_RE = re.compile(r"<!--.*?-->", re.DOTALL)
_DROP_BLOCKS_RE = re.compile(
    r"<(head|script|style|noscript|svg|nav|footer|header|aside|form)\b[^>]*>.*?</\1>",
    re.IGNORECASE | re.DOTALL,
)
_BLOCK_BREAK_RE = re.compile(
    r"</?(?:p|div|br|li|ul|ol|tr|td|th|h[1-6]|blockquote|section|article|pre|hr)\b[^>]*>",
    re.IGNORECASE,
)
_TAG_RE = re.compile(r"<[^>]+>")
_HSPACE_RE = re.compile(r"[ \t\r\f\v]+")
_MULTI_NL_RE = re.compile(r"\n{3,}")

_robots_lock = threading.Lock()
_robots: OrderedDict[str, rp.RobotFileParser] = OrderedDict()

_rate_lock = threading.Lock()
_last_hit: dict[str, float] = {}


def get_user_agent() -> str:
    """Builds the bot User-Agent without hardcoding a personal email."""
    contact = (os.environ.get("JARVISH_BOT_CONTACT") or "").strip()
    if contact:
        return f"JarvishBot/1.0 (+contact: {contact})"
    return "JarvishBot/1.0"


UA = get_user_agent()


@dataclass
class _BoundedResponse:
    url: str
    status_code: int
    content_type: str
    charset: str
    data: bytes
    headers: dict[str, str]


def _is_ip_public(ip_str: str) -> bool:
    try:
        addr = ipaddress.ip_address(ip_str)
    except ValueError:
        return False
    if isinstance(addr, ipaddress.IPv6Address) and addr.ipv4_mapped is not None:
        addr = addr.ipv4_mapped
    return (
        addr.is_global
        and not addr.is_private
        and not addr.is_loopback
        and not addr.is_link_local
        and not addr.is_multicast
        and not addr.is_reserved
        and not addr.is_unspecified
    )


def is_safe_public_url(url: str) -> bool:
    """Allows only http/https URLs whose hostname resolves strictly to public IPs."""
    if not isinstance(url, str) or not url.strip():
        return False
    try:
        parsed = up.urlparse(url.strip())
    except Exception:
        return False
    if parsed.scheme not in ("http", "https") or not parsed.netloc:
        return False
    if parsed.username is not None or parsed.password is not None:
        return False

    host = (parsed.hostname or "").strip().lower().rstrip(".")
    if not host or host in _BLOCKED_HOSTNAMES or host.endswith(_BLOCKED_HOST_SUFFIXES):
        return False

    # Direct IP literal check
    try:
        ipaddress.ip_address(host)
        return _is_ip_public(host)
    except ValueError:
        pass

    # DNS resolution check (all returned addresses must be public)
    try:
        infos = socket.getaddrinfo(host, parsed.port or (443 if parsed.scheme == "https" else 80), type=socket.SOCK_STREAM)
    except socket.gaierror:
        return False
    if not infos:
        return False
    for info in infos:
        ip_str = info[4][0]
        if not _is_ip_public(ip_str):
            return False
    return True


def _extract_charset(content_type_header: str) -> str:
    match = re.search(r"charset=([^\s;\"']+)", content_type_header or "", re.IGNORECASE)
    if match:
        return match.group(1).strip()
    return "utf-8"


def _wait(host: str) -> None:
    """Thread-safe per-host rate limiter (sleeps outside the lock)."""
    key = host.lower().strip()
    if not key:
        return
    with _rate_lock:
        now = time.monotonic()
        if len(_last_hit) > MAX_RATE_CACHE:
            cutoff = now - (MIN_GAP * 60)
            stale = [k for k, ts in _last_hit.items() if ts < cutoff]
            for k in stale:
                _last_hit.pop(k, None)
            if len(_last_hit) > MAX_RATE_CACHE:
                _last_hit.clear()

        last = _last_hit.get(key, 0.0)
        wait_for = max(0.0, MIN_GAP - (now - last))
        _last_hit[key] = now + wait_for

    if wait_for > 0:
        time.sleep(wait_for)


def _safe_get_bounded(
    url: str,
    *,
    max_bytes: int = MAX_BYTES,
    timeout: int = DEFAULT_TIMEOUT,
    max_redirects: int = MAX_REDIRECTS,
    rate_limit: bool = True,
    accept: str | None = None,
) -> _BoundedResponse | None:
    """Performs an HTTP GET with SSRF checks, manual redirect validation, and byte cap."""
    current = url.strip()
    headers = {"User-Agent": get_user_agent()}
    if accept:
        headers["Accept"] = accept

    for _hop in range(max_redirects + 1):
        if not is_safe_public_url(current):
            logger.warning("Blocked unsafe or non-public URL: %s", current)
            return None

        parsed = up.urlparse(current)
        if rate_limit and parsed.hostname:
            _wait(parsed.hostname)

        with requests.get(
            current,
            headers=headers,
            timeout=timeout,
            stream=True,
            allow_redirects=False,
        ) as resp:
            if resp.status_code in _REDIRECT_STATUS_CODES:
                location = (resp.headers.get("Location") or "").strip()
                if not location:
                    return None
                next_url = up.urljoin(current, location)
                if not is_safe_public_url(next_url):
                    logger.warning("Blocked redirect to unsafe URL: %s", next_url)
                    return None
                current = next_url
                continue

            content_type = (resp.headers.get("Content-Type") or "").split(";", 1)[0].strip().lower()
            charset = _extract_charset(resp.headers.get("Content-Type") or "")
            raw_headers = {k.lower(): v for k, v in resp.headers.items()}

            if resp.status_code != 200:
                return _BoundedResponse(
                    url=current,
                    status_code=resp.status_code,
                    content_type=content_type,
                    charset=charset,
                    data=b"",
                    headers=raw_headers,
                )

            content_len = raw_headers.get("content-length")
            if content_len and content_len.isdigit() and int(content_len) > max_bytes:
                logger.warning("Skipping oversized response (%s bytes): %s", content_len, current)
                return None

            chunks: list[bytes] = []
            total = 0
            for chunk in resp.iter_content(chunk_size=16384):
                if not chunk:
                    continue
                total += len(chunk)
                if total > max_bytes:
                    logger.warning("Truncated/skipped response exceeding %d bytes: %s", max_bytes, current)
                    return None
                chunks.append(chunk)

            return _BoundedResponse(
                url=current,
                status_code=200,
                content_type=content_type,
                charset=charset,
                data=b"".join(chunks),
                headers=raw_headers,
            )

    logger.warning("Too many redirects while fetching: %s", url)
    return None


def _robot_parser(base: str) -> rp.RobotFileParser:
    with _robots_lock:
        cached = _robots.get(base)
        if cached is not None:
            _robots.move_to_end(base)
            return cached

    parser = rp.RobotFileParser()
    robots_url = base.rstrip("/") + "/robots.txt"
    try:
        resp = _safe_get_bounded(
            robots_url,
            max_bytes=MAX_ROBOTS_BYTES,
            timeout=10,
            max_redirects=3,
            rate_limit=False,
        )
        if resp is None:
            parser.parse(["User-agent: *", "Disallow: /"])
        elif resp.status_code == 200:
            text = resp.data.decode(resp.charset or "utf-8", errors="replace")
            parser.parse(text.splitlines())
        elif resp.status_code >= 500:
            parser.parse(["User-agent: *", "Disallow: /"])  # server dikkat me: ruk jao
        else:
            parser.parse([])  # robots.txt hai hi nahi: allowed
    except Exception as exc:
        logger.debug("robots.txt fetch failed (%s): %s", robots_url, exc)
        parser.parse(["User-agent: *", "Disallow: /"])

    with _robots_lock:
        _robots[base] = parser
        _robots.move_to_end(base)
        while len(_robots) > MAX_ROBOTS_CACHE:
            _robots.popitem(last=False)
    return parser


def allowed(url: str) -> bool:
    """Checks scheme, public IP safety, and robots.txt permission."""
    if not is_safe_public_url(url):
        return False
    parsed = up.urlparse(url.strip())
    base = f"{parsed.scheme}://{parsed.netloc}"
    return _robot_parser(base).can_fetch(get_user_agent(), url.strip())


def _normalize_text(text: str) -> str:
    lines = [_HSPACE_RE.sub(" ", line).strip() for line in text.splitlines()]
    joined = "\n".join(line for line in lines if line)
    return _MULTI_NL_RE.sub("\n\n", joined).strip()


def _clean_html(raw: str) -> tuple[str, str]:
    """Extracts (title, clean_text) from raw HTML/XHTML."""
    if not raw:
        return "", ""
    title_match = _TITLE_RE.search(raw)
    title = ""
    if title_match:
        title = _HSPACE_RE.sub(" ", html.unescape(_TAG_RE.sub(" ", title_match.group(1)))).strip()

    cleaned = _COMMENT_RE.sub(" ", raw)
    cleaned = _DROP_BLOCKS_RE.sub(" ", cleaned)
    cleaned = _BLOCK_BREAK_RE.sub("\n", cleaned)
    cleaned = _TAG_RE.sub(" ", cleaned)
    cleaned = html.unescape(cleaned)
    return title, _normalize_text(cleaned)


def _extract_pdf_text(data: bytes) -> str:
    try:
        from pypdf import PdfReader
    except ImportError:
        logger.warning("pypdf is not installed; skipping PDF extraction.")
        return ""
    try:
        reader = PdfReader(io.BytesIO(data))
        pages: list[str] = []
        for page in reader.pages[:MAX_PDF_PAGES]:
            extracted = page.extract_text() or ""
            if extracted.strip():
                pages.append(extracted)
        return _normalize_text("\n\n".join(pages))
    except Exception as exc:
        logger.warning("PDF extraction failed: %s", exc)
        return ""


def _decode_bytes(data: bytes, charset: str) -> str:
    try:
        return data.decode(charset or "utf-8", errors="replace")
    except LookupError:
        return data.decode("utf-8", errors="replace")


def _retry_delay(headers: dict[str, str], attempt: int) -> float:
    retry_after = (headers.get("retry-after") or "").strip()
    if retry_after.isdigit():
        return min(5.0, max(0.5, float(retry_after)))
    return min(5.0, float(2**attempt))


def fetch_page(url: str, retries: int = 2) -> dict[str, str] | None:
    """Fetches a public webpage, plain text file, or PDF and returns {'url', 'title', 'text'}."""
    target = (url or "").strip()
    if not allowed(target):
        return None

    attempts = max(0, int(retries)) + 1
    for attempt in range(attempts):
        try:
            resp = _safe_get_bounded(
                target,
                max_bytes=MAX_BYTES,
                timeout=DEFAULT_TIMEOUT,
                max_redirects=MAX_REDIRECTS,
                rate_limit=True,
                accept="text/html,application/xhtml+xml,text/plain,application/xml;q=0.9,application/pdf;q=0.8",
            )
        except requests.RequestException as exc:
            logger.warning("Page fetch error (%s, attempt %d): %s", target, attempt + 1, exc)
            if attempt + 1 < attempts:
                time.sleep(min(5.0, float(2**attempt)))
                continue
            return None

        if resp is None:
            return None

        if resp.status_code in _SKIP_STATUS_CODES:
            return None

        if resp.status_code == 429 or resp.status_code >= 500:
            if attempt + 1 < attempts:
                time.sleep(_retry_delay(resp.headers, attempt))
                continue
            return None

        if resp.status_code != 200:
            return None

        # Verify robots.txt against final URL if redirected across origins
        if up.urlparse(resp.url).netloc != up.urlparse(target).netloc and not allowed(resp.url):
            return None

        ctype = resp.content_type
        lower_path = up.urlparse(resp.url).path.lower()

        if ctype == "application/pdf" or lower_path.endswith(".pdf"):
            text = _extract_pdf_text(resp.data)
            title = os.path.basename(up.urlparse(resp.url).path) or resp.url
        elif ctype == "text/plain":
            raw_text = _decode_bytes(resp.data, resp.charset)
            text = _normalize_text(raw_text)
            title = os.path.basename(up.urlparse(resp.url).path) or up.urlparse(resp.url).hostname or resp.url
        elif not ctype or "html" in ctype or "xml" in ctype:
            raw_html = _decode_bytes(resp.data, resp.charset)
            title, text = _clean_html(raw_html)
            if not title:
                title = up.urlparse(resp.url).hostname or resp.url
        else:
            return None

        if len(text) < MIN_TEXT_LENGTH:
            return None

        return {"url": resp.url, "title": title, "text": text}

    return None


def custom_search(query: str, n: int = 5) -> list[str]:
    """Optional Google Custom Search JSON API fallback returning public result URLs."""
    key = (os.environ.get("GOOGLE_CSE_KEY") or "").strip()
    cx = (os.environ.get("GOOGLE_CSE_CX") or "").strip()
    q = (query or "").strip()
    if not key or not cx or not q:
        return []

    limit = max(1, min(10, int(n)))
    try:
        resp = requests.get(
            "https://www.googleapis.com/customsearch/v1",
            params={"key": key, "cx": cx, "q": q, "num": limit},
            timeout=15,
            headers={"User-Agent": get_user_agent()},
        )
        resp.raise_for_status()
        payload = resp.json()
    except requests.RequestException as exc:
        logger.warning("Google Custom Search request failed: %s", exc)
        return []
    except ValueError:
        return []

    urls: list[str] = []
    for item in payload.get("items") or []:
        if not isinstance(item, dict):
            continue
        link = (item.get("link") or "").strip()
        if link and link not in urls and is_safe_public_url(link):
            urls.append(link)
        if len(urls) >= limit:
            break
    return urls

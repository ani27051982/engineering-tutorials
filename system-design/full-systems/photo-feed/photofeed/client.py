"""What a mobile client does, as plain functions (used by examples, tests and the simulation).

* :func:`sample_photo` makes a deterministic placeholder photo with EXIF-like
  metadata (GPS, camera, orientation), as a phone would upload.
* :func:`upload` asks for a pre-signed URL, then PUTs the bytes "straight to
  object storage" (``PhotoService.put_blob``), exactly the two calls a client
  makes over HTTP.
* :func:`post_photo` uploads and creates the post with an idempotency key.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
from urllib.parse import parse_qs, urlsplit

from photofeed.media import encode_image


def sample_photo(seed: str, width: int = 4032, height: int = 3024, orientation: int = 1,
                 gps: str = "48.8584,2.2945", pixels: int = 256) -> bytes:
    """A placeholder photo; the same ``seed`` gives the same pixels (and so the same content hash)."""
    payload = (hashlib.sha256(seed.encode()).digest() * (pixels // 32 + 1))[:pixels]
    meta = {"gps": gps, "camera": "Phone 15", "orientation": orientation, "taken": "2026-12-18T19:02:11"}
    return encode_image(width, height, meta, payload)


def parse_signed(url: str) -> tuple[str, dict[str, str]]:
    """Split a signed URL into its path and query parameters."""
    parts = urlsplit(url)
    return parts.path, {k: v[0] for k, v in parse_qs(parts.query).items()}


def upload(service, user_id: int, data: bytes) -> str:
    """Request a URL and PUT the bytes; returns the upload id."""
    got = service.request_upload(user_id, len(data))
    path, q = parse_signed(got["url"])
    service.put_blob(path, int(q["expires"]), int(q["max"]), q["sig"], data)
    return got["upload_id"]


def post_photo(service, user_id: int, data: bytes, caption: str = "", key: str | None = None) -> int:
    """Upload and create a post; returns the post id (as an int)."""
    upload_id = upload(service, user_id, data)
    view, _ = service.create_post(user_id, upload_id, caption, key)
    return int(view["post_id"])

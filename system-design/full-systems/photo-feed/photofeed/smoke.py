"""``make run-all`` part 2: a real smoke check of a running server (stdlib HTTP client only).

``python -m photofeed.smoke http://127.0.0.1:18146`` walks one post through
the whole system and exits non-zero on the first thing that is wrong:

1. creates ``ann`` (author), ``ben`` (follower) and ``cat`` (follows, then is
   blocked by ann); usernames get a random suffix so a rerun never collides;
2. asks for a pre-signed upload URL, PUTs a photo to it, creates the post with
   an ``Idempotency-Key`` (202) and retries it (200, same post id);
3. waits up to 10 s for the background workers to make the post ``ready``;
4. requires ben's feed to hold the post exactly once and cat's feed and
   ``GET /posts/{id}`` to hide it (404);
5. fetches the feed variant twice through the CDN (MISS, then HIT) and checks
   the bytes are a stripped, resized image;
6. likes it as ben and reads back ``like_count`` 1 for ben;
7. requires ``/metrics`` to count the created post, the duplicate request and
   the like.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import secrets
import sys
import time
import urllib.error
import urllib.request
from typing import Any

from photofeed.client import parse_signed, sample_photo
from photofeed.media import decode_image


class SmokeFailure(Exception):
    """One check failed; the message says which."""


def _call(base: str, method: str, path: str, body: Any = None, raw: bytes | None = None,
          headers: dict | None = None) -> tuple[int, bytes, dict]:
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    req = urllib.request.Request(base + path, data=data, method=method, headers=dict(headers or {}))
    if body is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status, resp.read(), dict(resp.headers)
    except urllib.error.HTTPError as e:
        return e.code, e.read(), dict(e.headers)


def _json(base: str, method: str, path: str, body: Any = None, expect: int = 200, **kw) -> dict:
    status, data, _ = _call(base, method, path, body, **kw)
    if status != expect:
        raise SmokeFailure(f"{method} {path} answered {status}, wanted {expect}: {data[:200]!r}")
    return json.loads(data)


def check(base: str) -> list[str]:
    """Run every step against ``base``; returns one line per passed step."""
    done: list[str] = []
    tag = secrets.token_hex(3)
    ann = _json(base, "POST", "/users", {"username": f"ann_{tag}"}, 201)["user_id"]
    ben = _json(base, "POST", "/users", {"username": f"ben_{tag}"}, 201)["user_id"]
    cat = _json(base, "POST", "/users", {"username": f"cat_{tag}"}, 201)["user_id"]
    for follower in (ben, cat):
        _json(base, "POST", "/follows", {"follower_id": follower, "followee_id": ann})
    _json(base, "POST", "/blocks", {"blocker_id": ann, "blocked_id": cat})
    done.append("created ann, ben and cat; ben and cat follow ann; ann blocks cat")

    photo = sample_photo(f"smoke-{tag}")
    up = _json(base, "POST", "/uploads", {"user_id": ann, "size_bytes": len(photo)}, 201)
    path, q = parse_signed(up["url"])
    bad = ("1" if q["sig"][0] == "0" else "0") + q["sig"][1:]
    status, _, _ = _call(base, "PUT", f"{path}?expires={q['expires']}&max={q['max']}&sig={bad}", raw=photo)
    if status != 403:
        raise SmokeFailure(f"a PUT with a tampered signature answered {status}, wanted 403")
    _json(base, "PUT", f"{path}?expires={q['expires']}&max={q['max']}&sig={q['sig']}", raw=photo)
    key = {"Idempotency-Key": f"smoke-{tag}"}
    body = {"user_id": ann, "upload_id": up["upload_id"], "caption": "smoke"}
    first = _json(base, "POST", "/posts", body, 202, headers=key)
    retry = _json(base, "POST", "/posts", body, 200, headers=key)
    if retry["post_id"] != first["post_id"] or first["status"] != "processing":
        raise SmokeFailure(f"the retried POST /posts gave {retry['post_id']}, first {first['post_id']}")
    post_id = first["post_id"]
    done.append(f"uploaded to the pre-signed URL (tampered one refused), post {post_id} is processing, "
                "the retry returned the same post")

    deadline = time.monotonic() + 10
    while True:
        view = _json(base, "GET", f"/posts/{post_id}?viewer_id={ann}")
        if view["status"] == "ready":
            break
        if time.monotonic() > deadline:
            raise SmokeFailure(f"post {post_id} still '{view['status']}' after 10 s")
        time.sleep(0.05)
    done.append("the workers made the post ready")

    for _ in range(100):  # fan-out runs after processing; give it the same budget
        feed = _json(base, "GET", f"/feed?viewer_id={ben}&limit=50")
        ids = [p["post_id"] for p in feed["posts"]]
        if post_id in ids:
            break
        time.sleep(0.1)
    if ids.count(post_id) != 1:
        raise SmokeFailure(f"ben's feed holds post {post_id} {ids.count(post_id)} times, wanted once")
    cat_ids = [p["post_id"] for p in _json(base, "GET", f"/feed?viewer_id={cat}&limit=50")["posts"]]
    if post_id in cat_ids:
        raise SmokeFailure("cat (blocked) sees the post in the feed")
    _json(base, "GET", f"/posts/{post_id}?viewer_id={cat}", expect=404)
    done.append("ben's feed holds the post exactly once; cat (blocked) sees it neither in the feed nor by id")

    url = next(p for p in feed["posts"] if p["post_id"] == post_id)["media"]["feed"]
    mpath, mq = parse_signed(url)
    got = []
    for _ in range(2):
        status, data, headers = _call(base, "GET", f"{mpath}?expires={mq['expires']}&sig={mq['sig']}",
                                      headers={"X-Client": "smoke"})
        if status != 200:
            raise SmokeFailure(f"GET {mpath} answered {status}")
        got.append(headers.get("X-Cache"))
    img = decode_image(data)
    if got != ["MISS", "HIT"] or img.metadata or (img.width, img.height) != (1080, 810):
        raise SmokeFailure(f"CDN gave {got}, image {img.width}x{img.height} metadata {img.metadata}")
    done.append("the feed variant came through the CDN (MISS then HIT), 1080x810 with no metadata")

    _json(base, "POST", f"/posts/{post_id}/likes", {"user_id": ben})
    view = _json(base, "GET", f"/posts/{post_id}?viewer_id={ben}")
    if view["like_count"] != 1 or not view["liked_by_viewer"]:
        raise SmokeFailure(f"after ben's like the post shows {view['like_count']} likes for ben")
    done.append("ben liked it and reads like_count 1 (read your own like)")

    status, text, _ = _call(base, "GET", "/metrics")
    lines = text.decode().splitlines()
    for prefix in ('photo_posts_total{result="created"} ', 'photo_posts_total{result="duplicate_request"} ',
                   'likes_total{result="changed"} '):
        row = next((ln for ln in lines if ln.startswith(prefix)), None)
        if row is None or float(row.split()[-1]) < 1:
            raise SmokeFailure(f"/metrics has no {prefix.strip()} of at least 1")
    done.append("/metrics counts the created post, the duplicate request and the like")
    return done


def main(argv: list[str]) -> int:
    """Run the checks against ``argv[0]`` (default the lesson port)."""
    base = (argv[0] if argv else "http://127.0.0.1:18146").rstrip("/")
    try:
        for line in check(base):
            print(f"  ok  {line}")
    except (SmokeFailure, OSError, KeyError, ValueError, StopIteration) as e:
        print(f"run-all: smoke check failed: {type(e).__name__}: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))

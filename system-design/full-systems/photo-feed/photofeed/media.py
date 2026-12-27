"""Media: a tiny image format, pre-signed URLs, the object store, variants and the CDN.

No image library is allowed (standard library only), so photos use a small
placeholder format that keeps what matters for the system design:

``PFIMG1`` | width (4 bytes) | height (4 bytes) | metadata length (4 bytes) | metadata JSON | pixel bytes

* The **metadata** stands for EXIF: GPS position, camera, capture time,
  orientation. Variants apply the orientation and drop everything else, so
  a photo never leaks where it was taken.
* The **content hash** is SHA-256 of the dimensions, the pixel bytes and the
  orientation, *not* of the rest of the metadata, so the same photo uploaded
  twice (even with another GPS position) is stored and resized once
  (content-addressed dedupe). The orientation counts because the same pixels
  turned by 90 degrees are another picture with other variants.
* **Sizes** are modelled: a variant's stored bytes are
  ``width x height x bytes_per_pixel`` (JPEG-like 0.18 to 0.4 bytes per
  pixel); the object itself holds a short deterministic payload so tests and
  the HTTP run stay small. Capacity planning uses the modelled bytes.

Pre-signed URLs let the client upload straight to object storage and read
from the CDN without the API servers in the byte path: the API signs
``method, path, expiry`` with HMAC-SHA256, and storage or the edge checks the
signature and the expiry. Nothing else is needed to authorise the request.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import hmac
import json
import math
import struct
import threading
from collections import OrderedDict
from dataclasses import dataclass

MAGIC = b"PFIMG1"

#: name -> (target size, bytes per pixel of the modelled JPEG)
VARIANTS: dict[str, tuple[int, float]] = {"thumb": (150, 0.40), "feed": (1080, 0.20), "full": (2048, 0.18)}

#: The bytes per pixel of a phone camera original (about 3 MB for 12 megapixels).
ORIGINAL_BYTES_PER_PIXEL = 0.25

#: Longest metadata accepted (a JPEG holds its EXIF block in one segment of at most 64 KB too).
MAX_METADATA = 65_536

#: Metadata keys kept after stripping (none: orientation is applied, then dropped).
KEPT_METADATA: tuple[str, ...] = ()


class CorruptImage(ValueError):
    """The upload is not a valid image (a permanent error: retrying cannot fix it)."""


@dataclass(frozen=True)
class Image:
    """A decoded placeholder image."""

    width: int
    height: int
    metadata: dict
    pixels: bytes


def encode_image(width: int, height: int, metadata: dict | None = None, pixels: bytes = b"") -> bytes:
    """Serialise an image (what a client uploads)."""
    meta = json.dumps(metadata or {}, sort_keys=True, separators=(",", ":")).encode()
    return MAGIC + struct.pack(">III", width, height, len(meta)) + meta + pixels


def decode_image(data: bytes) -> Image:
    """Parse an upload; raise :class:`CorruptImage` for anything that is not a valid image."""
    if len(data) < len(MAGIC) + 12 or not data.startswith(MAGIC):
        raise CorruptImage("not a PFIMG1 file")
    width, height, mlen = struct.unpack(">III", data[len(MAGIC):len(MAGIC) + 12])
    start = len(MAGIC) + 12
    if not (1 <= width <= 20_000 and 1 <= height <= 20_000) or start + mlen > len(data):
        raise CorruptImage("bad dimensions or truncated metadata")
    if mlen > MAX_METADATA:
        raise CorruptImage("metadata too long")
    try:
        meta = json.loads(data[start:start + mlen] or b"{}")
    except (ValueError, RecursionError):  # RecursionError: thousands of nested lists, sent to break the parser
        raise CorruptImage("metadata is not JSON") from None
    if not isinstance(meta, dict):
        raise CorruptImage("metadata is not an object")
    return Image(width, height, meta, data[start + mlen:])


def orientation(img: Image) -> int:
    """The EXIF-like orientation, 1 (upright) to 8; anything else counts as 1."""
    o = img.metadata.get("orientation")
    return o if type(o) is int and 1 <= o <= 8 else 1


def content_hash(img: Image) -> str:
    """SHA-256 of what the viewer sees (dimensions, pixels, orientation), ignoring other metadata."""
    h = hashlib.sha256()
    h.update(struct.pack(">II", img.width, img.height))
    h.update(img.pixels)
    if orientation(img) == 1:
        return h.hexdigest()
    return hashlib.sha256(f"orientation {orientation(img)} of {h.hexdigest()}".encode()).hexdigest()


def oriented(img: Image) -> tuple[int, int]:
    """Width and height after applying the EXIF-like orientation (5 to 8 swap the two sides)."""
    if orientation(img) >= 5:
        return img.height, img.width
    return img.width, img.height


def variant_dims(width: int, height: int, name: str) -> tuple[int, int]:
    """Target dimensions of a variant (never upscaled).

    * ``thumb``: a centred square crop, 150 x 150 (smaller if the photo is).
    * ``feed``: 1080 wide, aspect ratio clamped between 1.91:1 landscape and
      4:5 portrait (the rest is cropped), as feed layouts do.
    * ``full``: the longest edge at most 2048.
    """
    target, _ = VARIANTS[name]
    if name == "thumb":
        side = min(target, width, height)
        return side, side
    if name == "feed":
        w = min(target, width)
        ratio = min(max(height / width, 1 / 1.91), 1.25)
        return w, max(1, round(w * ratio))
    scale = min(1.0, target / max(width, height))
    return max(1, round(width * scale)), max(1, round(height * scale))


def modelled_bytes(width: int, height: int, name: str | None) -> int:
    """Stored size of a JPEG-like image (``name`` None = the camera original)."""
    bpp = ORIGINAL_BYTES_PER_PIXEL if name is None else VARIANTS[name][1]
    return math.ceil(width * height * bpp)


def make_variant(img: Image, chash: str, name: str) -> tuple[bytes, int, tuple[int, int]]:
    """Build one variant: (object bytes with metadata stripped, modelled bytes, dims)."""
    w, h = variant_dims(*oriented(img), name)
    kept = {k: img.metadata[k] for k in KEPT_METADATA if k in img.metadata}
    payload = hashlib.sha256(f"{chash}/{name}".encode()).digest() * 4  # 128 deterministic bytes
    return encode_image(w, h, kept, payload), modelled_bytes(w, h, name), (w, h)


class Signer:
    """HMAC-SHA256 signatures for pre-signed upload and media URLs."""

    def __init__(self, secret: bytes = b"lesson-secret-rotate-me") -> None:
        """Keep the secret (in production: a KMS key, rotated, two keys valid during rotation)."""
        if not secret:
            raise ValueError("an empty secret would let everybody sign URLs")
        self._secret = secret

    def sign(self, method: str, path: str, expires_ms: int, extra: str = "") -> str:
        """The signature over method, path, expiry and any extra constraint (max upload size)."""
        msg = f"{method}\n{path}\n{expires_ms}\n{extra}".encode()
        return hmac.new(self._secret, msg, hashlib.sha256).hexdigest()[:32]

    def verify(self, method: str, path: str, expires_ms: int, sig: str, now_ms: int, extra: str = "") -> str:
        """``"ok"``, ``"expired"`` or ``"bad_signature"`` (constant-time compare)."""
        # compared as bytes: compare_digest refuses text that is not ASCII
        given = (sig or "").encode("utf-8", "replace")
        if not hmac.compare_digest(self.sign(method, path, expires_ms, extra).encode(), given):
            return "bad_signature"
        if now_ms > expires_ms:
            return "expired"
        return "ok"


class ObjectStore:
    """A bucket: key -> bytes plus the modelled size. Thread-safe."""

    def __init__(self) -> None:
        """Start empty."""
        self._objects: dict[str, tuple[bytes, int]] = {}
        self._lock = threading.Lock()
        self.puts = 0
        self.gets = 0

    def put(self, key: str, data: bytes, modelled: int | None = None) -> str:
        """Store (overwrite) an object; returns its ETag (SHA-256). Overwrites are idempotent retries."""
        with self._lock:
            self._objects[key] = (data, len(data) if modelled is None else modelled)
            self.puts += 1
        return hashlib.sha256(data).hexdigest()

    def get(self, key: str) -> bytes | None:
        """The object's bytes, or None."""
        with self._lock:
            self.gets += 1
            got = self._objects.get(key)
        return got[0] if got else None

    def size(self, key: str) -> int:
        """Modelled size of an object (0 if missing)."""
        with self._lock:
            got = self._objects.get(key)
        return got[1] if got else 0

    def delete(self, key: str) -> bool:
        """Remove an object; True if it existed."""
        with self._lock:
            return self._objects.pop(key, None) is not None

    def exists(self, key: str) -> bool:
        """True if the key is stored."""
        with self._lock:
            return key in self._objects

    def keys(self, prefix: str = "") -> list[str]:
        """Sorted keys under ``prefix``."""
        with self._lock:
            return sorted(k for k in self._objects if k.startswith(prefix))

    def modelled_total(self, prefix: str = "") -> int:
        """Sum of modelled sizes under ``prefix``."""
        with self._lock:
            return sum(m for k, (_, m) in self._objects.items() if k.startswith(prefix))


class EdgeCache:
    """One CDN edge: an LRU bounded by bytes."""

    def __init__(self, name: str, capacity_bytes: int) -> None:
        """An empty cache of ``capacity_bytes``."""
        self.name = name
        self.capacity = capacity_bytes
        self.used = 0
        self._lru: OrderedDict[str, tuple[bytes, int]] = OrderedDict()
        self.hits = self.misses = self.evictions = 0

    def get(self, key: str) -> tuple[bytes, int] | None:
        """A cached object (and refresh its recency), or None."""
        got = self._lru.get(key)
        if got is None:
            self.misses += 1
            return None
        self._lru.move_to_end(key)
        self.hits += 1
        return got

    def put(self, key: str, data: bytes, size: int) -> None:
        """Insert, evicting the least recently used objects to stay under capacity."""
        if size > self.capacity:
            return
        if key in self._lru:
            self.used -= self._lru.pop(key)[1]
        self._lru[key] = (data, size)
        self.used += size
        while self.used > self.capacity:
            _, (_, s) = self._lru.popitem(last=False)
            self.used -= s
            self.evictions += 1

    def purge_prefix(self, path: str) -> int:
        """Drop every key for ``path`` (with or without a query string); returns how many."""
        doomed = [k for k in self._lru if k == path or k.startswith(path + "?")]
        for k in doomed:
            self.used -= self._lru.pop(k)[1]
        return len(doomed)


class Cdn:
    """Edges in front of the object store; signed URLs; purge on delete. Thread-safe.

    ``key_includes_query`` reproduces a classic mistake: the cache key is the
    full URL, signature and expiry included, so every viewer's URL is a
    different object to the edge and the hit ratio collapses. The fix keys
    on the path only and checks the signature before serving.
    ``bucket_ms`` rounds expiry up to a bucket, so viewers in the same bucket
    get byte-identical URLs (browser and proxy caches share them too).
    """

    def __init__(self, store: ObjectStore, signer: Signer, edges: tuple[str, ...] = ("edge-a", "edge-b"),
                 capacity_bytes: int = 64_000_000, ttl_ms: int = 3_600_000, bucket_ms: int = 600_000,
                 key_includes_query: bool = False) -> None:
        """Create ``edges`` with ``capacity_bytes`` each."""
        self.store = store
        self.signer = signer
        self.edges = {name: EdgeCache(name, capacity_bytes) for name in edges}
        self.ttl_ms = ttl_ms
        self.bucket_ms = bucket_ms
        self.key_includes_query = key_includes_query
        self.origin_fetches = 0
        self.origin_bytes = 0
        self.bytes_served = 0
        self.purges = 0
        self.denied = 0
        self._lock = threading.Lock()

    @staticmethod
    def path_for(chash: str, variant: str) -> str:
        """Public path of a variant (immutable: content-addressed)."""
        return f"/media/{chash}/{variant}"

    def signed_url(self, path: str, now_ms: int) -> str:
        """``path?expires=..&sig=..``; expiry is at least ``ttl_ms`` away, rounded up to the bucket."""
        expires = now_ms + self.ttl_ms
        if self.bucket_ms:
            expires = -(-expires // self.bucket_ms) * self.bucket_ms
        return f"{path}?expires={expires}&sig={self.signer.sign('GET', path, expires)}"

    def edge_for(self, client: str) -> str:
        """The edge a client is routed to (by a stable hash, as anycast or DNS would)."""
        names = sorted(self.edges)
        return names[int(hashlib.blake2b(client.encode(), digest_size=4).hexdigest(), 16) % len(names)]

    def get(self, edge: str, path: str, expires_ms: int, sig: str, now_ms: int) -> tuple[int, bytes, str]:
        """Serve a GET at ``edge``: (status, bytes, ``HIT``/``MISS``/``DENIED``)."""
        verdict = self.signer.verify("GET", path, expires_ms, sig, now_ms)
        with self._lock:
            if verdict != "ok":
                self.denied += 1
                return (403, b"", "DENIED")
            cache = self.edges[edge]
            key = f"{path}?expires={expires_ms}&sig={sig}" if self.key_includes_query else path
            got = cache.get(key)
            if got is not None:
                self.bytes_served += got[1]
                return 200, got[0], "HIT"
            okey = path.lstrip("/")
            data = self.store.get(okey)
            if data is None:
                return 404, b"", "MISS"
            size = self.store.size(okey)
            self.origin_fetches += 1
            self.origin_bytes += size
            self.bytes_served += size
            cache.put(key, data, size)
            return 200, data, "MISS"

    def purge(self, path: str) -> int:
        """Invalidate ``path`` on every edge (on delete); returns entries dropped."""
        with self._lock:
            self.purges += 1
            return sum(e.purge_prefix(path) for e in self.edges.values())

    def hit_ratio(self) -> float:
        """Hits / (hits + misses) over every edge."""
        with self._lock:
            hits = sum(e.hits for e in self.edges.values())
            total = hits + sum(e.misses for e in self.edges.values())
        return hits / total if total else 0.0

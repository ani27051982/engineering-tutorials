"""Request fingerprints: is this retry really the same request?

An idempotency key says "this is the same operation as before". The server
must not take the client's word for it: a client that reuses a key for a
different transfer (a bug, or a key built from a too coarse value such as the
order id) would otherwise get the *first* transfer's answer and believe the
second one happened. So the server stores a fingerprint of the request with
the key and compares it on every retry. Same key and different fingerprint
is answered with 422 and nothing runs.

The fingerprint is a SHA-256 over the method, the path and the body in a
canonical form (keys sorted, no spaces). Canonical, not the raw bytes: a
client library that re-serialises the body on retry may change the key order
or the spacing, and that must still count as the same request
(``test_fingerprint_ignores_json_key_order_and_spacing``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import json
from typing import Any


def canonical_json(value: Any) -> bytes:
    """Deterministic JSON bytes: sorted keys, no whitespace, UTF-8, no NaN."""
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False,
                      allow_nan=False).encode("utf-8")


def fingerprint(method: str, path: str, body: Any) -> str:
    """SHA-256 hex digest of ``METHOD path canonical-body``."""
    digest = hashlib.sha256()
    digest.update(method.upper().encode())
    digest.update(b" ")
    digest.update(path.encode())
    digest.update(b"\n")
    digest.update(canonical_json(body))
    return digest.hexdigest()

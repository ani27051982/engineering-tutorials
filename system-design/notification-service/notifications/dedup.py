"""Example 3: deduplication with idempotency keys.

Networks fail after the work is done: the caller sends "notify order 42
shipped", the service queues it, the response is lost, the caller retries,
and the customer gets two texts. The fix is an *idempotency key*: the caller
picks one key per logical notification (``"order-42-shipped"``) and sends it
with every retry. The first request does the work and stores
``key -> notification id``; any repeat within the retention window returns the
original result and does nothing.

Two details make it safe:

* The key is stored with a *fingerprint* of the request. The same key with a
  different body is a caller bug (two different notifications sharing a key),
  so it is rejected with :class:`IdempotencyConflict` (HTTP 409) instead of
  silently returning the first result.
* Keys expire after ``ttl_ms`` (a day by default), which bounds memory:
  every new key first sweeps out the expired ones. A retry older than that is
  treated as new. Clients retry within seconds or minutes, so the window only
  needs to be longer than any retry loop.

The check and the remember must be atomic, or two concurrent retries both see
"new" and both send; the service holds its lock across both.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import json
from dataclasses import dataclass

from notifications.clock import Clock

DAY_MS = 24 * 60 * 60 * 1_000


class IdempotencyConflict(Exception):
    """The key was already used for a different request."""


def fingerprint(request: dict) -> str:
    """Stable hash of a request body (key order does not matter)."""
    return hashlib.sha256(json.dumps(request, sort_keys=True, default=str).encode()).hexdigest()


@dataclass
class _Entry:
    fingerprint: str
    notification_id: str
    expires_at: int


class IdempotencyStore:
    """``key -> (fingerprint, notification id)`` with expiry. Not locked: callers lock."""

    def __init__(self, clock: Clock, ttl_ms: int = DAY_MS) -> None:
        """Remember keys for ``ttl_ms``."""
        if ttl_ms < 1:
            raise ValueError("ttl_ms must be positive")
        self.clock = clock
        self.ttl_ms = ttl_ms
        self._entries: dict[str, _Entry] = {}  # oldest first: every key has the same TTL

    def lookup(self, key: str, request_fingerprint: str) -> str | None:
        """The notification id already created for ``key``, or None if the key is new (or expired).

        Raises :class:`IdempotencyConflict` if the key was used for a different request.
        """
        entry = self._entries.get(key)
        if entry is None:
            return None
        if self.clock.now_ms() >= entry.expires_at:
            del self._entries[key]
            return None
        if entry.fingerprint != request_fingerprint:
            raise IdempotencyConflict(f"idempotency key {key!r} was used for a different request")
        return entry.notification_id

    def remember(self, key: str, request_fingerprint: str, notification_id: str) -> None:
        """Store the result of the first request with this key, after dropping what has expired."""
        self.purge_expired()
        self._entries.pop(key, None)  # a key stored again belongs at the end
        self._entries[key] = _Entry(request_fingerprint, notification_id, self.clock.now_ms() + self.ttl_ms)

    def purge_expired(self) -> int:
        """Drop expired keys; return how many. Stops at the first live one, so it costs only what it drops."""
        now = self.clock.now_ms()
        expired = []
        for k, e in self._entries.items():
            if now < e.expires_at:
                break
            expired.append(k)
        for k in expired:
            del self._entries[k]
        return len(expired)

    def __len__(self) -> int:
        return len(self._entries)

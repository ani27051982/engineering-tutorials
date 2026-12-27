"""Delivery receipts and an exactly-once *user-visible* effect.

"Sent" in examples 1 to 5 means "a provider accepted it". Whether the phone
or inbox actually got it arrives later, as a **delivery receipt**: the
provider calls our webhook (Twilio status callbacks, SendGrid event webhook,
SES notifications through SNS). Receipts are messages like any other, so they
arrive late, twice, and out of order: "delivered" can overtake "sent".

:class:`ReceiptTracker` keeps one status per *dedup key* and is built so the
order and the number of callbacks do not matter:

* **Monotonic merge.** Each status has a rank (``accepted`` 1, ``sent`` 2,
  ``delivered`` / ``failed`` / ``bounced`` 3, ``read`` 4). A callback only
  replaces the stored status if ``(rank, provider event time, status name)``
  is larger, so a late "sent" never overwrites "delivered", and the name
  settles "delivered" against "failed" at the same time the same way on every
  replica. The merge is commutative,
  associative and idempotent (a join on a lattice, the idea behind CRDTs):
  any order and any number of repeats converge to the same state. The
  ``merge="last"`` mode shows the anomaly the rule prevents (last writer
  wins: a late "sent" makes a delivered message look stuck).
* **Idempotent by callback id.** A repeated callback id of the same provider
  is counted and ignored, so it never re-triggers side effects (analytics, a
  "delivered" event to the product). Two providers may use the same id.
* **Callbacks that beat the send record.** A fast provider can call back
  before our worker has stored the provider's message id. Such callbacks
  are parked and applied as soon as the send is registered, instead of
  being dropped as "unknown".
* **Bounded side tables.** Anyone who can reach the webhook can post ids that
  never match, so the parked callbacks and the remembered callback ids have a
  maximum; the oldest go first. A forgotten callback id does no harm: the
  merge then answers "stale" instead of "duplicate".

**Exactly-once user-visible effect.** Queues and workers give *at least
once*: a worker that crashes after the provider accepted, but before it
acknowledged the job, sends again after the visibility timeout. Three things
together make the *user* see the message once:

1. a **dedup key** per (notification, channel) or (campaign, batch), sent to
   the provider with every attempt; providers that honour an idempotency
   key or collapse key drop the repeat (:class:`ProviderDedup` models it);
2. an **attempt log written before the call** (which provider, which key), so
   the retry after a crash goes to the *same* provider, where the key works;
3. **reconcile before failover**: after an ambiguous failure (a read timeout:
   the provider may have sent it) the job does not jump to another provider,
   whose dedup table has never seen the key. It retries the same provider
   once; if that fails too, it waits up to a reconcile window for a receipt
   and only then fails over.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from dataclasses import dataclass, field

RANK = {"accepted": 1, "sent": 2, "delivered": 3, "failed": 3, "bounced": 3, "read": 4}
TERMINAL = frozenset({"delivered", "failed", "bounced", "read"})


def dedup_key(notification_id: str, channel: str) -> str:
    """The key that identifies one user-visible message: one per notification and channel."""
    return f"{notification_id}:{channel}"


@dataclass
class Receipt:
    """What we know about one dedup key."""

    dedup_key: str
    provider: str
    provider_message_id: str
    status: str = "accepted"
    event_at: float = 0.0
    callbacks: int = 0
    history: list[str] = field(default_factory=list)

    def as_dict(self) -> dict:
        """JSON-friendly form."""
        return {"dedup_key": self.dedup_key, "provider": self.provider,
                "provider_message_id": self.provider_message_id, "status": self.status,
                "event_at": self.event_at, "callbacks": self.callbacks, "history": list(self.history)}


class ReceiptTracker:
    """Status per dedup key from provider callbacks: idempotent, order-independent. Thread-safe."""

    def __init__(self, merge: str = "max", max_parked: int = 10_000, max_callback_ids: int = 100_000) -> None:
        """``merge="max"`` (the fix) or ``"last"`` (last writer wins, to show the anomaly)."""
        if merge not in ("max", "last"):
            raise ValueError("merge is 'max' or 'last'")
        self.merge = merge
        self.max_parked = max_parked
        self.max_callback_ids = max_callback_ids
        self._by_key: dict[str, Receipt] = {}
        self._by_provider_id: dict[tuple[str, str], str] = {}
        self._seen_callbacks: dict[tuple[str, str], None] = {}  # (provider, callback id), oldest first
        self._parked: dict[tuple[str, str], list[tuple[str, float]]] = {}  # oldest message id first
        self._parked_count = 0
        self._lock = threading.Lock()
        self.counts = {"applied": 0, "duplicate": 0, "stale": 0, "parked": 0}

    def register_send(self, key: str, provider: str, provider_message_id: str, at: float) -> Receipt:
        """The provider accepted ``key`` as ``provider_message_id``; apply any parked callbacks."""
        with self._lock:
            rec = self._by_key.get(key)
            if rec is None:
                rec = self._by_key[key] = Receipt(key, provider, provider_message_id, "accepted", at)
                rec.history.append("accepted")
            self._by_provider_id[(provider, provider_message_id)] = key
            parked = self._parked.pop((provider, provider_message_id), [])
            self._parked_count -= len(parked)
            for status, event_at in parked:
                self._apply(rec, status, event_at)
            return rec

    def on_callback(self, provider: str, provider_message_id: str, status: str, event_at: float,
                    callback_id: str | None = None, key: str | None = None) -> str:
        """Apply one webhook call; return ``applied``, ``duplicate``, ``stale`` or ``parked``.

        ``key`` is our dedup key when the provider echoes it back (we put it in
        the callback URL or the provider's custom arguments). It lets a receipt
        for a send we never recorded (the worker crashed, or the response timed
        out) still be matched, which is what reconciliation relies on.
        """
        if status not in RANK:
            raise ValueError(f"unknown receipt status {status!r}")
        with self._lock:
            if callback_id is not None:
                if (provider, callback_id) in self._seen_callbacks:
                    self.counts["duplicate"] += 1
                    return "duplicate"
                self._seen_callbacks[(provider, callback_id)] = None
                if len(self._seen_callbacks) > self.max_callback_ids:
                    del self._seen_callbacks[next(iter(self._seen_callbacks))]
            known = self._by_provider_id.get((provider, provider_message_id))
            if known is None and key is not None:
                rec = self._by_key.get(key)
                if rec is None:
                    rec = self._by_key[key] = Receipt(key, provider, provider_message_id, "accepted", event_at)
                    rec.history.append("accepted")
                self._by_provider_id[(provider, provider_message_id)] = key
                known = key
            key = known
            if key is None:
                self._parked.setdefault((provider, provider_message_id), []).append((status, event_at))
                self._parked_count += 1
                while self._parked_count > self.max_parked:
                    self._parked_count -= len(self._parked.pop(next(iter(self._parked))))
                self.counts["parked"] += 1
                return "parked"
            return self._apply(self._by_key[key], status, event_at)

    def _apply(self, rec: Receipt, status: str, event_at: float) -> str:
        rec.callbacks += 1
        newer = (RANK[status], event_at, status) > (RANK[rec.status], rec.event_at, rec.status)
        if self.merge == "last" or newer:
            rec.status, rec.event_at = status, event_at
            rec.history.append(status)
            self.counts["applied"] += 1
            return "applied"
        self.counts["stale"] += 1
        return "stale"

    def get(self, key: str) -> Receipt | None:
        """The receipt for ``key``, or None if the provider never accepted it."""
        with self._lock:
            return self._by_key.get(key)

    def status(self, key: str) -> str | None:
        """Current status of ``key`` (None if unknown)."""
        rec = self.get(key)
        return rec.status if rec else None

    def reached_user(self, key: str) -> bool:
        """True once a receipt says the message was sent on or delivered (used to reconcile)."""
        return self.status(key) in ("sent", "delivered", "read")

    def by_status(self) -> dict[str, int]:
        """Number of keys in each status."""
        with self._lock:
            out: dict[str, int] = {}
            for rec in self._by_key.values():
                out[rec.status] = out.get(rec.status, 0) + 1
            return out

    def __len__(self) -> int:
        with self._lock:
            return len(self._by_key)


class ProviderDedup:
    """A provider's idempotency table: a repeated key within ``ttl_ms`` returns the first message id."""

    def __init__(self, ttl_ms: float = 24 * 3_600_000) -> None:
        """Keys are remembered for ``ttl_ms``."""
        self.ttl_ms = ttl_ms
        self._seen: dict[str, tuple[str, float]] = {}
        self.hits = 0

    def check(self, key: str, now: float) -> str | None:
        """The message id already created for ``key``, or None if it is new (or expired)."""
        entry = self._seen.get(key)
        if entry is None or now - entry[1] >= self.ttl_ms:
            return None
        self.hits += 1
        return entry[0]

    def remember(self, key: str, message_id: str, now: float) -> None:
        """Store the first acceptance of ``key``."""
        self._seen[key] = (message_id, now)

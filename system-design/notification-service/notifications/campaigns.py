"""Broadcast fan-out to millions: batching, a throttled send rate and priority lanes.

A marketing campaign ("20% off this weekend") goes to an audience of a
million users. Accepting it is one request; delivering it is a million
messages, and they must not get in the way of a login code sent at the same
moment. Four ideas keep that safe:

* **Cursor-based fan-out in batches.** :class:`CampaignFanout` walks the
  audience in id order and emits batches (500 recipients here: FCM and email
  APIs accept a few hundred to a thousand recipients per request). After each
  batch is queued it checkpoints the cursor, so a fan-out worker that crashes
  resumes where it stopped instead of starting over. A batch re-emitted after
  a crash keeps its dedup key (``campaign:batch-index``), so it cannot reach
  anyone twice. Opt-outs are applied per batch at fan-out time, and again at
  delivery for transactional traffic (example 2).
* **A throttled send rate.** A :class:`TokenBucket` releases recipients at
  the campaign's rate (for example 20,000 per second), smoothing the load on
  workers and providers. :class:`AimdRate` adapts it the way TCP does: halve
  the rate on a 429 from a provider, add a little back every second without
  one. The campaign therefore finds the provider's real limit instead of
  hammering it. Backpressure tops it off: the fan-out pauses while the bulk
  queue already holds enough work.
* **Priority lanes.** Transactional traffic (OTPs, receipts, order updates)
  and bulk traffic (campaigns, digests) go to separate queues
  (:data:`TRANSACTIONAL`, :data:`BULK`). Workers always take transactional
  work first, and bulk may hold at most a share of each worker's slots and of
  each provider's concurrency (:mod:`notifications.providers`), so an OTP
  never waits behind a 200 ms batch call for a free slot.
* **Sizing the batch.** Bigger batches mean fewer requests (a million users
  at 500 per batch is 2,000 requests) but a slower request and a bigger unit
  to retry. A failed batch is retried as a whole under its dedup key.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from dataclasses import dataclass

TRANSACTIONAL = "transactional"
BULK = "bulk"
LANES = (TRANSACTIONAL, BULK)


#: Tokens refilled after "exactly" the advertised wait can come out a hair short in floating point
#: (499.99999999 of 500). Without a tolerance the caller waits again for 1e-13 ms, which on a
#: virtual clock is the same instant: an endless loop. A billionth of a token is close enough.
EPSILON = 1e-9


class TokenBucket:
    """Tokens refill at ``rate`` per second up to ``burst``; times are virtual milliseconds."""

    def __init__(self, rate_per_s: float, burst: float, now: float = 0.0) -> None:
        """Start full."""
        if rate_per_s <= 0 or burst <= 0:
            raise ValueError("rate and burst must be positive")
        self.rate = rate_per_s
        self.burst = burst
        self._tokens = burst
        self._at = now

    def _refill(self, now: float) -> None:
        if now > self._at:
            self._tokens = min(self.burst, self._tokens + (now - self._at) * self.rate / 1_000)
            self._at = now

    def wait_ms(self, n: float, now: float) -> float:
        """Milliseconds until ``n`` tokens are available (0 if they are now). Does not take them."""
        self._refill(now)
        n = min(n, self.burst)
        return 0.0 if self._tokens >= n - EPSILON else (n - self._tokens) * 1_000 / self.rate

    def take(self, n: float, now: float) -> bool:
        """Take ``n`` tokens if available."""
        self._refill(now)
        n = min(n, self.burst)
        if self._tokens >= n - EPSILON:
            self._tokens = max(0.0, self._tokens - n)
            return True
        return False

    def set_rate(self, rate_per_s: float, now: float) -> None:
        """Change the refill rate from ``now`` on."""
        self._refill(now)
        self.rate = rate_per_s


class AimdRate:
    """Additive increase, multiplicative decrease of a send rate (recipients per second)."""

    def __init__(self, target: float, floor: float, increase_per_s: float, decrease: float = 0.5,
                 hold_ms: float = 1_000) -> None:
        """Start at ``target``; never go below ``floor`` or above ``target``."""
        if not 0 < floor <= target or not 0 < decrease < 1:
            raise ValueError("invalid AIMD settings")
        self.target = target
        self.floor = floor
        self.increase_per_s = increase_per_s
        self.decrease = decrease
        self.hold_ms = hold_ms
        self.rate = target
        self._last_cut = -math.inf
        self._last_tick: float | None = None
        self.cuts = 0

    def on_throttled(self, now: float) -> float:
        """A provider said 429: cut the rate (at most once per ``hold_ms``, one cut per congestion event)."""
        if now - self._last_cut >= self.hold_ms:
            self.rate = max(self.floor, self.rate * self.decrease)
            self._last_cut = now
            self.cuts += 1
        return self.rate

    def tick(self, now: float) -> float:
        """Grow the rate by ``increase_per_s`` per elapsed second since the last tick (after a hold)."""
        if self._last_tick is not None and now - self._last_cut >= self.hold_ms:
            self.rate = min(self.target, self.rate + self.increase_per_s * (now - self._last_tick) / 1_000)
        self._last_tick = now
        return self.rate


@dataclass(frozen=True)
class Campaign:
    """A broadcast: who gets it, in which batches, how fast."""

    campaign_id: str
    audience: int
    batch_size: int = 500
    channel: str = "push"
    category: str = "marketing"
    opt_out_every: int = 50  # model: every 50th user opted out of marketing (2%)

    def __post_init__(self) -> None:
        if self.audience < 0 or self.batch_size < 1 or self.opt_out_every < 1:
            raise ValueError("invalid campaign")

    @property
    def batches(self) -> int:
        """Number of batches for the whole audience."""
        return math.ceil(self.audience / self.batch_size)


@dataclass(frozen=True)
class Batch:
    """One provider request worth of recipients: users ``[first, end)`` minus opt-outs."""

    campaign_id: str
    index: int
    first: int
    end: int
    recipients: int

    @property
    def dedup_key(self) -> str:
        """Stable across fan-out restarts: the same batch always has the same key."""
        return f"{self.campaign_id}:{self.index}"


def _multiples_in(first: int, end: int, k: int) -> int:
    """How many integers in ``[first, end)`` are multiples of ``k``."""
    return (end + k - 1) // k - (first + k - 1) // k


class CampaignFanout:
    """Walks a campaign's audience in batches with a checkpointed cursor."""

    def __init__(self, campaign: Campaign, checkpoint: int = 0) -> None:
        """Resume from batch index ``checkpoint`` (0 for a new campaign)."""
        if not 0 <= checkpoint <= campaign.batches:
            raise ValueError("checkpoint out of range")
        self.campaign = campaign
        self.cursor = checkpoint  # next batch index to emit
        self.checkpoint = checkpoint  # last durably recorded cursor
        self.opted_out = 0

    def done(self) -> bool:
        """True once every batch was emitted."""
        return self.cursor >= self.campaign.batches

    def next_batch(self) -> Batch | None:
        """The next batch (opt-outs removed), or None when the audience is exhausted."""
        if self.done():
            return None
        c = self.campaign
        first = self.cursor * c.batch_size
        end = min(c.audience, first + c.batch_size)
        skipped = _multiples_in(first, end, c.opt_out_every)
        self.opted_out += skipped
        batch = Batch(c.campaign_id, self.cursor, first, end, end - first - skipped)
        self.cursor += 1
        return batch

    def commit(self) -> None:
        """Record the cursor durably (after the batch is safely in the queue)."""
        self.checkpoint = self.cursor

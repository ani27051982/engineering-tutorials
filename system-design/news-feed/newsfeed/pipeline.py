"""The ranking pipeline: candidates, filters, features with a deadline, and graceful degradation.

A production feed read is a pipeline of stages, each with a latency budget:

1. **Candidate generation**: the fan-out strategy returns the newest few
   hundred posts (cheap, bounded).
2. **Filters**: drop posts the reader has already seen (``SeenStore``, an
   impression log). Deleted posts and unfollowed authors were already dropped
   when the cached IDs were hydrated.
3. **Feature fetch**: per-author affinity comes from a *feature store*, a
   separate service. It is the slow, flaky dependency of the read path.
4. **Scoring** and **cursor paging** (examples 4 and 5).

The feature fetch has a **deadline** (``timeout_ms``). If the feature store
does not answer in time, or errors, the page is ranked by recency alone
(``features={}``) and marked ``recency_fallback``: a slightly worse feed now
beats a perfect feed too late. A **circuit breaker** stops calling a feature
store that keeps timing out, so each read stops paying the full timeout
while it is down; after ``cooldown_ms`` one trial call checks whether it is
back, and the other reads keep falling back until that call has answered.

Time here is *virtual*: the feature store reports how long a call took
(from an injected latency function) instead of sleeping, so tests and the
load test are deterministic. The pipeline charges ``min(latency, timeout)``
to the read, which is what a real client with a socket timeout would wait.
So the timeout here interrupts nothing: with a real feature service, set it on
the client's socket.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
import threading
from collections import OrderedDict
from collections.abc import Callable
from dataclasses import dataclass, field

from newsfeed.clock import Clock
from newsfeed.model import Post
from newsfeed.ranking import AffinityStore, FeedRanker, ScoredPost


class FeatureStoreError(Exception):
    """The feature store answered with an error."""


class FeatureStore:
    """Affinity features behind a (simulated) network call.

    ``latency_ms()`` is drawn for every call; with probability ``error_rate``
    the call fails. Both come from seeded randomness, so runs repeat exactly.
    """

    def __init__(
        self,
        affinity: AffinityStore,
        latency_ms: Callable[[], float] | None = None,
        error_rate: float = 0.0,
        seed: int = 0,
    ) -> None:
        """Serve ``affinity``; by default every call takes 0 ms and never fails."""
        self.affinity = affinity
        self.latency_ms = latency_ms or (lambda: 0.0)
        self.error_rate = error_rate
        self._rng = random.Random(seed)
        self.calls = 0

    def fetch(self, reader: str, authors: list[str]) -> tuple[dict[str, int] | None, float]:
        """``(features, latency_ms)``; features is None when the call errored."""
        self.calls += 1
        latency = float(self.latency_ms())
        if self.error_rate and self._rng.random() < self.error_rate:
            return None, latency
        return {a: self.affinity.interactions(reader, a) for a in authors}, latency


class CircuitBreaker:
    """Closed -> open after ``failures`` consecutive failures -> half-open after ``cooldown_ms``.

    Thread-safe: half-open lets *one* caller through as the trial, however
    many ask at the same moment. If that trial never reports its outcome,
    the next one may go out after another ``cooldown_ms``.
    """

    def __init__(self, clock: Clock, failures: int = 5, cooldown_ms: int = 1_000) -> None:
        """Open after ``failures`` consecutive failures; try again after ``cooldown_ms``."""
        if failures < 1 or cooldown_ms < 1:
            raise ValueError("failures and cooldown_ms must be at least 1")
        self.clock = clock
        self.failures = failures
        self.cooldown_ms = cooldown_ms
        self._consecutive = 0
        self._opened_at: int | None = None
        self._trial_at: int | None = None  # when the half-open trial went out, None if there is none
        self._lock = threading.RLock()
        self.opens = 0
        self.short_circuited = 0

    @property
    def state(self) -> str:
        """``closed``, ``open`` or ``half_open``."""
        with self._lock:
            if self._opened_at is None:
                return "closed"
            if self.clock.now_ms() - self._opened_at >= self.cooldown_ms:
                return "half_open"
            return "open"

    def allow(self) -> bool:
        """May a call go out now? (Open: no. Half-open: yes, one trial.)"""
        with self._lock:
            state = self.state
            if state == "closed":
                return True
            now = self.clock.now_ms()
            trial_out = self._trial_at is not None and now - self._trial_at < self.cooldown_ms
            if state == "open" or trial_out:
                self.short_circuited += 1
                return False
            self._trial_at = now
            return True

    def record(self, ok: bool) -> None:
        """Report the outcome of a call that was allowed."""
        with self._lock:
            self._trial_at = None
            if ok:
                self._consecutive = 0
                self._opened_at = None
                return
            self._consecutive += 1
            state = self.state
            if state == "half_open" or (state == "closed" and self._consecutive >= self.failures):
                self.opens += 1  # a failed trial call opens it again for a full cooldown
                self._opened_at = self.clock.now_ms()


class SeenStore:
    """Per-user impression log: which post IDs were served, and when. Bounded per user."""

    def __init__(self, max_per_user: int = 1_000) -> None:
        """Remember the last ``max_per_user`` impressions of each user."""
        if max_per_user < 1:
            raise ValueError("max_per_user must be at least 1")
        self.max_per_user = max_per_user
        self._seen: dict[str, OrderedDict[int, int]] = {}

    def mark(self, user: str, post_ids: list[int], at_ms: int) -> None:
        """Record that ``post_ids`` were shown to ``user`` at ``at_ms`` (first impression wins)."""
        if not post_ids:
            return  # an empty page, perhaps of a name that does not exist: nothing to remember
        log = self._seen.setdefault(user, OrderedDict())
        for pid in post_ids:
            if pid not in log:
                log[pid] = at_ms
                if len(log) > self.max_per_user:
                    log.popitem(last=False)

    def seen_at(self, user: str, post_id: int) -> int | None:
        """When ``user`` first saw ``post_id`` (None if never, or forgotten)."""
        return self._seen.get(user, {}).get(post_id)


@dataclass
class RankResult:
    """What one pass through the pipeline produced."""

    ranked: list[ScoredPost]
    recency_only: bool
    reason: str | None  # None, "timeout", "error", "breaker_open" or "cursor"
    latency_ms: float  # virtual time spent waiting for the feature store
    seen_filtered: int = 0
    stage_counts: dict[str, int] = field(default_factory=dict)


class RankingPipeline:
    """Filters, feature fetch with a deadline and breaker, then scoring."""

    def __init__(
        self,
        ranker: FeedRanker,
        features: FeatureStore | None = None,
        timeout_ms: float | None = 50.0,
        breaker: CircuitBreaker | None = None,
        seen: SeenStore | None = None,
    ) -> None:
        """``timeout_ms`` None waits for the feature store however long it takes (the anti-pattern)."""
        self.ranker = ranker
        self.features = features or FeatureStore(ranker.affinity)
        self.timeout_ms = timeout_ms
        self.breaker = breaker
        self.seen = seen or SeenStore()
        self.fallbacks: dict[str, int] = {}

    def _fetch(self, reader: str, authors: list[str]) -> tuple[dict[str, int] | None, str | None, float]:
        if self.breaker is not None and not self.breaker.allow():
            return None, "breaker_open", 0.0
        values, latency = self.features.fetch(reader, authors)
        if self.timeout_ms is not None and latency > self.timeout_ms:
            values, reason, waited = None, "timeout", self.timeout_ms
        elif values is None:
            reason, waited = "error", latency
        else:
            reason, waited = None, latency
        if self.breaker is not None:
            self.breaker.record(reason is None)
        return values, reason, waited

    def rank(
        self,
        reader: str,
        candidates: list[Post],
        as_of: int,
        hide_seen: bool = False,
        recency_only: bool = False,
    ) -> RankResult:
        """Run the stages over ``candidates``.

        ``hide_seen`` drops posts the reader was shown at or before ``as_of``.
        Using ``as_of`` (frozen by the cursor) keeps paging exact: posts served
        on page 1 are also before page 2's cursor, so dropping them changes
        nothing there. ``recency_only`` (from the cursor) skips the feature
        store so all pages of one scroll use the same order.
        """
        counts = {"candidates": len(candidates)}
        seen_filtered = 0
        if hide_seen:
            kept = []
            for post in candidates:
                at = self.seen.seen_at(reader, post.post_id)
                if at is not None and at <= as_of:
                    seen_filtered += 1
                else:
                    kept.append(post)
            candidates = kept
        counts["after_filters"] = len(candidates)
        if recency_only:
            values, reason, waited = None, "cursor", 0.0
        elif not candidates:
            values, reason, waited = {}, None, 0.0
        else:
            authors = list(dict.fromkeys(p.author for p in candidates))
            values, reason, waited = self._fetch(reader, authors)
        if values is None:
            self.fallbacks[reason] = self.fallbacks.get(reason, 0) + 1
            ranked = self.ranker.rank(reader, candidates, as_of, features={})
        else:
            ranked = self.ranker.rank(reader, candidates, as_of, features=values)
        return RankResult(ranked, values is None, reason, waited, seen_filtered, counts)

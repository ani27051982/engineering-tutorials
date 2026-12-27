"""Serving at scale: prefix-range shards with replicas, blue-green snapshots, and a hedging router.

:mod:`autocomplete.sharding` splits one build into prefix-range shards inside
one process. This module runs them the way a fleet does:

* **Replica groups.** Every shard is served by ``replicas_per_shard``
  :class:`Replica` processes. A replica has two slots, *blue* and *green*:
  one holds the version being served, the other the previous version (for a
  rollback) or the next one (while it loads).
* **Blue-green deploys** (:meth:`ServingCluster.deploy`). A new snapshot is
  validated (:func:`autocomplete.snapshot.validate`), loaded into the idle
  slot of *every* replica (each one verifies its shard's checksum), and only
  then does the cluster flip its one ``serving`` pointer. A rollback
  (:meth:`ServingCluster.rollback`) flips it back, once; nothing is reloaded.
* **Version pinning.** The router reads ``serving`` once per request and
  asks every shard for *that* version, so one answer never mixes two builds.
  Without it (``pin_version=False``, replicas flipping one by one in a
  rolling deploy) a query whose range moved between builds can be missing
  from the merged answer; ``test_rolling_flip_without_version_pinning_loses_a_query_that_moved_shard``
  shows it.
* **The router** (:meth:`ServingCluster.suggest`) asks only the shards whose
  range overlaps the prefix, exactly. Only when that finds nothing (a typo,
  a long-tail query) does it fan out to every shard for one-edit
  corrections, so the expensive scatter-gather is reserved for the requests
  that need it. Corrections therefore only fill an empty answer here, a
  deliberate difference from the single-process :class:`Suggester`.
* **Hedged requests** (:class:`HedgePolicy`). If a replica has not answered
  after the shard's recent p95 latency, the router sends the same request to
  another replica and takes whichever answers first ("The Tail at Scale",
  Dean and Barroso). A budget caps hedges at a few percent of requests, so a
  shard that is slow everywhere does not get its load doubled (a retry storm).
* **Failover and partial answers.** A replica that refuses the connection is
  skipped at once; a shard that does not answer within ``shard_timeout_ms``
  is left out and the answer is marked ``partial`` (the other shards' best
  suggestions are still useful).

Time is whatever the **transport** says: in the HTTP service a call is a
plain function call that reports latency 0, so nothing there is ever hedged or
timed out (a slow call just makes the caller wait), and the shards are asked
one after the other. The load-test simulation passes a transport that models
queueing, slow replicas and network time on a virtual clock, so the same
router code is measured with hedging and timeouts at work.

Rebalancing helpers at the end pick boundaries from *observed traffic* and
give hot ranges more replicas. They are for planning: the simulation prints
what they suggest, and no build or cluster applies it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import threading
from collections import deque
from collections.abc import Callable, Iterable, Mapping
from dataclasses import dataclass, field

from autocomplete.fuzzy import DEFAULT_MIN_LENGTH
from autocomplete.metrics import Histogram
from autocomplete.safety import Blocklist
from autocomplete.sharding import balanced_boundaries, prefix_overlaps
from autocomplete.snapshot import IndexSnapshot, trie_checksum, validate
from autocomplete.suggest import Suggester, Suggestion, merge_ranked
from autocomplete.text import normalize_prefix
from autocomplete.trie import Trie

SLOTS = ("blue", "green")

#: Deploy history shown by ``/stats``; without a limit it would grow with every hourly build.
DEPLOYS_KEPT = 20


class ReplicaDown(Exception):
    """The replica refused the connection (crashed, restarting, drained)."""


class VersionNotLoaded(Exception):
    """The replica no longer (or not yet) holds the requested version."""


class DeployRejected(Exception):
    """A snapshot failed validation or did not load everywhere; the serving version is unchanged."""

    def __init__(self, version: int, problems: list[str]) -> None:
        super().__init__(f"version {version} rejected: " + "; ".join(problems))
        self.version = version
        self.problems = problems


class Replica:
    """One serving process for one shard, with a blue and a green slot."""

    def __init__(self, name: str, shard: int, fuzzy_penalty: int = 4) -> None:
        """Serve shard number ``shard``."""
        self.name = name
        self.shard = shard
        self.fuzzy_penalty = fuzzy_penalty
        self.slots: dict[str, tuple[int, Suggester] | None] = {s: None for s in SLOTS}
        self.active: int | None = None  # used only by rolling (unpinned) deploys
        self.up = True
        self.requests = 0
        self._lock = threading.Lock()

    def versions(self) -> dict[str, int | None]:
        """Which version sits in each slot."""
        return {s: (v[0] if v else None) for s, v in self.slots.items()}

    def load(self, snapshot: IndexSnapshot, keep: int | None,
             transfer: Callable[[Replica, Trie], Trie] = lambda r, t: t) -> str:
        """Load this replica's shard of ``snapshot`` into the slot not holding ``keep``; return the slot.

        ``transfer`` stands for the download from the snapshot store. The
        checksum is checked on what arrived, so a corrupt copy is refused.
        """
        trie = transfer(self, snapshot.shards[self.shard])
        if trie_checksum(trie) != snapshot.shard_checksums[self.shard]:
            raise ValueError(f"{self.name}: checksum mismatch for version {snapshot.version}")
        with self._lock:
            held = self.versions()
            if snapshot.version in held.values():
                return next(s for s, v in held.items() if v == snapshot.version)
            slot = next((s for s, v in held.items() if v is None), None) or \
                next(s for s, v in held.items() if v != keep)
            self.slots[slot] = (snapshot.version, Suggester(trie, self.fuzzy_penalty))
            return slot

    def suggest(self, version: int | None, prefix: str, k: int, fuzzy: bool) -> list[Suggestion]:
        """Answer from ``version`` (``None``: this replica's own active version)."""
        if not self.up:
            raise ReplicaDown(self.name)
        with self._lock:
            self.requests += 1
            want = self.active if version is None else version
            held = next((v[1] for v in self.slots.values() if v and v[0] == want), None)
        if held is None:
            raise VersionNotLoaded(f"{self.name} has no version {want}")
        return held.suggest(prefix, k, fuzzy)


#: ``transport(replica, version, prefix, k, fuzzy, send_ms) -> (suggestions, latency_ms)``.
Transport = Callable[[Replica, "int | None", str, int, bool, float], tuple[list[Suggestion], float]]


def direct_transport(replica: Replica, version: int | None, prefix: str, k: int, fuzzy: bool,
                     send_ms: float) -> tuple[list[Suggestion], float]:
    """In-process call: no network, latency 0 (the HTTP service uses this)."""
    return replica.suggest(version, prefix, k, fuzzy), 0.0


class HedgePolicy:
    """When to send a backup request: after the shard's recent p95, within a budget."""

    def __init__(self, enabled: bool = True, quantile: float = 0.95, min_delay_ms: float = 1.0,
                 budget_pct: float = 5.0, min_samples: int = 100, window: int = 2_000,
                 refresh_every: int = 100) -> None:
        """Hedge after the ``quantile`` of the last ``window`` primary latencies, at most ``budget_pct``% of the time.

        The quantile is recomputed every ``refresh_every`` observations per
        shard (sorting the window on every request would cost more than the lookup).
        """
        self.enabled = enabled
        self.quantile = quantile
        self.min_delay_ms = min_delay_ms
        self.budget_pct = budget_pct
        self.min_samples = min_samples
        self.window = window
        self.refresh_every = refresh_every
        self._latency: dict[int, Histogram] = {}
        self._delay: dict[int, float] = {}
        self.shard_requests = 0
        self.hedges = 0
        self.denied = 0

    def observe(self, shard: int, latency_ms: float) -> None:
        """Record how long a primary request to ``shard`` took."""
        h = self._latency.get(shard)
        if h is None:
            h = self._latency[shard] = Histogram(f"shard_{shard}_latency_ms", "primary latency", window=self.window)
        h.observe(latency_ms)
        n = h.count
        if n >= self.min_samples and (shard not in self._delay or n % self.refresh_every == 0):
            self._delay[shard] = max(self.min_delay_ms, h.quantile(self.quantile))

    def delay_ms(self, shard: int) -> float | None:
        """How long to wait before hedging a request to ``shard`` (None: not enough data yet)."""
        if not self.enabled:
            return None
        return self._delay.get(shard)

    def try_spend(self) -> bool:
        """Take one hedge from the budget (``budget_pct`` of shard requests, plus a small burst)."""
        if self.hedges * 100 >= self.budget_pct * self.shard_requests + 100:
            self.denied += 1
            return False
        self.hedges += 1
        return True


@dataclass
class RouteResult:
    """One answered request and how it was answered.

    ``shards`` are the shards that were asked. ``sent`` counts every request
    that went to each of them: one shard can get two for one keystroke (the
    exact lookup, then the correction lookup), plus failovers and hedges.
    """

    suggestions: list[Suggestion]
    version: int | None
    shards: list[int]
    latency_ms: float = 0.0
    hedged: int = 0
    hedge_wins: int = 0
    failovers: int = 0
    partial: bool = False
    fuzzy_fallback: bool = False
    shard_latency_ms: dict[int, float] = field(default_factory=dict)
    sent: dict[int, int] = field(default_factory=dict)


@dataclass
class RouterStats:
    """Totals since start, exposed on ``/metrics``."""

    requests: int = 0
    shard_requests: int = 0
    fuzzy_fallbacks: int = 0
    hedges: int = 0
    hedge_wins: int = 0
    failovers: int = 0
    partial: int = 0
    version_retries: int = 0
    per_shard: dict[int, int] = field(default_factory=dict)


class ServingCluster:
    """Replica groups per shard, a serving pointer, and the router. Thread-safe."""

    def __init__(self, shards: int, replicas_per_shard: int = 2, fuzzy_penalty: int = 4,
                 hedge: HedgePolicy | None = None, transport: Transport = direct_transport,
                 shard_timeout_ms: float = 100.0, connect_fail_ms: float = 1.0, pin_version: bool = True,
                 transfer: Callable[[Replica, Trie], Trie] | None = None,
                 min_fuzzy_length: int = DEFAULT_MIN_LENGTH) -> None:
        """``shards`` groups of ``replicas_per_shard`` replicas; nothing is served until the first deploy."""
        if shards < 1 or replicas_per_shard < 1:
            raise ValueError("at least one shard and one replica per shard")
        self.groups = [[Replica(f"shard-{s}/r{r}", s, fuzzy_penalty) for r in range(replicas_per_shard)]
                       for s in range(shards)]
        self.hedge = hedge or HedgePolicy(enabled=False)
        self.transport = transport
        self.shard_timeout_ms = shard_timeout_ms
        self.connect_fail_ms = connect_fail_ms
        self.pin_version = pin_version
        self.transfer = transfer or (lambda r, t: t)
        self.min_fuzzy_length = min_fuzzy_length
        self.serving: IndexSnapshot | None = None
        self.previous: IndexSnapshot | None = None
        self.routing: IndexSnapshot | None = None  # what the router routes by in rolling mode
        self.stats = RouterStats()
        self.deploys: deque[dict] = deque(maxlen=DEPLOYS_KEPT)
        self._rr = [0] * shards
        self._lock = threading.Lock()  # router counters and replica choice
        self._deploy_lock = threading.Lock()  # one deploy at a time

    # -- deploys ------------------------------------------------------------------------
    @property
    def replicas(self) -> list[Replica]:
        """Every replica, shard by shard."""
        return [r for g in self.groups for r in g]

    def load_standby(self, snapshot: IndexSnapshot) -> None:
        """Load ``snapshot`` into the idle slot of every replica (the serving version is kept)."""
        if len(snapshot.shards) != len(self.groups):
            raise DeployRejected(snapshot.version, [f"{len(snapshot.shards)} shards, cluster has {len(self.groups)}"])
        keep = self.serving.version if self.serving else None
        failed = []
        for r in self.replicas:
            try:
                r.load(snapshot, keep, self.transfer)
            except ValueError as err:
                failed.append(str(err))
        if failed:
            # The replicas that did load overwrote the previous version. Put it back, or the
            # failed deploy would also have taken away the rollback.
            if self.previous is not None and self.previous.version != keep:
                for r in self.replicas:
                    try:
                        r.load(self.previous, keep, self.transfer)
                    except ValueError:
                        pass  # this replica cannot download anything: rollback() will notice and refuse
            raise DeployRejected(snapshot.version, failed)

    def flip(self, snapshot: IndexSnapshot) -> None:
        """Serve ``snapshot`` from now on: one assignment, seen by the next request."""
        with self._lock:
            if self.serving is not None and self.serving.version != snapshot.version:
                self.previous = self.serving
            self.serving = self.routing = snapshot
            for r in self.replicas:
                r.active = snapshot.version

    def deploy(self, snapshot: IndexSnapshot, blocklist: Blocklist | None = None, check: bool = True,
               max_shrink_pct: int = 20) -> dict:
        """Validate, load everywhere, flip. Raises :class:`DeployRejected` and keeps serving the old version."""
        with self._deploy_lock:
            problems = validate(snapshot, self.serving, blocklist, max_shrink_pct) if check else []
            if problems:
                self.deploys.append({"version": snapshot.version, "result": "rejected", "problems": problems})
                raise DeployRejected(snapshot.version, problems)
            try:
                self.load_standby(snapshot)
            except DeployRejected as err:
                self.deploys.append({"version": snapshot.version, "result": "load_failed", "problems": err.problems})
                raise
            self.flip(snapshot)
            record = {"version": snapshot.version, "result": "serving", "problems": []}
            self.deploys.append(record)
            return dict(record)

    def rollback(self) -> int:
        """Serve the previous version again (still loaded in the other slot); return its number.

        The version that was rolled back is not kept as "previous": a second
        rollback (two people on call, a retried request) must not bring the
        bad build back. It is refused until the next deploy.
        """
        with self._deploy_lock:
            prev = self.previous
            if prev is None or any(prev.version not in r.versions().values() for r in self.replicas):
                raise RuntimeError("no previous version loaded on every replica")
            self.flip(prev)
            self.previous = None
            self.deploys.append({"version": prev.version, "result": "rolled_back_to", "problems": []})
            return prev.version

    def start_rolling(self, snapshot: IndexSnapshot) -> None:
        """Rolling (unpinned) deploy, step 1: load everywhere and route by the new ranges."""
        self.load_standby(snapshot)
        with self._lock:
            self.routing = snapshot

    def flip_replicas(self, replicas: Iterable[Replica], version: int) -> None:
        """Rolling deploy, step 2..n: these replicas start answering from ``version``."""
        for r in replicas:
            r.active = version

    # -- the router -----------------------------------------------------------------------
    def _replica_order(self, shard: int) -> list[Replica]:
        group = self.groups[shard]
        with self._lock:
            start = self._rr[shard]
            self._rr[shard] = (start + 1) % len(group)
        return group[start:] + group[:start]

    def _count_sent(self, shard: int, res: RouteResult) -> None:
        # Called with the lock held.
        self.stats.shard_requests += 1
        self.stats.per_shard[shard] = self.stats.per_shard.get(shard, 0) + 1
        res.sent[shard] = res.sent.get(shard, 0) + 1

    def _ask_shard(self, shard: int, version: int | None, prefix: str, k: int, fuzzy: bool,
                   send_ms: float, res: RouteResult) -> tuple[list[Suggestion], float] | None:
        """One shard: primary, failover on refusal, hedge after p95. None if the shard did not answer in time."""
        order = self._replica_order(shard)
        clock = send_ms
        primary_answer = None
        tried = 0
        while order:
            replica = order.pop(0)
            tried += 1
            with self._lock:
                self._count_sent(shard, res)
                self.hedge.shard_requests += 1
            try:
                primary_answer = self.transport(replica, version, prefix, k, fuzzy, clock)
                break
            except ReplicaDown:
                res.failovers += 1
                clock += self.connect_fail_ms
        if primary_answer is None:
            return None  # every replica refused: the shard is out
        suggestions, latency = primary_answer
        start_offset = clock - send_ms
        with self._lock:
            self.hedge.observe(shard, latency)
            delay = self.hedge.delay_ms(shard)
            hedge_ok = bool(order) and delay is not None and latency > delay and self.hedge.try_spend()
        total = start_offset + latency
        if hedge_ok:
            res.hedged += 1
            backup = order.pop(0)
            with self._lock:
                self._count_sent(shard, res)
            try:
                b_suggestions, b_latency = self.transport(backup, version, prefix, k, fuzzy, clock + delay)
                if delay + b_latency < latency:
                    res.hedge_wins += 1
                    suggestions, total = b_suggestions, start_offset + delay + b_latency
            except ReplicaDown:
                res.failovers += 1
        if total > self.shard_timeout_ms:
            return None
        return suggestions, total

    def _scatter(self, snap_version: int | None, targets: list[int], prefix: str, k: int, fuzzy: bool,
                 send_ms: float, res: RouteResult) -> tuple[list[Suggestion], float]:
        answers, slowest = [], 0.0
        for shard in targets:
            got = self._ask_shard(shard, snap_version, prefix, k, fuzzy, send_ms, res)
            if got is None:
                res.partial = True
                slowest = max(slowest, self.shard_timeout_ms)
                continue
            answers.append(got[0])
            res.shard_latency_ms[shard] = max(res.shard_latency_ms.get(shard, 0.0), got[1])
            slowest = max(slowest, got[1])
        return merge_ranked(answers, k), slowest

    def suggest(self, prefix: str, k: int = 5, fuzzy: bool = True, now_ms: float = 0.0) -> RouteResult:
        """Route one keystroke: exact on the overlapping shards, corrections from all only if that is empty."""
        p = normalize_prefix(prefix)
        sent: dict[int, int] = {}  # one count for both attempts
        for attempt in range(2):
            snap = self.serving if self.pin_version else self.routing
            if snap is None:
                return RouteResult([], None, [])
            version = snap.version if self.pin_version else None
            res = RouteResult([], snap.version, [], sent=sent)
            try:
                targets = snap.shards_for_prefix(p)
                found, latency = self._scatter(version, targets, p, k, False, now_ms, res)
                res.shards = list(targets)
                if not found and fuzzy and len(p) >= self.min_fuzzy_length:
                    res.fuzzy_fallback = True
                    everyone = list(range(len(self.groups)))
                    found, more = self._scatter(version, everyone, p, k, True, now_ms + latency, res)
                    latency += more
                    res.shards = everyone
            except VersionNotLoaded:
                # The pinned version was unloaded mid-request (a newer deploy reused its slot):
                # start again on the version serving now. Happens at most once per deploy.
                with self._lock:
                    self.stats.version_retries += 1
                if attempt:
                    raise
                continue
            res.suggestions, res.latency_ms = found, latency
            with self._lock:
                s = self.stats
                s.requests += 1
                s.fuzzy_fallbacks += res.fuzzy_fallback
                s.hedges += res.hedged
                s.hedge_wins += res.hedge_wins
                s.failovers += res.failovers
                s.partial += res.partial
            return res
        raise AssertionError("unreachable")

    def describe(self) -> list[dict]:
        """Every shard's range and replicas (slots, health, requests)."""
        snap = self.serving
        bounds = list(snap.boundaries) if snap else [""] * len(self.groups)
        uppers = [*bounds[1:], None]
        out = []
        for i, group in enumerate(self.groups):
            queries = len(snap.shards[i]) if snap else 0
            out.append({"name": f"shard-{i}", "range": [bounds[i], uppers[i]], "queries": queries,
                        "requests": sum(r.requests for r in group),
                        "replicas": [{"name": r.name, "up": r.up, "slots": r.versions(), "requests": r.requests}
                                     for r in group]})
        return out


# -- rebalancing -----------------------------------------------------------------------------
def range_loads(boundaries: list[str], prefix_counts: Mapping[str, int]) -> list[int]:
    """Requests each range would get for the observed ``prefix -> count`` traffic (scatter counts once per shard)."""
    uppers = [*boundaries[1:], None]
    loads = [0] * len(boundaries)
    for prefix, n in prefix_counts.items():
        first = max(0, bisect.bisect_right(boundaries, prefix) - 1)
        for i in range(first, len(boundaries)):
            if prefix_overlaps(prefix, boundaries[i], uppers[i]):
                loads[i] += n
            elif i > first:
                break
    return loads


def traffic_boundaries(prefix_counts: Mapping[str, int], n: int, cut_length: int = 1) -> list[str]:
    """Boundaries that give each of ``n`` ranges about ``1/n`` of the observed keystroke traffic.

    Cuts are only made between prefixes of ``cut_length`` characters (whole
    first letters by default). A cut inside a busy chain such as ``w``, ``we``,
    ``wea``, ``weat`` would send every shorter prefix of the chain to both
    sides (scatter-gather), which costs more than the imbalance it fixes. When
    one letter alone carries more than ``1/n`` of the traffic, ask for
    ``cut_length=2``: its one-letter prefix then straddles two ranges, which is
    cheap when the edge cache answers one-letter prefixes anyway.
    """
    if cut_length < 1 or n < 1:
        raise ValueError("cut_length and n must be at least 1")
    weights: dict[str, int] = {}
    for p, c in prefix_counts.items():
        if p:
            weights[p[:cut_length]] = weights.get(p[:cut_length], 0) + c
    keys = sorted(weights)
    if len(keys) < n:
        raise ValueError(f"only {len(keys)} distinct cut points for {n} ranges; use a longer cut_length")
    return [""] + [keys[i] for i in _min_max_cuts([weights[k] for k in keys], n)]


def _min_max_cuts(weights: list[int], n: int) -> list[int]:
    """``n - 1`` cut positions for ``n`` contiguous runs: the heaviest run is as light as possible.

    First the smallest feasible cap is found (binary search; for a given cap,
    cutting greedily as late as possible uses the fewest runs, so that layout
    is optimal). A second layout aims each run at an equal share of what is
    left, never above the cap, so that when one heavy item fixes the cap the
    other runs are still even instead of a few being left empty. The better
    of the two (lighter heaviest run, then smaller sum of squares) is kept.
    """
    def runs_needed(cap: int) -> int:
        count, run = 1, 0
        for w in weights:
            if run and run + w > cap:
                count, run = count + 1, 0
            run += w
        return count

    lo, hi = max(weights), sum(weights)
    while lo < hi:
        mid = (lo + hi) // 2
        if runs_needed(mid) <= n:
            hi = mid
        else:
            lo = mid + 1
    cap = lo

    def latest_cuts() -> list[int]:  # as late as possible under the cap, spare cuts at the very end
        starts, run = [], 0
        for i, w in enumerate(weights):
            if run and run + w > cap:
                starts.append(i)
                run = 0
            run += w
        spare = [i for i in range(len(weights) - 1, 0, -1) if i not in starts]
        return sorted(starts + spare[:n - 1 - len(starts)])

    def runs(starts: list[int]) -> list[int]:
        edges = [0, *starts, len(weights)]
        return [sum(weights[a:b]) for a, b in zip(edges, edges[1:])]

    starts: list[int] = []
    run, left = 0, sum(weights)
    for i, w in enumerate(weights):
        ranges_left = n - len(starts)
        items_left = len(weights) - i
        if run and ranges_left > 1:
            target = (run + left) / ranges_left
            must = items_left == ranges_left - 1 or run + w > cap
            if must or abs(run + w - target) > abs(run - target):
                starts.append(i)
                run = 0
        run += w
        left -= w
    # Keep whichever layout has the lighter heaviest run, then the more even one.
    return min((starts, latest_cuts()), key=lambda c: (max(runs(c)), sum(x * x for x in runs(c))))


def skew_x100(loads: list[int]) -> int:
    """Busiest range over the mean, x100 (100 = perfectly even)."""
    return max(loads) * 100 * len(loads) // max(1, sum(loads))


def rebalance(boundaries: list[str], prefix_counts: Mapping[str, int], max_skew_x100: int = 125) -> list[str]:
    """New boundaries if the busiest range is more than ``max_skew_x100``/100 of the mean, else the same ones.

    Moving ranges costs a full deploy (every replica loads a new snapshot),
    so a small imbalance is left alone; replicas absorb it. So is a layout
    that the new cuts would not improve. Cuts are made between first letters;
    with more ranges than letters, between prefixes of two (or more) letters.
    """
    loads = range_loads(boundaries, prefix_counts)
    if skew_x100(loads) <= max_skew_x100:
        return list(boundaries)
    n = len(boundaries)
    longest = max(len(p) for p in prefix_counts)
    cut = next((c for c in range(1, longest) if len({p[:c] for p in prefix_counts if p}) >= n), max(1, longest))
    moved = traffic_boundaries(prefix_counts, n, cut)
    return moved if max(range_loads(moved, prefix_counts)) < max(loads) else list(boundaries)


def replica_plan(loads: list[int], total: int, minimum: int = 2) -> list[int]:
    """Spread ``total`` replicas over ranges in proportion to load (largest remainder), at least ``minimum`` each."""
    n = len(loads)
    if total < minimum * n:
        raise ValueError("not enough replicas for the minimum per range")
    plan = [minimum] * n
    spare = total - minimum * n
    weight = sum(loads) or 1
    shares = [spare * load / weight for load in loads]
    for i, s in enumerate(shares):
        plan[i] += int(s)
    left = total - sum(plan)
    for i in sorted(range(n), key=lambda i: (-(shares[i] - int(shares[i])), i))[:left]:
        plan[i] += 1
    return plan

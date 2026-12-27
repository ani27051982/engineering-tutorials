"""Deterministic load test on a virtual clock: keystroke traffic against the real serving code.

The simulation drives the code of this folder (``ClientPolicy`` and
``requests_for_session``, ``EdgeCache``, ``IndexBuilder``, ``ServingCluster``
with its router and ``HedgePolicy``, ``TrendingLayer``, ``ScaledAutocomplete``)
with a modelled workload. Only time is simulated, so tens of thousands of
keystrokes take a second or two and print the same numbers on every machine.

Workload model (times in milliseconds):

* **Searches** start as a Poisson process (``searches_per_s``). 85% are one of
  the 70 everyday queries of :mod:`autocomplete.workload`, drawn with the same
  Zipf-like weights as the query log; 10% are long-tail queries (an everyday
  query plus a word such as a city, so the index knows the start but not the
  end); 5% contain a typo that the user notices and fixes with a backspace.
* **Typing**: the gap between keystrokes is log-normal (median 140 ms). A user
  stops after 2 to 9 characters of an everyday query (a suggestion was good
  enough) and types long-tail queries to the end.
* **Client**: debounce 150 ms, minimum length 1, a per-session browser cache,
  no requests after a dead prefix (see :mod:`autocomplete.client`). So the
  prefix distribution is the real one a search box produces: every search
  contributes its short prefixes.

Latency model, end to end as the user sees it:

* client to edge round trip 12 ms + exponential(1 ms); an edge cache hit ends there;
* edge to origin round trip 20 ms + exponential(1.5 ms), plus 0.2 ms in the router;
* each replica is one FIFO server: 1.6 ms + exponential(0.6 ms) per request,
  plus 10 us per trie node visited (a one-edit walk visits dozens);
* **one slow replica** (the second replica of the shard that gets the most
  requests, see :func:`busiest_shard`) stalls for 100 ms every 2 s, like a
  process with long garbage-collection pauses or a noisy neighbour;
* the router waits for the slowest shard it asked, for at most
  ``SHARD_TIMEOUT_MS`` (150 ms: longer than the pause, so that the pause shows
  as latency and hardly ever as a partial answer); a hedge goes to the other
  replica of the shard after the shard's p95. Hedged backups are queued when
  they are sent (a small simplification in their favour) and are never
  cancelled (they cost capacity, which is counted).

Each configuration sees exactly the same searches and keystrokes ("common
random numbers") and differs only in what is compared. The first
``warmup_s`` seconds fill the caches and the hedge statistics and are not
measured.

A second, content-only simulation measures **freshness**: how long after a
burst starts its query is suggested, with the hourly-style rebuild alone,
with the trending layer, and with the trending layer behind the edge cache.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import math
import random
import zlib
from collections import Counter
from collections.abc import Iterator
from dataclasses import asdict, dataclass, replace

from autocomplete.aggregation import DAY_MS, FrequencyAggregator
from autocomplete.client import NO_POLICY, ClientPolicy, ClientStats, requests_for_session
from autocomplete.clock import FakeClock
from autocomplete.cluster import (
    HedgePolicy,
    Replica,
    ServingCluster,
    range_loads,
    replica_plan,
    skew_x100,
    traffic_boundaries,
)
from autocomplete.edge import EdgeCache
from autocomplete.fuzzy import prefixes_within_one_edit
from autocomplete.metrics import Histogram
from autocomplete.scaled import ScaledAutocomplete
from autocomplete.sharding import equal_letter_boundaries
from autocomplete.snapshot import IndexBuilder, IndexSnapshot
from autocomplete.text import normalize_prefix
from autocomplete.workload import DAY0_MS, VOCABULARY, query_log, weight

#: The simulation starts right after the 7-day query log ends.
START_MS = DAY0_MS + 7 * DAY_MS

EDGE_RTT_MS = 12.0
EDGE_JITTER_MS = 1.0
ORIGIN_RTT_MS = 20.0
ORIGIN_JITTER_MS = 1.5
ROUTER_MS = 0.2
SERVICE_MS = 1.6
SERVICE_JITTER_MS = 0.6
NODE_US = 10.0
PAUSE_EVERY_MS = 2_000.0
PAUSE_MS = 100.0
SHARD_TIMEOUT_MS = 150.0
K = 5

#: Words appended to everyday queries to make long-tail searches.
TAIL_WORDS = ("boston", "london", "today", "2026", "reviews", "for kids", "open now", "cheap", "near office",
              "tokyo", "deals", "explained", "schedule", "recipe easy", "prices", "vs", "online", "free")

BURST_QUERY = "solar eclipse"


@dataclass(frozen=True)
class SimConfig:
    """One configuration of the latency simulation."""

    name: str
    shards: int = 4
    replicas_per_shard: int = 2
    edge_cache: bool = False
    hedging: bool = False
    slow_replica: bool = True
    searches_per_s: float = 500.0
    warmup_s: float = 10.0
    duration_s: float = 20.0
    seed: int = 21
    debounce_ms: int = 150


# -- workload ---------------------------------------------------------------------------------
def _typed_session(rng: random.Random, start: float, query: str, typed: int, typo: bool) -> list[tuple[int, str]]:
    """Key presses for typing the first ``typed`` characters of ``query`` (with an optional fixed typo)."""
    gap = lambda: max(40.0, rng.lognormvariate(math.log(140.0), 0.55))  # noqa: E731
    t = start
    out: list[tuple[int, str]] = []
    typo_at = rng.randrange(2, typed) if typo and typed > 2 else None
    for i in range(1, typed + 1):
        if i - 1 == typo_at:
            wrong = rng.choice([c for c in "abcdefghijklmnopqrstuvwxyz" if c != query[i - 1]])
            out.append((int(t), query[:i - 1] + wrong))
            t += gap() + 120.0  # noticing the mistake takes a moment
            out.append((int(t), query[:i - 1]))  # backspace
            t += gap()
        out.append((int(t), query[:i]))
        t += gap()
    return out


def sessions(seed: int, searches_per_s: float, total_s: float, start_ms: int = START_MS,
             burst: tuple[float, float] | None = None, only_first_letter: str | None = None) -> list[dict]:
    """Typing sessions: ``{"start", "user", "query", "keys", "kind"}`` (``keys`` = ``(t_ms, text)``).

    ``burst = (from_s, per_s)`` adds searches for :data:`BURST_QUERY`.
    ``only_first_letter`` keeps the key presses of sessions whose query starts
    with that letter (and of the burst); the other sessions keep only their
    submitted query, which is all the trending counters need.
    """
    rng = random.Random(seed)
    weights = [weight(i) for i in range(len(VOCABULARY))]
    out = []
    t = 0.0
    while True:
        t += rng.expovariate(searches_per_s)
        if t >= total_s:
            break
        roll = rng.random()
        base = rng.choices(VOCABULARY, weights=weights)[0]
        if roll < 0.85:
            query, kind, typed = base, "everyday", min(len(base), rng.randint(2, 9))
        elif roll < 0.95:
            query = f"{base} {rng.choice(TAIL_WORDS)}"
            kind, typed = "long tail", len(query)
        else:
            query, kind, typed = base, "typo", min(len(base), rng.randint(4, 9))
        user = f"u{rng.randrange(1_000_000)}"
        out.append({"start": start_ms + t * 1000, "user": user, "query": query, "kind": kind,
                    "typed": typed, "typo_seed": rng.randrange(1 << 30)})
    if burst is not None:
        brng = random.Random(seed + 1)
        from_s, per_s = burst
        t = from_s
        while True:
            t += brng.expovariate(per_s)
            if t >= total_s:
                break
            out.append({"start": start_ms + t * 1000, "user": f"b{brng.randrange(1_000_000)}",
                        "query": BURST_QUERY, "kind": "burst", "typed": brng.randint(1, len(BURST_QUERY)),
                        "typo_seed": brng.randrange(1 << 30)})
    out.sort(key=lambda s: (s["start"], s["user"]))
    for s in out:
        if only_first_letter is None or s["query"].startswith(only_first_letter) or s["kind"] == "burst":
            krng = random.Random(s["typo_seed"])
            s["keys"] = _typed_session(krng, s["start"], s["query"], s["typed"], s["kind"] == "typo")
        else:
            s["keys"] = []
        # The search is submitted after the last key press.
        s["submit"] = (s["keys"][-1][0] if s["keys"] else int(s["start"])) + 400
    return out


def requests(all_sessions: list[dict], policy: ClientPolicy,
             came_back_empty=None) -> tuple[list[tuple[int, str, str]], ClientStats]:
    """``(send_ms, prefix as typed, user)`` for every request the clients send, in time order."""
    stats = ClientStats()
    out = []
    for s in all_sessions:
        for t, text in requests_for_session(s["keys"], policy, stats, came_back_empty):
            out.append((t, text, s["user"]))
    out.sort()
    return out, stats


def empty_answer_oracle(scores: dict[str, int]):
    """``came_back_empty(text)`` for the client: would the serving index answer nothing? (memoised)"""
    cluster = ServingCluster(1)
    cluster.deploy(IndexBuilder(1).build(scores, 1, START_MS, START_MS - 1))
    memo: dict[str, bool] = {}

    def came_back_empty(text: str) -> bool:
        p = normalize_prefix(text)
        if p not in memo:
            memo[p] = not cluster.suggest(p, K).suggestions
        return memo[p]

    return came_back_empty


# -- index -------------------------------------------------------------------------------------
def base_scores() -> dict[str, int]:
    """Scores of the 7-day query log as of the end of the log (the snapshot every config serves)."""
    agg = FrequencyAggregator()
    agg.ingest(query_log())
    return agg.scores(START_MS - 1)


# -- the latency simulation --------------------------------------------------------------------
class SimTransport:
    """Replicas as FIFO servers on a virtual clock; one of them pauses periodically."""

    def __init__(self, slow: set[str], measure_from_ms: float) -> None:
        """Replicas named in ``slow`` stall for ``PAUSE_MS`` every ``PAUSE_EVERY_MS``."""
        self.slow = slow
        self.measure_from = measure_from_ms
        self.jobs: dict[str, list[tuple[float, float, float, bool]]] = {}
        self.now = 0.0  # the send time of the keystroke being processed
        self.moved_ms = 0.0
        self.busy: Counter[str] = Counter()
        self.served: Counter[str] = Counter()
        self._answers: dict[tuple, list] = {}
        self._cost: dict[tuple, int] = {}

    def _schedule(self, name: str, arrive: float, service: float) -> float:
        """Start time of a request: the earliest moment after ``arrive`` when the replica is idle long enough.

        Requests are scheduled in the order the simulation reaches them, which
        is arrival order except for requests the router sends *later* than the
        keystroke being processed (a hedged backup, the correction phase). Such
        a request is tentative: a request processed afterwards that arrives
        earlier goes ahead of it (FIFO), and the tentative one moves back.
        Its latency was already reported to the router, so a moved one is
        counted a little optimistically; ``moved_ms`` sums that error.
        """
        jobs = self.jobs.setdefault(name, [])
        while jobs and jobs[0][1] < arrive - 500.0:  # finished long ago: forget
            jobs.pop(0)
        movable = arrive > self.now
        if not jobs or (jobs[-1][1] <= arrive and name not in self.slow):
            jobs.append((arrive, arrive + service, arrive, movable))  # the usual case: idle
            return arrive
        start = self._place(jobs, name, arrive, service, movable)
        return start

    def _place(self, jobs: list, name: str, arrive: float, service: float, movable: bool) -> float:
        start = arrive
        displaced = []
        while True:
            if name in self.slow:
                phase = start % PAUSE_EVERY_MS
                if phase < PAUSE_MS:
                    start += PAUSE_MS - phase  # the process is paused: nothing starts
            clash = None
            for job in jobs:
                if job[0] < start + service and job[1] > start:
                    if job[3] and job[2] > arrive:  # a tentative request that arrived later: it waits
                        displaced.append(job)
                        continue
                    clash = job
                    break
            if clash is None:
                break
            start = clash[1]
        for job in displaced:
            jobs.remove(job)
        bisect.insort(jobs, (start, start + service, arrive, movable))
        for old_start, old_finish, old_arrive, _ in sorted(displaced, key=lambda j: j[2]):
            new_start = self._place(jobs, name, old_arrive, old_finish - old_start, True)
            self.moved_ms += max(0.0, new_start - old_start)
        return start

    def __call__(self, replica: Replica, version, prefix: str, k: int, fuzzy: bool, send_ms: float):
        key = (replica.shard, version, prefix, k, fuzzy)
        if key not in self._answers:
            # The answer of an immutable snapshot is a pure function of the key; computing it
            # once per key keeps the simulation fast without changing what is measured.
            self._answers[key] = replica.suggest(version, prefix, k, fuzzy)
            trie = next(v[1].trie for v in replica.slots.values() if v and v[0] == version)
            self._cost[key] = prefixes_within_one_edit(trie, prefix)[1] if fuzzy else len(prefix) + 1
        else:
            replica.requests += 1
        # The jitter is a fixed function of (replica, send time, prefix), so a config that sends
        # extra requests (hedges) does not change the service times of all the others.
        u = (zlib.crc32(f"{replica.name}|{send_ms:.3f}|{prefix}|{fuzzy}".encode()) + 0.5) / 2**32
        service = SERVICE_MS - SERVICE_JITTER_MS * math.log(u) + self._cost[key] * NODE_US / 1000
        start = self._schedule(replica.name, send_ms, service)
        finish = start + service
        if start >= self.measure_from:
            self.busy[replica.name] += service
            self.served[replica.name] += 1
        return self._answers[key], finish - send_ms


def _pct(h: Histogram) -> dict[str, float]:
    return {k: round(v, 1) for k, v in h.percentiles().items()}


def busiest_shard(cfg: SimConfig, snap: IndexSnapshot, reqs: list[tuple[int, str, str]]) -> int:
    """The shard that gets the most requests in the measured window: the one whose slow replica hurts most.

    Counted by routing the same keystrokes without a clock. The shard that
    holds the most popular query is not always the busiest: ranges cut inside
    ``weather`` both answer ``w``, and every shard gets the correction lookups.
    """
    cluster = ServingCluster(cfg.shards)
    cluster.deploy(snap)
    asked: dict[str, dict[int, int]] = {}
    loads: Counter[int] = Counter()
    for t, p in origin_requests(reqs, cfg.edge_cache):
        if p not in asked:
            asked[p] = cluster.suggest(p, K).sent
        if t >= START_MS + cfg.warmup_s * 1000:
            loads.update(asked[p])
    return max(range(cfg.shards), key=lambda s: (loads[s], -s))


def run_latency(cfg: SimConfig, reqs: list[tuple[int, str, str]] | None = None,
                scores: dict[str, int] | None = None) -> dict:
    """One configuration: user latency, edge hit ratio, load per shard and replica, hedges."""
    scores = scores if scores is not None else base_scores()
    if reqs is None:
        reqs, _ = requests(sessions(cfg.seed, cfg.searches_per_s, cfg.warmup_s + cfg.duration_s),
                           ClientPolicy(cfg.debounce_ms), empty_answer_oracle(scores))
    snap = IndexBuilder(cfg.shards).build(scores, 1, START_MS, START_MS - 1)
    measure_from = START_MS + cfg.warmup_s * 1000
    slow = {f"shard-{busiest_shard(cfg, snap, reqs)}/r1"} if cfg.slow_replica else set()
    transport = SimTransport(slow, measure_from)
    cluster = ServingCluster(cfg.shards, cfg.replicas_per_shard, transport=transport,
                             shard_timeout_ms=SHARD_TIMEOUT_MS,
                             hedge=HedgePolicy(enabled=cfg.hedging))
    cluster.deploy(snap)
    clock = FakeClock(START_MS)
    edge = EdgeCache(clock) if cfg.edge_cache else None
    net = random.Random(cfg.seed + 3)
    user_lat = Histogram("user_latency_ms", "end to end", window=None)
    origin_lat = Histogram("origin_latency_ms", "router", window=None)
    measured = origin = hits = hedged = fallbacks = partial = 0
    per_shard: Counter[int] = Counter()
    for t, text, _user in reqs:
        if t > clock.now_ms():
            clock.advance(t - clock.now_ms())
        p = normalize_prefix(text)
        rtt = EDGE_RTT_MS + net.expovariate(1 / EDGE_JITTER_MS)
        origin_rtt = ORIGIN_RTT_MS + net.expovariate(1 / ORIGIN_JITTER_MS)
        cached = edge.get((p, True)) if edge is not None and edge.ttl_for(p) else None
        in_window = t >= measure_from
        transport.now = t + rtt / 2 + origin_rtt / 2 + ROUTER_MS
        if cached is not None:
            latency = rtt
            hits += in_window
        else:
            route = cluster.suggest(p, K, True, now_ms=t + rtt / 2 + origin_rtt / 2 + ROUTER_MS)
            latency = rtt + origin_rtt + ROUTER_MS + route.latency_ms
            if edge is not None and edge.ttl_for(p) and not route.partial:
                edge.put((p, True), route.suggestions, edge.ttl_for(p))
            if in_window:
                origin += 1
                origin_lat.observe(ROUTER_MS + route.latency_ms)
                hedged += route.hedged
                fallbacks += route.fuzzy_fallback
                partial += route.partial
                per_shard.update(route.sent)  # everything the router sent: both phases, and hedges
        if in_window:
            measured += 1
            user_lat.observe(latency)
    secs = cfg.duration_s
    shard_qps = [round(per_shard[i] / secs) for i in range(cfg.shards)]
    sent = sum(per_shard.values())
    util = {name: transport.busy[name] / (secs * 1000) for name in transport.busy}
    return {
        "config": asdict(cfg),
        "requests": measured,
        "requests_per_s": round(measured / secs),
        "edge_hit_ratio": round(hits / measured, 3) if measured else 0.0,
        "origin_per_s": round(origin / secs),
        "shard_qps": shard_qps,
        "shard_qps_max": max(shard_qps),
        "shard_qps_mean": round(sum(shard_qps) / len(shard_qps)),
        "replica_util_max": round(max(util.values()), 3) if util else 0.0,
        "slow_replica": sorted(slow),
        "latency_ms": {**_pct(user_lat), "p999": round(user_lat.quantile(0.999), 1)},
        "origin_latency_ms": _pct(origin_lat),
        "shard_requests_per_origin": round(sent / origin, 2) if origin else 0.0,
        # The budget is a share of the primary requests, so the hedges themselves are not in the base.
        "hedged_pct": round(100 * hedged / (sent - hedged), 2) if sent else 0.0,
        "hedge_wins": cluster.stats.hedge_wins,
        "fuzzy_fallback_pct": round(100 * fallbacks / origin, 2) if origin else 0.0,
        "partial": partial,
    }


LATENCY_CONFIGS = [
    SimConfig("4 shards, no edge cache"),
    SimConfig("4 shards, edge cache", edge_cache=True),
    SimConfig("4 shards, edge cache, hedging", edge_cache=True, hedging=True),
    SimConfig("16 shards, edge cache", shards=16, edge_cache=True),
    SimConfig("16 shards, edge cache, hedging", shards=16, edge_cache=True, hedging=True),
]


# -- client policies ----------------------------------------------------------------------------
CLIENT_POLICIES = [
    ("one request per keystroke", NO_POLICY),
    ("debounce 150 ms", ClientPolicy(150, 1, False, False)),
    ("+ browser cache", ClientPolicy(150, 1, True, False)),
    ("+ skip dead prefixes", ClientPolicy(150, 1, True, True)),
    ("+ minimum length 2", ClientPolicy(150, 2, True, True)),
]


def run_client(all_sessions: list[dict], came_back_empty) -> list[dict]:
    """Requests per search under each client policy."""
    searches = len(all_sessions)
    rows = []
    for name, policy in CLIENT_POLICIES:
        reqs, stats = requests(all_sessions, policy, came_back_empty)
        rows.append({"policy": name, "debounce_ms": policy.debounce_ms, "min_length": policy.min_length,
                     "browser_cache": policy.browser_cache, "keystrokes": stats.keystrokes,
                     "skip_dead_prefixes": policy.skip_dead_prefixes,
                     "requests": len(reqs), "per_search": round(len(reqs) / searches, 2)})
    return rows


# -- partitioning ---------------------------------------------------------------------------------
def origin_requests(reqs: list[tuple[int, str, str]], edge_cache: bool) -> Iterator[tuple[int, str]]:
    """``(time, normalised prefix)`` of the requests that reach the origin (after the edge cache, if there is one)."""
    clock = FakeClock(START_MS)
    edge = EdgeCache(clock) if edge_cache else None
    for t, text, _ in reqs:
        if t > clock.now_ms():
            clock.advance(t - clock.now_ms())
        p = normalize_prefix(text)
        if edge is not None and edge.ttl_for(p):
            if edge.get((p, True)) is not None:
                continue
            edge.put((p, True), True, edge.ttl_for(p))
        yield t, p


def run_partitioning(reqs: list[tuple[int, str, str]], measure_from_ms: float, seconds: float,
                     scores: dict[str, int]) -> dict:
    """Load per range for three ways to cut the ranges (4 and 16 shards), and replicas spread by load.

    Only exact lookups are counted: a correction lookup goes to every shard,
    so it adds the same to each range whatever the cuts are.
    """
    everything = Counter(normalize_prefix(text) for t, text, _ in reqs if t >= measure_from_ms)
    # Only the measured window counts, but the earlier requests warm the edge cache.
    measured_origin = Counter(p for t, p in origin_requests(reqs, True) if t >= measure_from_ms)
    total = sum(everything.values())
    first = Counter()
    for p, n in everything.items():
        if p:
            first[p[0]] += n

    def layout(bounds: list[str], counts: Counter[str], replicas: int) -> dict:
        loads = range_loads(bounds, counts)
        return {"boundaries": bounds, "qps": [round(x / seconds) for x in loads], "skew_x100": skew_x100(loads),
                "scatter_pct": round(100 * (sum(loads) - sum(counts.values())) / max(1, sum(counts.values())), 1),
                "replicas": replica_plan(loads, replicas)}

    out = {}
    for shards, cut in ((4, 1), (16, 2)):
        score_bounds = list(IndexBuilder(shards).build(scores, 1, 0, 0).boundaries)
        out[str(shards)] = {
            "equal letters": layout(equal_letter_boundaries(shards), measured_origin, 3 * shards),
            "balanced by score": layout(score_bounds, measured_origin, 3 * shards),
            "balanced by traffic": layout(traffic_boundaries(measured_origin, shards, cut), measured_origin,
                                          3 * shards),
        }
    return {
        "requests": total,
        "origin_requests": sum(measured_origin.values()),
        "layouts": out,
        "first_letter_share_pct": {c: round(100 * first[c] / total, 1) for c in ("a", "s", "w", "x")},
        "prefix_length_share_pct": {
            str(n): round(100 * sum(v for p, v in everything.items() if len(p) == n) / total, 1) for n in (1, 2, 3)},
        "top_prefixes": [[p, round(n / seconds)] for p, n in everything.most_common(5)],
    }


# -- freshness -------------------------------------------------------------------------------------
@dataclass(frozen=True)
class FreshConfig:
    """One configuration of the freshness simulation."""

    name: str
    trending: bool
    edge_cache: bool
    searches_per_s: float = 20.0
    burst_from_s: float = 300.0
    burst_per_s: float = 1.0
    rebuild_at_s: float = 1_800.0
    deploy_after_s: float = 180.0
    total_s: float = 2_400.0
    seed: int = 5


FRESH_CONFIGS = [
    FreshConfig("rebuild every 30 min only, edge cache", trending=False, edge_cache=True),
    FreshConfig("+ trending layer, no edge cache", trending=True, edge_cache=False),
    FreshConfig("+ trending layer, edge cache", trending=True, edge_cache=True),
]


def run_freshness(cfg: FreshConfig) -> dict:
    """When does a burst query first show up, per prefix length, and how often is it missed?"""
    clock = FakeClock(START_MS)
    service = ScaledAutocomplete(clock, shards=4, trending=cfg.trending, edge=cfg.edge_cache,
                                 trending_kwargs={"bucket_ms": 60_000, "window_buckets": 10, "min_users": 20})
    service.ingest(query_log())
    service.rebuild()
    all_sessions = sessions(cfg.seed, cfg.searches_per_s, cfg.total_s, burst=(cfg.burst_from_s, cfg.burst_per_s),
                            only_first_letter=BURST_QUERY[0])
    events: list[tuple[int, int, object]] = []
    for s in all_sessions:
        for t, text in requests_for_session(s["keys"], ClientPolicy()):
            events.append((t, 1, ("suggest", text, s["query"])))
        events.append((s["submit"], 0, ("search", s["query"], s["user"])))
    build_at = START_MS + int(cfg.rebuild_at_s * 1000)
    flip_at = build_at + int(cfg.deploy_after_s * 1000)
    events.append((flip_at, 2, ("deploy", None, None)))
    events.sort(key=lambda e: (e[0], e[1]))
    pending_log: list[tuple[int, str]] = []
    burst_ms = START_MS + int(cfg.burst_from_s * 1000)
    first_seen: dict[str, float | None] = {"1": None, "2": None, "3": None, "4+": None}
    asked = shown = 0
    for t, _, (kind, a, b) in events:
        if t > clock.now_ms():
            clock.advance(t - clock.now_ms())
        if kind == "search":
            pending_log.append((t, a))
            if service.trending is not None:
                service.trending.record(a, b)
        elif kind == "deploy":
            # The build read the log up to build_at; it serves from flip_at.
            service.ingest([e for e in pending_log if e[0] <= build_at])
            pending_log = [e for e in pending_log if e[0] > build_at]
            service.rebuild()
        elif b == BURST_QUERY:
            p = normalize_prefix(a)
            if not BURST_QUERY.startswith(p):
                continue
            hit = any(r["query"] == BURST_QUERY for r in service.suggest(a, K)["suggestions"])
            asked += 1
            shown += hit
            bucket = str(len(p)) if len(p) < 4 else "4+"
            if hit and first_seen[bucket] is None:
                first_seen[bucket] = round((t - burst_ms) / 1000, 1)
        else:
            service.suggest(a, K)
    return {
        "config": asdict(cfg),
        "first_seen_s": first_seen,
        "rebuild_serves_at_s": round((flip_at - burst_ms) / 1000, 1),
        "burst_requests": asked,
        "shown_pct": round(100 * shown / asked, 1) if asked else 0.0,
        "trending_now": [r["query"] for r in service.trending.trending()] if service.trending else [],
    }


# -- everything ----------------------------------------------------------------------------------
def run_all(scale: float = 1.0) -> dict:
    """Every table of ``make load-test``; ``scale`` < 1 shortens the runs (for fast tests)."""
    base = LATENCY_CONFIGS[0]
    cfgs = [replace(c, duration_s=c.duration_s * scale, warmup_s=c.warmup_s * scale) for c in LATENCY_CONFIGS]
    total_s = cfgs[0].warmup_s + cfgs[0].duration_s
    all_sessions = sessions(base.seed, base.searches_per_s, total_s)
    scores = base_scores()
    oracle = empty_answer_oracle(scores)
    reqs, cstats = requests(all_sessions, ClientPolicy(base.debounce_ms), oracle)
    kinds = Counter(s["kind"] for s in all_sessions)
    return {
        "workload": {
            "searches_per_s": base.searches_per_s,
            "searches": len(all_sessions),
            "kinds_pct": {k: round(100 * v / len(all_sessions), 1) for k, v in sorted(kinds.items())},
            "keystrokes": cstats.keystrokes,
            "requests": len(reqs),
            "requests_per_search": round(len(reqs) / len(all_sessions), 2),
            "index_queries": len(scores),
            "warmup_s": cfgs[0].warmup_s,
            "duration_s": cfgs[0].duration_s,
        },
        "latency": [run_latency(c, reqs, scores) for c in cfgs],
        "client": run_client(all_sessions, oracle),
        "partitioning": run_partitioning(reqs, START_MS + cfgs[0].warmup_s * 1000, cfgs[0].duration_s, scores),
        "freshness": [run_freshness(replace(c, total_s=c.total_s * scale, rebuild_at_s=c.rebuild_at_s * scale,
                                            burst_from_s=c.burst_from_s * scale))
                      for c in FRESH_CONFIGS],
    }

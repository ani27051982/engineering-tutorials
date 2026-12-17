"""The five worked examples of the README, as functions that return plain data.

Each returns JSON-ready data; ``tests/regression/scenarios.py`` pins them in
``tests/regression/golden/`` and ``python -m hotkeys.demo`` (part of
``make run-all``) prints them.

1. :func:`detection`: sketch and top-k accuracy, then detection latency and
   false alarms for several sample rates and windows.
2. :func:`partitioning`: what consistent hashing, bounded load and key copies
   do to a celebrity key, and adaptive re-splitting with and without hysteresis.
3. :func:`consistency`: what each read mitigation costs in freshness (near
   cache, split copies, replicas, coalescing), and the version guard.
4. :func:`counters`: a hot write key: lost updates, sharded counters and how
   far behind the aggregate is.
5. :func:`rate_limiting`: one client hammering one key, limited per key or
   per (client, key).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import math
import random

from hotkeys.cache import CacheShard, KeyRateLimiter
from hotkeys.clock import FakeClock
from hotkeys.detection import CountMinSketch, HotKeyDetector, SpaceSaving
from hotkeys.partitioning import (
    AdaptiveSplitter,
    HashRing,
    bounded_load_assign,
    copy_owner,
    imbalance,
    keys_per_shard,
    load_per_shard,
    split_load,
)
from hotkeys.service import Config, HotKeyService
from hotkeys.simulation import zipf_cdf

KEYS = [f"item-{i:05d}" for i in range(20_000)]
SHARDS = [f"shard-{i:02d}" for i in range(16)]


def _zipf_rates(total_per_s: float, n: int = 20_000, s: float = 0.7) -> dict[str, float]:
    weights = [r ** -s for r in range(1, n + 1)]
    norm = sum(weights)
    return {KEYS[i]: total_per_s * w / norm for i, w in enumerate(weights)}


# ---------------------------------------------------------------------------
# 1. detection
# ---------------------------------------------------------------------------
def _accuracy() -> dict:
    """200,000 requests (30% to one celebrity, the rest Zipf over 20,000 keys): sketch and top-k against exact."""
    rng = random.Random(3)
    cdf = zipf_cdf(len(KEYS), 0.7)
    exact: dict[str, int] = {}
    cms = CountMinSketch(1024, 4, seed=1)
    summaries = {k: SpaceSaving(k) for k in (32, 256)}
    n = 200_000
    for _ in range(n):
        key = "celebrity" if rng.random() < 0.3 else KEYS[bisect.bisect_left(cdf, rng.random())]
        exact[key] = exact.get(key, 0) + 1
        cms.add(key)
        for ss in summaries.values():
            ss.offer(key)
    ranked = sorted(exact.items(), key=lambda kv: (-kv[1], kv[0]))
    big = {k: (c, e) for k, c, e in summaries[256].top()}
    rows = [{"key": key, "exact": true, "count_min": cms.estimate(key), "space_saving_256": big[key][0],
             "space_saving_error": big[key][1]} for key, true in ranked[:5]]
    over = [cms.estimate(k) - v for k, v in exact.items()]
    top10 = [k for k, _ in ranked[:10]]
    ss_rows = []
    for k, ss in summaries.items():
        above = [key for key, v in exact.items() if v > n / k]
        ss_rows.append({"k": k, "memory_bytes": ss.memory_bytes, "guarantee_above": round(n / k),
                        "keys_above": len(above), "all_above_monitored": all(key in ss.counts for key in above),
                        "true_top10_monitored": sum(1 for key in top10 if key in ss.counts)})
    return {
        "requests": n, "distinct_keys": len(exact), "top": rows,
        "count_min": {"width": cms.width, "depth": cms.depth, "memory_bytes": cms.memory_bytes,
                      "mean_overcount": round(sum(over) / len(over), 1), "max_overcount": max(over),
                      "bound_e_over_width_times_n": round(math.e / cms.width * n)},
        "space_saving": ss_rows,
        "exact_memory_bytes": len(exact) * 64,
    }


def _detect_once(sample_rate: float, window_ms: float, celebrity_rate: float, seed: int = 9) -> dict:
    """One shard: background at 600/s over its 1,250 keys, a new key at ``celebrity_rate`` from t = 2 s."""
    clock = FakeClock(0)
    det = HotKeyDetector(1_000, clock, threshold=0.2, sample_rate=sample_rate, window_ms=window_ms, buckets=5,
                         seed=seed)
    rng = random.Random(seed)
    keys = KEYS[:1_250]
    cdf = zipf_cdf(len(keys), 0.7)
    background, start, end = 600.0, 2_000.0, 8_000.0
    t, next_eval, detected, false_alarms = 0.0, 0.0, None, set()
    while t < end:
        rate = background + (celebrity_rate if t >= start else 0.0)
        t += -math.log(1.0 - rng.random()) / rate * 1000
        clock.set(t)
        if t >= start and rng.random() * rate >= background:
            det.record("celebrity")
        else:
            det.record(keys[bisect.bisect_left(cdf, rng.random())])
        if t >= next_eval:
            next_eval = t + 10
            newly, _ = det.evaluate()
            for hk in newly:
                if hk.key == "celebrity":
                    detected = detected if detected is not None else round(t - start, 1)
                else:
                    false_alarms.add(hk.key)
    top_bg = background / sum(r ** -0.7 for r in range(1, len(keys) + 1))
    return {"sample_rate": sample_rate, "window_ms": window_ms, "key_rate_per_s": celebrity_rate,
            "detected_after_ms": detected, "false_alarms": len(false_alarms),
            "top_normal_key_per_s": round(top_bg, 1), "memory_bytes": det.memory_bytes}


def detection() -> dict:
    """Example 1: accuracy of the sketch and top-k, then detection latency against sample rate and window."""
    grid = [(1.0, 1_000, 4_800), (0.1, 1_000, 4_800), (0.01, 1_000, 4_800), (0.1, 200, 4_800),
            (0.1, 1_000, 400), (0.01, 1_000, 400), (0.01, 200, 400)]
    return {"accuracy": _accuracy(), "threshold_per_s": 200.0,
            "latency": [_detect_once(s, w, r) for s, w, r in grid]}


# ---------------------------------------------------------------------------
# 2. partitioning
# ---------------------------------------------------------------------------
def _ring_rows(rates: dict[str, float], celebrity: float) -> list[dict]:
    rows = []
    for vnodes in (1, 16, 256):
        ring = HashRing(SHARDS, vnodes)
        kps = keys_per_shard(ring, KEYS)
        with_celeb = {**rates, "celebrity": celebrity}
        load = load_per_shard(ring, with_celeb)
        rows.append({"vnodes": vnodes,
                     "keys_max_over_mean": round(max(kps.values()) / (len(KEYS) / len(SHARDS)), 2),
                     "load_max_over_mean_background": round(imbalance(load_per_shard(ring, rates)), 2),
                     "load_max_over_mean_with_celebrity": round(imbalance(load), 2),
                     "busiest_utilisation": round(max(load.values()) / 1_000, 2),
                     "celebrity_shard": ring.owner("celebrity")})
    return rows


def _resplit_timeline(hysteresis: bool) -> dict:
    """Heat of one key over 20 s (rises, sits near a copy boundary with noise, falls); copies over time."""
    rng = random.Random(4)
    sp = AdaptiveSplitter(1_000, target=0.3, max_copies=16, hold_ms=2_000, hysteresis=hysteresis)
    samples, every = [], []
    for step in range(200):  # every 100 ms
        t = step * 100.0
        base = 0.0 if t < 2_000 else 4_800.0 if t < 6_000 else 1_500.0 if t < 14_000 else 150.0
        rate = base * (1 + rng.uniform(-0.15, 0.15))
        n = sp.update("celebrity", rate, t)
        every.append(n)
        if step % 10 == 0:
            samples.append({"t_s": t / 1000, "rate_per_s": round(rate), "copies": n})
    return {"hysteresis": hysteresis, "changes": sp.changes["celebrity"], "timeline": samples,
            "copies_every_100ms": every}


def partitioning() -> dict:
    """Example 2: consistent hashing, bounded load and copies against one celebrity key; adaptive re-splitting."""
    rates = _zipf_rates(6_000)
    top = max(rates.values())
    celebrity = round(50 * top, 1)
    ring = HashRing(SHARDS, 64)
    with_celeb = {**rates, "celebrity": celebrity}
    plain = load_per_shard(ring, with_celeb)
    bounded = bounded_load_assign(ring, with_celeb, 1.25)
    variants = []
    for name, load in (("one key, one shard (vnodes 64)", plain), ("bounded load, factor 1.25", bounded)):
        variants.append({"placement": name, "max_over_mean": round(imbalance(load), 2),
                         "busiest_utilisation": round(max(load.values()) / 1_000, 2), "shards_with_celebrity": 1})
    for copies in (4, 16):
        for spread in ("hash", "successors"):
            load = split_load(ring, with_celeb, {"celebrity": copies}, spread)
            used = {copy_owner(ring, "celebrity", i, copies, spread) for i in range(copies)}
            variants.append({"placement": f"{copies} copies, placed by {spread}", "max_over_mean":
                             round(imbalance(load), 2), "busiest_utilisation": round(max(load.values()) / 1_000, 2),
                             "shards_with_celebrity": len(used)})
    grown = HashRing(SHARDS, 64)
    before = {k: grown.owner(k) for k in KEYS}
    grown.add("shard-16")
    moved = sum(1 for k in KEYS if grown.owner(k) != before[k])
    return {
        "celebrity_rate_per_s": celebrity, "top_normal_key_per_s": round(top, 1), "background_per_s": 6_000,
        "rings": _ring_rows(rates, celebrity),
        "placements": variants,
        "add_shard": {"keys_moved": moved, "share_moved": round(moved / len(KEYS), 3),
                      "ideal_share": round(1 / 17, 3), "celebrity_owner_before": ring.owner("celebrity"),
                      "celebrity_owner_after": grown.owner("celebrity")},
        "resplit": [_resplit_timeline(True), _resplit_timeline(False)],
    }


# ---------------------------------------------------------------------------
# 3. consistency of the read mitigations
# ---------------------------------------------------------------------------
def _heat(svc: HotKeyService, clock: FakeClock, key: str, ms: float, step: float = 0.25) -> None:
    """Read ``key`` every ``step`` ms for ``ms`` ms so the detector calls it hot."""
    for _ in range(int(ms / step)):
        clock.advance(step)
        svc.get_item(key)


def _near_cache_staleness() -> dict:
    clock = FakeClock(0)
    svc = HotKeyService(clock, Config(splitting=False, near_ttl_ms=500))
    _heat(svc, clock, "celebrity", 300)
    svc.put_item("celebrity")
    written = clock.now_ms()
    rows = []
    for _ in range(8):
        clock.advance(100)
        r = svc.get_item("celebrity")
        rows.append({"ms_after_write": round(clock.now_ms() - written), "version": r.version, "source": r.source,
                     "stale_ms": round(r.stale_ms)})
    return {"near_ttl_ms": 500, "reads": rows, "max_stale_ms": max(r["stale_ms"] for r in rows)}


def _split_divergence(session: bool) -> dict:
    clock = FakeClock(0)
    svc = HotKeyService(clock, Config(near_cache=False, repair_retries=0, seed=2))
    svc.splitter.update("celebrity", 1_200, 0)  # 4 copies
    for _ in range(40):  # fill every copy at version 1
        clock.advance(1)
        svc.get_item("celebrity")
    copies = svc.splitter.copies("celebrity")
    # The node of copy 2 is overloaded for a moment: it sheds the update of version 2.
    victim = svc.shards[copy_owner(svc.ring, "celebrity", 2, copies, "successors")]
    victim.load.busy_until = clock.now_ms() + 10_000
    w = svc.put_item("celebrity")
    victim.load.busy_until = clock.now_ms()
    seen, back, highest = [], 0, 0
    for _ in range(20):
        clock.advance(5)
        r = svc.get_item("celebrity", min_version=highest if session else 0)
        if r.version < highest:
            back += 1
        highest = max(highest, r.version)
        seen.append(r.version)
    return {"copies": copies, "update_failed_on": w.copies_failed, "session_min_version": session,
            "versions_seen": seen, "went_back_in_time": back}


def _version_guard() -> dict:
    out = {}
    for guard in (False, True):
        shard = CacheShard("shard-00", 1_000)
        shard.set("celebrity#1", "v3", 3, 0, 5_000, if_newer=guard)
        shard.set("celebrity#1", "v2", 2, 1, 5_000, if_newer=guard)  # a late, reordered update
        out["set_if_newer" if guard else "plain_set"] = shard.get("celebrity#1", 2).version
    return out


def _replica_lag() -> dict:
    clock = FakeClock(0)
    svc = HotKeyService(clock, Config(near_cache=False, splitting=False, coalescing=False, hot_replicas=3,
                                      replica_lag_ms=20, seed=3))
    _heat(svc, clock, "celebrity", 300)
    clock.advance(100)  # let the queues drain
    svc.put_item("celebrity")
    written = clock.now_ms()
    rows = []
    for after in (1, 10, 19, 21, 40):
        clock.set(written + after)
        old = set()
        for _ in range(40):
            r = svc.get_item("celebrity")
            if r.version < 2:
                old.add(r.node)
        rows.append({"ms_after_write": after, "nodes_with_old_version": sorted(old)})
    return {"replicas": 3, "lag_ms": 20, "reads": rows}


def _coalescing() -> dict:
    out = {}
    for on in (False, True):
        clock = FakeClock(0)
        svc = HotKeyService(clock, Config(near_cache=False, splitting=False, coalescing=on))
        node = svc.shards[svc.owner("celebrity")]
        before = node.load.offered
        statuses = [svc.get_item("celebrity").status for _ in range(100)]  # 100 reads in the same instant
        out["on" if on else "off"] = {"shard_operations": node.load.offered - before,
                                     "ok": statuses.count("ok"), "shed": statuses.count("overloaded"),
                                     "coalesced": svc.stats["coalesced"]}
    return out


def consistency() -> dict:
    """Example 3: the freshness each read mitigation trades for load."""
    return {"near_cache": _near_cache_staleness(),
            "split_copies": [_split_divergence(False), _split_divergence(True)],
            "version_guard": _version_guard(),
            "replica_lag": _replica_lag(),
            "coalescing": _coalescing()}


# ---------------------------------------------------------------------------
# 4. a hot write key: counters
# ---------------------------------------------------------------------------
def _lost_updates(pairs: int = 1_000, overlap: float = 0.3) -> dict:
    """Two application servers add one like each, ``pairs`` times; ``overlap`` of the pairs run concurrently.

    Read-modify-write (GET, add one, SET) loses one like in every overlapping
    pair: both servers read the same value and both write value + 1. An atomic
    increment on the node (``INCR``) cannot interleave.
    """
    rng = random.Random(8)
    concurrent = [rng.random() < overlap for _ in range(pairs)]
    out = {}
    for mode in ("read_modify_write", "atomic_incr"):
        shard = CacheShard("shard-00", 1_000)
        shard.set("likes", "0", 0, 0, 1e9)
        for step, both in enumerate(concurrent):
            if mode == "atomic_incr":
                shard.incr("likes", 1, step, 1e9)
                shard.incr("likes", 1, step, 1e9)
                continue
            a = int(shard.get("likes", step).value)
            if both:  # B reads before A writes back
                b = a
                shard.set("likes", str(a + 1), 0, step, 1e9, if_newer=False)
                shard.set("likes", str(b + 1), 0, step, 1e9, if_newer=False)
            else:
                shard.set("likes", str(a + 1), 0, step, 1e9, if_newer=False)
                b = int(shard.get("likes", step).value)
                shard.set("likes", str(b + 1), 0, step, 1e9, if_newer=False)
        counted = int(shard.get("likes", pairs).value)
        out[mode] = {"likes_sent": 2 * pairs, "counted": counted, "lost": 2 * pairs - counted}
    out["overlapping_pairs"] = sum(concurrent)
    return out


def _aggregation_lag() -> list[dict]:
    rows = []
    for interval in (50.0, 200.0, 1_000.0):
        clock = FakeClock(0)
        svc = HotKeyService(clock, Config(counter_shards=16, aggregate_every_ms=interval, seed=6))
        behind, worst, reads = 0, 0, 0
        for step in range(15_000):  # 5,000 likes/s for 3 s, a count read every 10 likes
            clock.set(step * 0.2)
            svc.like("celebrity")
            if step % 10 == 0:
                gap = svc.likes_exact("celebrity") - svc.likes("celebrity")["likes"]
                behind, worst, reads = behind + gap, max(worst, gap), reads + 1
        rows.append({"aggregate_every_ms": interval, "mean_behind": round(behind / reads, 1), "max_behind": worst,
                     "aggregation_reads_per_s": round(16 * 1000 / interval)})
    return rows


def counters() -> dict:
    """Example 4: a counter written 5,000 times a second."""
    clock = FakeClock(0)
    svc = HotKeyService(clock, Config(counter_shards=16, seed=6))
    for step in range(10_000):
        clock.set(step * 0.2)
        svc.like("celebrity")
    per_sub = [int(e.value) if (e := svc._counter_shard("celebrity", i).get(svc.counter_name("celebrity", i),
                                                                                clock.now_ms())) else 0
               for i in range(16)]
    nodes = sorted({svc._counter_shard("celebrity", i).name for i in range(16)})
    return {"lost_updates": _lost_updates(),
            "sharded": {"likes": 10_000, "sub_counters": 16, "per_sub_counter": per_sub, "sum": sum(per_sub),
                        "nodes_used": len(nodes), "max_sub_counter_per_s": round(max(per_sub) / 2.0)},
            "aggregation": _aggregation_lag()}


# ---------------------------------------------------------------------------
# 5. rate limiting one abusive key
# ---------------------------------------------------------------------------
def _abuse_run(mode: str) -> dict:
    clock = FakeClock(0)
    svc = HotKeyService(clock, Config(app_nodes=8, seed=7))
    if mode != "none":
        svc.limiter = KeyRateLimiter(50.0 if mode == "per_client_key" else 500.0, 20.0)
    rng = random.Random(7)
    t, stats = 0.0, {"abuser": [0, 0], "celebrity": [0, 0]}
    celeb_rate, abuse_rate, background = 2_400.0, 3_000.0, 2_000.0
    total = celeb_rate + abuse_rate + background
    while t < 3_000:
        t += -math.log(1.0 - rng.random()) / total * 1000
        clock.set(t)
        u = rng.random() * total
        if u < celeb_rate:
            who, key, client = "celebrity", "celebrity", f"fan-{rng.randrange(2_000)}"
        elif u < celeb_rate + abuse_rate:
            who, key, client = "abuser", "item-00042", "scraper-1"
        else:
            who, key, client = None, KEYS[rng.randrange(len(KEYS))], f"user-{rng.randrange(5_000)}"
        if mode == "per_key" and svc.limiter is not None:
            client = "*"  # a per-key limit: every client shares one bucket per key
        r = svc.get_item(key, app=rng.randrange(8), client=client)
        if who:
            stats[who][0] += 1
            stats[who][1] += r.status == "ok"
    svc.maybe_detect()
    return {"limit": mode, "abuser_sent": stats["abuser"][0], "abuser_served": stats["abuser"][1],
            "celebrity_sent": stats["celebrity"][0], "celebrity_served": stats["celebrity"][1],
            "hot_keys": sorted(svc.hot), "copies_of_abused_key": svc.splitter.copies("item-00042"),
            "rate_limited": svc.stats["rate_limited"]}


def rate_limiting() -> dict:
    """Example 5: one client sends 3,000 reads/s for one key; limit nothing, per key, or per (client, key)."""
    return {"runs": [_abuse_run(m) for m in ("none", "per_key", "per_client_key")],
            "per_key_limit_per_s": 500.0, "per_client_key_limit_per_s": 50.0}

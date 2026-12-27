"""The six worked examples. Each returns plain data (written to ``tests/regression/golden``).

1. :func:`measuring`: why averages lie, and exact sort vs log-linear histogram vs DDSketch vs Prometheus buckets.
2. :func:`aggregation`: averaging percentiles across hosts (wrong) vs merging histograms; per-shard
   percentiles and rebalancing the hottest shard; windowed vs cumulative; counter resets; clock skew.
3. :func:`coordinated_omission`: a 2 s stall measured by a closed loop, corrected, and by an open loop;
   open vs closed load models.
4. :func:`tail_at_scale`: fan-out math and simulation, hedged and tied requests.
5. :func:`queueing`: M/M/1 and M/M/c against simulation, the knee, Little's law, the USL fit.
6. :func:`capacity_plan`: forecast to instance count, error budgets and burn-rate alerts.

Every random choice has a seed and every clock is a :class:`FakeClock`, so
the numbers are the same on every machine.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import random

from latency.capacity import Forecast, Incident, alert_report, error_budget, error_series, plan
from latency.clock import FakeClock
from latency.histogram import LogLinearHistogram, WindowedHistogram, delta_since
from latency.loadgen import ServerModel, max_in_system, run_closed_schedule, run_closed_users, run_open, summarise
from latency.partitioning import plan_rebalance, shard_loads, stable_hash
from latency.queueing import (
    erlang_c,
    fit_usl,
    max_arrival_rate_for_slo,
    mmc,
    mmc_response_quantile,
    simulate_contended_service,
    simulate_mmc,
    usl_throughput,
)
from latency.service import Config, LatencyService
from latency.sketches import DDSketch, ExactQuantiles, PrometheusBuckets, exact_quantile
from latency.tail import ClusterModel, hedging_comparison, leaf_quantile_for_root, p_any_slow, round_floats
from latency.tail import simulate_fanout

QS = (0.5, 0.9, 0.99, 0.999, 0.9999)


def _us(ms: float) -> int:
    return int(round(ms * 1000))


def _pcts(sorted_ms: list[float], qs=(0.5, 0.9, 0.95, 0.99, 0.999)) -> dict:
    out = {}
    for q in qs:
        name = f"p{q * 100:.4f}".rstrip("0").rstrip(".")
        out[name] = exact_quantile(sorted_ms, q)
    return out


# ---------------------------------------------------------------------------
# 1. Measuring
# ---------------------------------------------------------------------------
def _mixture(rng: random.Random, parts) -> float:
    """One sample in ms from ``[(weight, median_ms, sigma), ...]`` (lognormal components)."""
    u = rng.random()
    for w, median, sigma in parts:
        if u < w:
            return median * rng.lognormvariate(0, sigma)
        u -= w
    w, median, sigma = parts[-1]
    return median * rng.lognormvariate(0, sigma)


def measuring(n_requests: int = 10_000, n_dataset: int = 100_000, seed: int = 11) -> dict:
    """Why averages lie, and what each way of keeping latencies costs and gets wrong."""
    rng = random.Random(seed)
    bimodal = sorted(_mixture(rng, [(0.92, 8.0, 0.2), (0.08, 1000.0, 0.15)]) for _ in range(n_requests))
    mean_b = sum(bimodal) / len(bimodal)
    sigma = 0.25
    median_u = mean_b / math.exp(sigma ** 2 / 2)
    unimodal = sorted(median_u * rng.lognormvariate(0, sigma) for _ in range(n_requests))

    def describe(name: str, data: list[float]) -> dict:
        mean = sum(data) / len(data)
        return {"name": name, "count": len(data), "mean_ms": mean, **{f"{k}_ms": v for k, v in _pcts(data).items()},
                "max_ms": data[-1],
                "share_within_20_percent_of_mean": sum(1 for v in data if abs(v - mean) <= 0.2 * mean) / len(data)}

    averages = [describe("cache hit 92% at about 8 ms, miss 8% at about 1 s", bimodal),
                describe("one mode with the same mean", unimodal)]

    # The dataset every structure records: most requests fast, a slower mode, and a 1% tail near 1 s.
    data_rng = random.Random(seed + 1)
    values = [_us(_mixture(data_rng, [(0.90, 20.0, 0.5), (0.09, 120.0, 0.3), (0.01, 900.0, 0.2)]))
              for _ in range(n_dataset)]
    structures = [("exact (sort every sample)", ExactQuantiles()),
                  ("log-linear histogram, 2 digits", LogLinearHistogram(2)),
                  ("log-linear histogram, 3 digits", LogLinearHistogram(3)),
                  ("DDSketch, alpha 1%", DDSketch(0.01)),
                  ("Prometheus default buckets", PrometheusBuckets())]
    for v in values:
        for _, s in structures:
            s.record(v)
    exact = structures[0][1]
    truth = {q: exact.value_at_quantile(q) for q in QS}
    rows = []
    for name, s in structures:
        est = {q: s.value_at_quantile(q) for q in QS}
        errors = {q: abs(est[q] - truth[q]) / truth[q] for q in QS}
        rows.append({"structure": name, "memory_bytes": s.memory_bytes,
                     "values_ms": {f"p{q * 100:.4f}".rstrip("0").rstrip("."): est[q] / 1000 for q in QS},
                     "max_relative_error": max(errors.values()),
                     "p99_relative_error": errors[0.99],
                     "mergeable": "only by shipping every sample" if name.startswith("exact") else "add counts"})

    # Constant memory: the histogram's size does not depend on how many samples it holds.
    small = LogLinearHistogram(2)
    small.record(1000)
    layout = LogLinearHistogram(2)
    examples = []
    for v in (7, 100, 127, 128, 1_000, 12_345, 1_000_000, 3_600_000_000):
        i = layout.index_of(v)
        lo, hi = layout.bounds(i)
        examples.append({"value_us": v, "index": i, "bucket_low_us": lo, "bucket_high_us": hi,
                         "width_over_low": (hi - lo + 1) / lo if lo else 0.0})
    return round_floats({
        "averages": averages,
        "dataset": {"samples": n_dataset, "mix": "90% about 20 ms, 9% about 120 ms, 1% about 900 ms (lognormal)"},
        "structures": rows,
        "layout": {"precision_bits_by_digits": {str(d): LogLinearHistogram(d).bits for d in (1, 2, 3)},
                   "buckets_by_digits": {str(d): LogLinearHistogram(d).buckets for d in (1, 2, 3)},
                   "memory_bytes_by_digits": {str(d): LogLinearHistogram(d).memory_bytes for d in (1, 2, 3)},
                   "memory_with_one_sample": small.memory_bytes,
                   "memory_with_all_samples": structures[1][1].memory_bytes,
                   "relative_error_bound": layout.relative_error,
                   "examples": examples},
    }, 6)


# ---------------------------------------------------------------------------
# 2. Aggregation across hosts, shards, windows and clocks
# ---------------------------------------------------------------------------
def _host_case(name: str, slow_requests: int, seed: int) -> dict:
    """Three healthy hosts and one slow one, through the real service: merged vs averaged p99."""
    clock = FakeClock(1_000_000)
    svc = LatencyService(clock, Config())
    rng = random.Random(seed)
    pooled: list[float] = []
    spec = [("web-1", 30_000, 20.0, 0.35), ("web-2", 30_000, 20.0, 0.35), ("web-3", 30_000, 20.0, 0.35),
            ("web-4-slow", slow_requests, 300.0, 0.4)]
    for host, n, median, sigma in spec:
        batch = [round(median * rng.lognormvariate(0, sigma), 3) for _ in range(n)]
        pooled.extend(_us(v) / 1000 for v in batch)
        for i in range(0, n, 10_000):
            svc.ingest("checkout", host, batch[i:i + 10_000])
    q = svc.query("checkout", (0.5, 0.99), per_host=True)
    pooled.sort()
    host_p99 = {h: v["percentiles_ms"]["p99"] for h, v in q["per_host"].items()}
    return {
        "case": name,
        "requests_per_host": {h: v["count"] for h, v in q["per_host"].items()},
        "host_p99_ms": host_p99,
        "average_of_host_p99_ms": q["average_of_host_percentiles_ms"]["p99"],
        "max_of_host_p99_ms": max(host_p99.values()),
        "merged_histogram_p99_ms": q["percentiles_ms"]["p99"],
        "exact_pooled_p99_ms": exact_quantile(pooled, 0.99),
        "share_of_requests_on_slow_host": slow_requests / (90_000 + slow_requests),
    }


def _shards(seed: int) -> dict:
    """A sharded backend: per-shard M/M/4 queues under Zipf tenant load, before and after rebalancing."""
    shards, workers, service_ms, total_rate, tenants, zipf_s = 8, 4, 2.0, 9_600.0, 160, 0.9
    mu = 1000 / service_ms
    capacity = workers * mu
    weights = [1 / (k + 1) ** zipf_s for k in range(tenants)]
    loads = {f"tenant-{k:03d}": total_rate * w / sum(weights) for k, w in enumerate(weights)}

    def measure(owner, rng_seed: int) -> dict:
        rng = random.Random(rng_seed)
        per = shard_loads(loads, owner, shards)
        hists = []
        samples_total = 100_000
        for s, lam in enumerate(per):
            h = LogLinearHistogram(2)
            n = round(samples_total * lam / total_rate)
            pw = erlang_c(workers, lam / mu) if lam < capacity else 1.0
            theta = workers * mu - lam
            for _ in range(n):
                t = rng.expovariate(mu)
                if rng.random() < pw:
                    t += rng.expovariate(theta)
                h.record(_us(t * 1000))
            hists.append(h)
        merged = LogLinearHistogram(2)
        for h in hists:
            merged.merge(h)
        g99 = merged.value_at_quantile(0.99)
        rows = []
        slow_total = merged.total - merged.count_le(g99)
        for s, h in enumerate(hists):
            slow = h.total - h.count_le(g99)
            rows.append({"shard": s, "utilisation": per[s] / capacity, "requests": h.total,
                         "p50_ms": h.value_at_quantile(0.5) / 1000, "p99_ms": h.value_at_quantile(0.99) / 1000,
                         "share_of_global_slowest_1_percent": slow / slow_total if slow_total else 0.0})
        hottest = max(rows, key=lambda r: r["utilisation"])
        return {"shards": rows, "global_p50_ms": merged.value_at_quantile(0.5) / 1000, "global_p99_ms": g99 / 1000,
                "hottest_shard": hottest["shard"],
                "hottest_share_of_requests": hottest["requests"] / merged.total,
                "hottest_share_of_slowest_1_percent": hottest["share_of_global_slowest_1_percent"],
                "average_of_shard_p99_ms": sum(r["p99_ms"] for r in rows) / len(rows)}

    def home(key: str) -> int:
        return stable_hash(key) % shards

    before = measure(home, seed)
    moves = plan_rebalance(loads, home, shards, capacity, target=0.7)
    placement = moves.pop("placement")
    after = measure(lambda k: placement[k], seed)
    return {"shards": shards, "workers_per_shard": workers, "service_ms": service_ms,
            "shard_capacity_per_s": capacity, "total_rate_per_s": total_rate, "tenants": tenants, "zipf_s": zipf_s,
            "largest_tenant_per_s": max(loads.values()), "before": before,
            "rebalance": {"target_utilisation": 0.7, "moves": moves["moves"],
                          "moved_share_of_load": moves["moved_share_of_load"],
                          "moved_share_of_tenants": moves["moved_share_of_keys"],
                          "too_big_to_move": moves["too_big_to_move"]},
            "after": after}


def _windows(seed: int) -> dict:
    """One host: an hour of normal traffic, then a 5 minute regression. Window vs cumulative vs deltas."""
    clock = FakeClock(0)
    svc = LatencyService(clock, Config())
    rng = random.Random(seed)
    local = LogLinearHistogram(2)  # the host's own cumulative histogram (what a scrape reads)
    snapshots = {}
    restarted = LogLinearHistogram(2)
    per_s = 50
    for second in range(65 * 60):
        bad = second >= 60 * 60
        batch = []
        for _ in range(per_s):
            if bad and rng.random() < 0.10:
                batch.append(round(600 * rng.lognormvariate(0, 0.2), 3))
            else:
                batch.append(round(20 * rng.lognormvariate(0, 0.35), 3))
        clock.set(second * 1000 + 999)
        svc.ingest("search", "web-1", batch, timestamp_ms=second * 1000 + 500)
        for v in batch:
            local.record(_us(v))
            if second >= 62 * 60:
                restarted.record(_us(v))
        if second + 1 in (60 * 60, 62 * 60, 65 * 60):
            snapshots[second + 1] = local.copy()
    clock.set(65 * 60 * 1000)
    win60 = svc.query("search", (0.99,), window_ms=60_000)
    win300 = svc.query("search", (0.99,), window_ms=300_000)
    cum = svc.query("search", (0.99,))
    delta, reset = delta_since(snapshots[3900], snapshots[3600])
    # The host restarts at minute 62: its cumulative histogram starts again from zero.
    after_restart_delta, reset_seen = delta_since(restarted, snapshots[3600])
    naive_counts_negative = sum(1 for lo, hi, c in snapshots[3600].nonzero()
                                if restarted.counts[restarted.index_of(lo)] < c)
    return {
        "requests_per_s": per_s, "normal_minutes": 60, "regression_minutes": 5,
        "regression": "10% of requests take about 600 ms",
        "p99_last_60s_ms": win60["percentiles_ms"]["p99"], "count_last_60s": win60["count"],
        "p99_last_300s_ms": win300["percentiles_ms"]["p99"],
        "p99_since_start_ms": cum["percentiles_ms"]["p99"], "count_since_start": cum["count"],
        "delta_of_cumulative_snapshots": {"from_min": 60, "to_min": 65, "count": delta.total,
                                          "p99_ms": delta.value_at_quantile(0.99) / 1000, "reset_detected": reset},
        "counter_reset": {"restart_at_min": 62, "buckets_that_went_down": naive_counts_negative,
                          "reset_detected": reset_seen, "delta_count_after_reset_handling": after_restart_delta.total,
                          "samples_lost_between_last_scrape_and_restart": 2 * 60 * per_s},
    }


def _clocks(seed: int) -> dict:
    """Two hosts see the same 10 s spike; host B's clock runs 25 s ahead. 60 s windows."""
    rng = random.Random(seed)
    skew_ms = 25_000
    interval = 60_000
    out = {}
    for label, b_offset in (("host clocks in sync", 0), ("host B 25 s ahead", skew_ms)):
        hist = {"A": WindowedHistogram(interval, 10), "B": WindowedHistogram(interval, 10)}
        for host, offset in (("A", 0), ("B", b_offset)):
            for i in range(120 * 100):  # 100 requests a second for 120 s
                t = i * 10
                spike = 50_000 <= t < 60_000
                v = _us(800 * rng.lognormvariate(0, 0.1) if spike else 20 * rng.lognormvariate(0, 0.35))
                hist[host].record(v, t + offset, 200_000)
        windows = []
        for w in (0, 1):
            m = LogLinearHistogram(2)
            for h in hist.values():
                s = h.slot(w)
                if s is not None:
                    m.merge(s)
            windows.append({"window": f"{w * 60}-{w * 60 + 60} s", "count": m.total,
                            "p99_ms": m.value_at_quantile(0.99) / 1000,
                            "samples_above_500_ms": m.total - m.count_le(500_000)})
        out[label] = windows
    clock = FakeClock(60_000)
    svc = LatencyService(clock, Config())
    refused = svc.ingest("checkout", "host-b", [20.0], timestamp_ms=60_000 + skew_ms)
    accepted = svc.ingest("checkout", "host-b", [20.0], timestamp_ms=60_000 + 4_000)
    out["service_check"] = {"timestamp_25s_ahead": refused.status, "timestamp_4s_ahead": accepted.status,
                            "max_future_skew_ms": Config().max_future_skew_ms}
    return out


def aggregation(seed: int = 21) -> dict:
    """Combining latency across hosts, shards, windows and clocks: the right way and the wrong ones."""
    return round_floats({
        "hosts": [_host_case("slow host carries 10% of requests", 10_000, seed),
                  _host_case("slow host carries 0.2% of requests", 200, seed + 1)],
        "shards": _shards(seed + 2),
        "windows": _windows(seed + 3),
        "clocks": _clocks(seed + 4),
    }, 4)


# ---------------------------------------------------------------------------
# 3. Coordinated omission
# ---------------------------------------------------------------------------
def coordinated_omission(seed: int = 31) -> dict:
    """A 2 s stall at t = 50 s, measured four ways; then open vs closed load on the same server."""
    duration = 100_000.0
    rate = 100.0
    interval_ms = 1000 / rate
    server = ServerModel(workers=1, base_ms=1.0, extra_ms=0.8, stalls=[(50_000.0, 2_000.0)])
    naive = run_closed_schedule(server, 1, rate, duration, seed, catch_up=False)
    sched = run_closed_schedule(server, 1, rate, duration, seed, catch_up=True)
    opened = run_open(server, rate, duration, seed, poisson=False)
    hdr = LogLinearHistogram(2)
    for r in naive:
        hdr.record_corrected(_us(r.measured_ms), _us(interval_ms))

    def hist_row(h: LogLinearHistogram) -> dict:
        return {"count": h.total, "mean_ms": h.mean() / 1000,
                **{f"{k}_ms": v / 1000 for k, v in h.percentiles((0.5, 0.95, 0.99, 0.999)).items()},
                "max_ms": h.max / 1000}

    def row(name: str, lat: list[float]) -> dict:
        s = summarise(lat, duration)
        return {"name": name, "count": s["count"], "mean_ms": s["mean_ms"], "p50_ms": s["p50_ms"],
                "p95_ms": s["p95_ms"], "p99_ms": s["p99_ms"], "p99.9_ms": s["p99_9_ms"], "max_ms": s["max_ms"]}

    hdr_row = {"name": "same samples, record_corrected(expected interval 10 ms)", **hist_row(hdr)}
    stall_rows = [
        row("closed loop, waits then continues, measured from send", [r.measured_ms for r in naive]),
        hdr_row,
        row("closed loop keeping its schedule, measured from send", [r.measured_ms for r in sched]),
        row("closed loop keeping its schedule, measured from intended start", [r.corrected_ms for r in sched]),
        row("open loop (a request every 10 ms regardless)", [r.corrected_ms for r in opened]),
    ]
    # Open vs closed on an M/M/1-like server (exponential service, mean 1 ms: 1,000 requests/s at 100%).
    mm1 = ServerModel(workers=1, base_ms=0.0, extra_ms=1.0)
    models = []
    think = 50.0
    dur = 30_000.0
    for offered in (500, 800, 900, 950, 1_100):
        o = run_open(mm1, offered, dur, seed + offered)
        # Throughput is what finished inside the run: past 100% the rest is still queued when it ends.
        so = summarise([r.corrected_ms for r in o], dur, completed=sum(1 for r in o if r.done_ms <= dur))
        users = round(offered * (think + 1.0) / 1000)
        c = run_closed_users(mm1, users, think, dur, seed + offered)
        sc = summarise([r.corrected_ms for r in c], dur, completed=sum(1 for r in c if r.done_ms <= dur))
        models.append({
            "offered_per_s": offered,
            "open": {"throughput_per_s": so["throughput_per_s"], "mean_ms": so["mean_ms"], "p99_ms": so["p99_ms"],
                     "max_in_system": max_in_system(o)},
            "closed": {"users": users, "think_ms": think, "throughput_per_s": sc["throughput_per_s"],
                       "mean_ms": sc["mean_ms"], "p99_ms": sc["p99_ms"], "max_in_system": max_in_system(c),
                       "littles_law_response_ms": users / sc["throughput_per_s"] * 1000 - think},
        })
    return round_floats({
        "server": {"workers": 1, "service": "1 ms + Exp(0.8 ms)", "stall": "2,000 ms at t = 50 s",
                   "rate_per_s": rate, "duration_s": duration / 1000},
        "stall": stall_rows,
        "missing_requests_naive": len(sched) - len(naive),
        "open_vs_closed": {"server": "one worker, exponential service, mean 1 ms (1,000/s at 100%)",
                           "duration_s": dur / 1000, "rows": models},
    }, 4)


# ---------------------------------------------------------------------------
# 4. Tail at scale
# ---------------------------------------------------------------------------
def tail_at_scale(seed: int = 41) -> dict:
    """1 - 0.99^N, a fan-out simulation, and hedged/tied requests on a cluster of queues."""
    math_rows = [{"fanout": n, "share_of_requests_slower_than_leaf_p99": p_any_slow(n),
                  "leaf_quantile_equal_to_root_p99": leaf_quantile_for_root(n)}
                 for n in (1, 2, 5, 10, 20, 50, 100, 1000)]
    sims = [simulate_fanout(n, req, seed + n) for n, req in ((1, 20_000), (10, 5_000), (100, 2_000))]
    model = ClusterModel()
    hedging = hedging_comparison(model, (0.4, 0.7), 5_000.0, seed)
    return round_floats({
        "math": math_rows,
        "leaf": "lognormal around 10 ms; 1 in 100 answers takes about 1 s",
        "simulation": sims,
        "cluster": {"servers": model.servers, "service": "0.5 ms + Exp(0.5 ms); 1% take 50 ms",
                    "mean_service_ms": model.mean_service_ms, "duration_s": 5.0, "cancel_delay_ms": 0.2},
        "hedging": hedging,
    }, 4)


# ---------------------------------------------------------------------------
# 5. Queueing
# ---------------------------------------------------------------------------
def queueing(seed: int = 51) -> dict:
    """Formulas against simulation for M/M/1 and M/M/8; Little's law; the USL fit."""
    rows = []
    for c in (1, 8):
        for rho in (0.5, 0.6, 0.7, 0.8, 0.9, 0.95):
            lam = rho * c  # mu = 1 per worker: times are in multiples of the mean service time
            m = mmc(lam, 1.0, c)
            sim = simulate_mmc(lam, 1.0, c, 200_000, seed + int(rho * 100) + c)
            rows.append({
                "workers": c, "utilisation": rho, "p_wait": m["p_wait"],
                "mean_response_formula": m["mean_response"], "mean_response_simulated": sim["mean_response"],
                "p99_response_formula": mmc_response_quantile(lam, 1.0, c, 0.99),
                "p99_response_simulated": sim["response_p99"],
                "littles_law": {"items_in_system_sampled": sim["mean_in_system_sampled"],
                                "arrival_rate_x_response": sim["littles_law_rate_x_response"],
                                "formula": m["mean_in_system"]},
            })
    knee = []
    for rho in (0.5, 0.6, 0.7, 0.75, 0.8, 0.85, 0.9, 0.95, 0.99):
        knee.append({"utilisation": rho, "mm1_mean_x_service": 1 / (1 - rho),
                     "mm1_extra_per_1_percent": (1 / (1 - rho - 0.01) - 1 / (1 - rho)) if rho < 0.99 else None,
                     "mm1_p99_x_service": mmc_response_quantile(rho, 1.0, 1, 0.99),
                     "mm8_p99_x_service": mmc_response_quantile(rho * 8, 1.0, 8, 0.99)})
    pooling = []
    for c in (1, 2, 4, 8, 16, 32):
        lam = max_arrival_rate_for_slo(1.0, c, 0.99, 10.0)
        pooling.append({"workers": c, "max_utilisation_for_p99_under_10x_service": lam / c})
    points = []
    for n in (1, 2, 4, 8, 12, 16, 24, 32, 48, 64):
        points.append((n, simulate_contended_service(n, 20_000, seed + n)["throughput_per_s"]))
    fit_on = [p for p in points if p[0] <= 32]
    fit = fit_usl(fit_on)
    best = max(points, key=lambda p: p[1])
    usl_rows = [{"concurrency": n, "measured_per_s": x,
                 "usl_per_s": usl_throughput(n, fit["x1"], fit["sigma"], fit["kappa"]),
                 "used_for_fit": n <= 32} for n, x in points]
    return round_floats({
        "mmc": rows,
        "knee": knee,
        "pooling": pooling,
        "usl": {"service": "4 ms parallel work, then a global lock for 0.4 ms + 0.005 ms x (N - 1) (Exp times)",
                "points": usl_rows, "sigma": fit["sigma"], "kappa": fit["kappa"],
                "fit_max_relative_error": fit["max_relative_error"],
                "predicted_peak_concurrency": fit["peak_concurrency"],
                "predicted_peak_per_s": fit["peak_throughput"],
                "measured_best_concurrency": best[0], "measured_best_per_s": best[1]},
    }, 4)


# ---------------------------------------------------------------------------
# 6. Capacity plan and error budgets
# ---------------------------------------------------------------------------
def capacity_plan(seed: int = 61) -> dict:
    """A worked plan, the same plan with a load-test ceiling, and burn-rate alerts over 11 days."""
    base = plan(Forecast())
    capped = plan(Forecast(load_test_max_per_instance=180.0))
    day = 1440
    per_min = 1_000
    slo = 0.999
    incidents = [Incident("fast burn: 30% errors for 15 min", day + 10 * 60, 15, 0.30),
                 Incident("slow burn: 0.5% errors for 36 h", 5 * day + 8 * 60, 36 * 60, 0.005),
                 Incident("blip: 10% errors for 4 min", 9 * day + 12 * 60, 4, 0.10)]
    errors, totals = error_series(11 * day, per_min, 0.0002, incidents, seed)
    budget = error_budget(slo, 30, per_min)
    report = alert_report(errors, totals, slo, incidents)
    for policy in report:
        for inc, row in zip(incidents, policy["incidents"]):
            bad = sum(errors[inc.start_min:inc.start_min + inc.minutes])
            row["budget_spent"] = bad / budget["bad_requests"]
    burn_examples = [{"error_ratio": e, "burn_rate": e / (1 - slo),
                      "budget_gone_in_days": 30 / (e / (1 - slo))} for e in (0.001, 0.005, 0.0144, 0.10, 1.0)]
    return round_floats({
        "plan": base,
        "plan_with_load_test_ceiling": {"load_test_max_per_instance": 180.0,
                                        "per_instance": capped["per_instance"],
                                        "instances_per_region": capped["instances_per_region"],
                                        "instances_total": capped["instances_total"]},
        "error_budget": budget,
        "burn_rates": burn_examples,
        "alerting": {"slo": slo, "requests_per_min": per_min, "background_error_ratio": 0.0002, "days": 11,
                     "rules": [{"severity": s, "burn_rate": r, "long_window_min": lw, "short_window_min": sw}
                               for s, r, lw, sw in (("page", 14.4, 60, 5), ("page", 6.0, 360, 30),
                                                    ("ticket", 1.0, 4320, 360))],
                     "policies": report},
    }, 4)

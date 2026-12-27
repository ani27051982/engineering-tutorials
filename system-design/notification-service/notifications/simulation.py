"""Deterministic load test on a virtual clock: OTPs and order updates during a 1M-user campaign.

The simulation drives the real delivery tier of this folder
(:class:`~notifications.pipeline.DeliveryPipeline` with its partitions,
lanes, routers, circuit breakers, campaign fan-out, receipts and dedup keys)
with a modelled workload. Only time and the providers are simulated, so a
run with a million campaign recipients finishes in a few seconds and prints
the same numbers on every machine.

Workload (``WORKLOAD``):

* OTP login codes: SMS, transactional, Poisson at 50 per second, uniform users.
* Order updates: push, transactional, Poisson at 150 per second, Zipf(0.8)
  over 50,000 users, with a sequence number per user (the ordering check).
* A marketing campaign to 1,000,000 users on push from t = 10 s, 2% opted out,
  in batches of 500 (2,000 provider calls).
* Transactional traffic runs for 120 s; the run ends when everything is done.

Providers (``providers()``): two per channel. ``sms-a`` (the cheaper primary,
weight 3) is down from 20 s to 60 s: every call waits for a 500 ms connect
timeout. ``push-a`` and ``push-b`` allow 250 requests per second each and
answer 429 with ``Retry-After`` above that. Every provider has a small rate of
fast 503s and of read timeouts (ambiguous: half of them did send). Workers
crash after a successful call 0.1% of the time (the job is handed out again
after a 5 s visibility timeout). Receipts arrive up to 4 s late, 5% twice.

Each random stream has its own seed (arrivals, every provider, crashes and
receipts), so configurations see the same requests and differ only in what is
being compared.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import itertools
import random
from dataclasses import replace

from notifications.campaigns import TRANSACTIONAL, Campaign
from notifications.pipeline import DeliveryPipeline, EventLoop, PipelineConfig, PoolSpec, ProviderModel, ProviderSpec
from notifications.receipts import ReceiptTracker

WORKLOAD = {
    "duration_s": 120,
    "otp_per_s": 50.0,
    "order_per_s": 150.0,
    "order_users": 50_000,
    "zipf_s": 0.8,
    "campaign_audience": 1_000_000,
    "campaign_start_s": 10.0,
    "batch_size": 500,
    "outage": [20_000.0, 60_000.0, "connect_timeout"],
    "seed": 11,
}

FULL_POOLS = {
    "sms": PoolSpec(("sms",), partitions=16, workers=4, slots=32),
    "push": PoolSpec(("push",), partitions=32, workers=8, slots=32),
}
SHARED_POOL = {"all": PoolSpec(("sms", "push"), partitions=48, workers=12, slots=32)}

CONFIGS = [
    (PipelineConfig("1. one FIFO, shared workers, 1 provider/channel", lanes=False, ordered=False,
                    breakers=False, failover=False, campaign_rate=None, aimd=False, bulk_backlog=None), SHARED_POOL),
    (PipelineConfig("2. lanes + pools per channel, 1 provider/channel", breakers=False, failover=False), FULL_POOLS),
    (PipelineConfig("3. + 2 providers, failover, no breakers", breakers=False), FULL_POOLS),
    (PipelineConfig("4. + circuit breakers (full design)"), FULL_POOLS),
]


def providers(seed: int = 1, outage: tuple | None = None, ambiguous: float = 0.001,
              push_rate: float | None = 250.0) -> dict[str, list[ProviderSpec]]:
    """Two providers per channel; ``sms-a`` gets ``outage``."""
    out = tuple([tuple(outage)]) if outage else ()
    return {
        "sms": [
            ProviderSpec(ProviderModel("sms-a", 80.0, jitter_ms=40.0, rate_per_s=400.0, error_rate=0.002,
                                       ambiguous_rate=ambiguous, outages=out, seed=seed * 10 + 1), weight=3),
            ProviderSpec(ProviderModel("sms-b", 120.0, jitter_ms=50.0, rate_per_s=400.0, error_rate=0.002,
                                       ambiguous_rate=ambiguous, seed=seed * 10 + 2), weight=1),
        ],
        "push": [
            ProviderSpec(ProviderModel("push-a", 30.0, per_recipient_ms=0.3, jitter_ms=20.0, rate_per_s=push_rate,
                                       error_rate=0.005, ambiguous_rate=ambiguous, seed=seed * 10 + 3)),
            ProviderSpec(ProviderModel("push-b", 30.0, per_recipient_ms=0.3, jitter_ms=20.0, rate_per_s=push_rate,
                                       error_rate=0.005, ambiguous_rate=ambiguous, seed=seed * 10 + 4)),
        ],
    }


class Zipf:
    """Seeded Zipf(s) sampler over ``n`` user ids (inverse CDF by bisection)."""

    def __init__(self, n: int, s: float, rng: random.Random) -> None:
        """Ids ``u0`` (the most frequent) to ``u{n-1}``."""
        total, cdf = 0.0, []
        for i in range(1, n + 1):
            total += 1.0 / i ** s
            cdf.append(total)
        self._cdf = [c / total for c in cdf]
        self._rng = rng

    def sample(self) -> int:
        """One rank, 0-based."""
        return min(bisect.bisect_left(self._cdf, self._rng.random()), len(self._cdf) - 1)


def _drive_transactional(loop: EventLoop, pipe: DeliveryPipeline, wl: dict) -> None:
    """Schedule Poisson arrivals of OTPs and order updates until ``duration_s``."""
    end = wl["duration_s"] * 1_000.0
    rng_otp = random.Random(wl["seed"] * 101)
    rng_order = random.Random(wl["seed"] * 103)
    zipf = Zipf(wl["order_users"], wl["zipf_s"], random.Random(wl["seed"] * 107))
    otp_ids = itertools.count()
    seqs: dict[str, int] = {}

    def otp() -> None:
        user = f"p{rng_otp.randrange(10_000_000)}"
        pipe.submit("otp", "sms", user, TRANSACTIONAL, dedup_key=f"otp{next(otp_ids)}:sms")
        t = loop.now + rng_otp.expovariate(wl["otp_per_s"] / 1_000)
        if t < end:
            loop.at(t, otp)

    def order() -> None:
        user = f"u{zipf.sample()}"
        seq = seqs.get(user, 0)
        seqs[user] = seq + 1
        pipe.submit("order", "push", user, TRANSACTIONAL, dedup_key=f"order-{user}-{seq}:push", seq=seq)
        t = loop.now + rng_order.expovariate(wl["order_per_s"] / 1_000)
        if t < end:
            loop.at(t, order)

    if wl["otp_per_s"]:
        loop.at(rng_otp.expovariate(wl["otp_per_s"] / 1_000), otp)
    if wl["order_per_s"]:
        loop.at(rng_order.expovariate(wl["order_per_s"] / 1_000), order)


def _pct(h) -> dict[str, float]:
    return {k: round(v, 1) for k, v in h.percentiles().items()}


def run_config(cfg: PipelineConfig, pools: dict, wl: dict = WORKLOAD, crash_rate: float = 0.001,
               ambiguous: float = 0.001, tracker: ReceiptTracker | None = None,
               provider_kw: dict | None = None) -> tuple[dict, DeliveryPipeline]:
    """Run one configuration to completion; return its results (JSON-friendly) and the pipeline."""
    cfg = replace(cfg, crash_rate=crash_rate, seed=wl["seed"])
    loop = EventLoop()
    pipe = DeliveryPipeline(loop, cfg, pools, providers(wl["seed"], wl["outage"], ambiguous, **(provider_kw or {})),
                            tracker if tracker is not None else ReceiptTracker())
    _drive_transactional(loop, pipe, wl)
    campaign = None
    if wl["campaign_audience"]:
        campaign = Campaign("spring-sale", wl["campaign_audience"], wl["batch_size"], "push")
        pipe.start_campaign(campaign, wl["campaign_start_s"] * 1_000.0)
    loop.run()
    makespan_s = loop.now / 1_000
    c = pipe.counts
    total_calls = sum(sum(v.values()) for v in pipe.calls.values())
    failed_calls = sum(v["error"] + v["ambiguous"] for v in pipe.calls.values())
    window_s = cfg.window_ms / 1_000
    peak = max((w.get("recipients", 0) for w in pipe.windows.values()), default=0) / window_s
    camp = pipe.campaign
    result = {
        "config": cfg.name,
        "otp_ms": _pct(pipe.latency["otp"]),
        "order_ms": _pct(pipe.latency["order"]),
        "otp_count": pipe.latency["otp"].count,
        "order_count": pipe.latency["order"].count,
        "campaign_s": round((camp["finished_at"] - camp["started_at"]) / 1_000, 2) if camp else None,
        "campaign_recipients": (campaign.audience - camp["fanout"].opted_out) if camp else 0,
        "rate_cuts": camp["aimd"].cuts if camp and camp["aimd"] is not None else 0,
        "dead_lettered": c["dead_lettered"],
        "dead_by_kind": dict(sorted(pipe.dead_by_kind.items())),
        "provider_calls": total_calls,
        "provider_error_rate": round(failed_calls / total_calls, 4) if total_calls else 0.0,
        "throttled_429": c["throttled"],
        "failovers": c["failovers"],
        "crashes": c["crashes"],
        "reconciled": c["reconciled"],
        "sends_per_s": round(c["recipients_sent"] / makespan_s),
        "campaign_sends_per_s": round((campaign.audience - camp["fanout"].opted_out) * 1_000
                                      / (camp["finished_at"] - camp["started_at"])) if camp else 0,
        "peak_sends_per_s": round(peak),
        "duplicates": pipe.duplicates(),
        "ordering_violations": c["ordering_violations"],
        "makespan_s": round(makespan_s, 2),
        "providers": pipe.provider_summary(),
        "receipts": dict(sorted(pipe.tracker.counts.items())),
        "events": loop.events,
    }
    return result, pipe


def timeline(pipe: DeliveryPipeline, until_s: float = 120.0) -> list[dict]:
    """Per window: SMS calls per provider and outcome, and campaign recipients sent."""
    out = []
    w_s = pipe.cfg.window_ms / 1_000
    for idx in range(int(until_s / w_s)):
        win = pipe.windows.get(idx, {})
        out.append({
            "start_s": round(idx * w_s, 1),
            "sms_a_ok": int(win.get("sms-a:ok", 0)),
            "sms_a_failed": int(win.get("sms-a:error", 0) + win.get("sms-a:ambiguous", 0)),
            "sms_b_ok": int(win.get("sms-b:ok", 0)),
            "campaign_per_s": round(_campaign_recipients(win) / w_s),
            "otp_done": int(win.get("otp_done", 0)),
        })
    return out


def _campaign_recipients(win: dict) -> float:
    return win.get("recipients", 0) - win.get("otp_done", 0) - win.get("order_done", 0)


def run_main() -> dict:
    """The four configurations of the headline table, plus the timeline of the full design."""
    rows, timelines = [], {}
    for cfg, pools in CONFIGS:
        res, pipe = run_config(cfg, pools)
        rows.append(res)
        if cfg.name.startswith(("3.", "4.")):
            timelines[cfg.name] = timeline(pipe)
    return {"workload": WORKLOAD, "rows": rows, "timelines": timelines}


def run_exactly_once() -> dict:
    """Ordering, dedup keys and receipt merging under 2% read timeouts and 1% worker crashes."""
    wl = {**WORKLOAD, "duration_s": 30, "campaign_audience": 0, "outage": None}
    base = PipelineConfig("x", campaign_rate=None)
    rows = []
    for label, cfg, merge in [
        ("full design", base, "max"),
        ("no per-user ordering", replace(base, ordered=False), "max"),
        ("no dedup keys, retry anywhere", replace(base, dedup_keys=False), "max"),
        ("receipts merged last-writer-wins", base, "last"),
    ]:
        tracker = ReceiptTracker(merge)
        res, pipe = run_config(replace(cfg, name=label), FULL_POOLS, wl, crash_rate=0.01, ambiguous=0.02,
                               tracker=tracker)
        statuses = tracker.by_status()
        rows.append({
            "config": label,
            "messages": res["otp_count"] + res["order_count"],
            "crashes": res["crashes"],
            "ambiguous": sum(p["ambiguous"] for p in res["providers"].values()),
            "reconciled": res["reconciled"],
            "duplicates": res["duplicates"],
            "ordering_violations": res["ordering_violations"],
            "order_p99_ms": res["order_ms"]["p99"],
            "final_status": dict(sorted(statuses.items())),
            "receipts": res["receipts"],
        })
    return {"rows": rows}


def run_scaling() -> dict:
    """The campaign alone: completion time for 1, 4 and 16 push workers (4 partitions per worker)."""
    wl = {**WORKLOAD, "otp_per_s": 0.0, "order_per_s": 0.0, "campaign_start_s": 0.0, "outage": None}
    rows = []
    for workers in (1, 4, 16):
        pools = {"sms": PoolSpec(("sms",), 4, 1, 8),
                 "push": PoolSpec(("push",), partitions=4 * workers, workers=workers, slots=16)}
        cfg = PipelineConfig(f"{4 * workers} partitions, {workers} worker{'s' if workers > 1 else ''}", campaign_rate=None,
                             bulk_backlog=16 * workers, scan_rate=1_000_000.0)
        res, pipe = run_config(cfg, pools, wl, crash_rate=0.0, ambiguous=0.0, provider_kw={"push_rate": None})
        rows.append({
            "config": cfg.name,
            "partitions": 4 * workers,
            "workers": workers,
            "bulk_slots": workers * max(1, int(16 * cfg.bulk_worker_share)),
            "campaign_s": res["campaign_s"],
            "sends_per_s": round(res["campaign_recipients"] / res["campaign_s"]),
            "provider_calls": res["provider_calls"],
            "duplicates": res["duplicates"],
        })
    return {"rows": rows}


def run_all() -> dict:
    """Every table of ``make load-test`` (also the golden file ``load_simulation.json``)."""
    return {"main": run_main(), "exactly_once": run_exactly_once(), "scaling": run_scaling()}


__all__ = ["CONFIGS", "FULL_POOLS", "SHARED_POOL", "WORKLOAD", "Zipf", "providers", "run_all", "run_config",
           "run_exactly_once", "run_main", "run_scaling", "timeline"]

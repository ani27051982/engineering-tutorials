"""From a traffic forecast to an instance count, and SLO error-budget alerting.

**Instance count.** The chain of a capacity plan, each step a number you
can argue about:

1. forecast peak: today's peak QPS grown by ``(1 + monthly growth)^months``;
2. design peak: forecast x a safety factor (launches, retries, a forecast
   that was wrong);
3. per-region load: the design peak spread over the regions, and the load
   each region carries when **one region is down** (``peak / (regions - 1)``);
4. per-instance capacity: not the throughput at 100% but the highest
   arrival rate at which the latency SLO still holds, from the M/M/c model
   (:func:`latency.queueing.max_arrival_rate_for_slo`), capped at a share of
   the throughput measured by a load test (the USL peak);
5. instances per region: ``ceil(region load in failover / per-instance
   capacity) + 1`` (N+1: one instance can be down for a deploy or a crash
   while the region is carrying a failed region's traffic).

**Error budgets.** An SLO of 99.9% good requests over 30 days allows 0.1% bad
ones: the error budget. The *burn rate* is how fast it is spent: an error
ratio of ``e`` burns at ``e / (1 - SLO)``, so a burn rate of 1 spends exactly
the budget in 30 days and 14.4 spends 2% of it in one hour. The alerting
policy of the Google SRE workbook pages on a fast burn (14.4 over 1 hour
*and* over 5 minutes, or 6 over 6 hours and 30 minutes) and opens a ticket on
a slow one (1 over 3 days and 6 hours). The long window proves the problem
is real and big; the short window makes the alert stop soon after the
problem stops.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import random
from dataclasses import asdict, dataclass, replace

from latency.queueing import max_arrival_rate_for_slo, mmc, mmc_response_quantile


@dataclass
class Forecast:
    """Inputs of a capacity plan (all rates in requests per second)."""

    current_peak_qps: float = 20_000
    monthly_growth: float = 0.05
    months: int = 12
    safety_factor: float = 1.25
    regions: int = 3
    survive_region_loss: bool = True
    mean_service_ms: float = 20.0
    workers_per_instance: int = 4
    slo_quantile: float = 0.99
    slo_latency_ms: float = 120.0
    load_test_max_per_instance: float | None = None  # measured peak (USL); None = not measured
    load_test_headroom: float = 0.8  # use at most this share of the measured peak
    spare_instances: int = 1  # N+1


#: Allowed range of each number in a :class:`Forecast` (a plan request comes from outside).
_LIMITS = {
    "current_peak_qps": (1e-3, 1e12), "monthly_growth": (-0.99, 10), "months": (0, 600), "safety_factor": (1e-3, 1e3),
    "regions": (1, 1_000), "mean_service_ms": (1e-6, 1e6), "workers_per_instance": (1, 10_000),
    "slo_quantile": (0.01, 0.999999), "slo_latency_ms": (1e-6, 1e9), "load_test_max_per_instance": (1e-3, 1e12),
    "load_test_headroom": (0.01, 1), "spare_instances": (0, 1_000_000),
}
_WHOLE = ("months", "regions", "workers_per_instance", "spare_instances")


def check_forecast(f: Forecast) -> None:
    """Raise ``ValueError`` naming the first field that is not a number in its range."""
    if not isinstance(f.survive_region_loss, bool):
        raise ValueError("survive_region_loss must be true or false")
    for name, (lo, hi) in _LIMITS.items():
        v = getattr(f, name)
        if v is None and name == "load_test_max_per_instance":
            continue
        if isinstance(v, bool) or not isinstance(v, (int, float)) or not lo <= v <= hi:
            raise ValueError(f"{name} must be a number from {lo:g} to {hi:g}")
        if name in _WHOLE and v != int(v):
            raise ValueError(f"{name} must be a whole number")
    if f.survive_region_loss and f.regions < 2:
        raise ValueError("surviving a region loss needs at least two regions")


def per_instance_capacity(f: Forecast) -> dict:
    """Highest arrival rate per instance that meets the latency SLO, and what limits it."""
    mu = 1000 / f.mean_service_ms
    c = f.workers_per_instance
    slo_rate = max_arrival_rate_for_slo(mu, c, f.slo_quantile, f.slo_latency_ms / 1000)
    cap, limit = slo_rate, "latency SLO (M/M/c)"
    if f.load_test_max_per_instance is not None:
        measured = f.load_test_max_per_instance * f.load_test_headroom
        if measured < cap:
            cap, limit = measured, "load test peak x headroom"
    return {"throughput_at_100_percent": c * mu, "slo_limited_rate": slo_rate,
            "max_utilisation_for_slo": slo_rate / (c * mu), "capacity": cap, "limited_by": limit}


def plan(f: Forecast) -> dict:
    """The whole chain from forecast to instances, with the utilisation and p99 it leads to.

    ``region_down_and_one_instance_down`` is what really happens with one
    region and one instance lost, whatever the plan prepared for: a queue that
    is not stable then has an infinite ``p_latency_ms`` (``null`` in JSON). It
    is ``None`` with a single region, where nothing is left.
    """
    check_forecast(f)
    f = replace(f, **{name: int(getattr(f, name)) for name in _WHOLE})  # 3.0 from JSON means 3
    try:
        forecast = f.current_peak_qps * (1 + f.monthly_growth) ** f.months
        design = forecast * f.safety_factor
    except OverflowError:
        design = math.inf
    if design > 1e15:
        raise ValueError("the forecast is out of range: check monthly_growth and months")
    per_region = design / f.regions
    failover = design / (f.regions - 1) if f.survive_region_loss else per_region
    inst = per_instance_capacity(f)
    if inst["capacity"] <= 0:
        raise ValueError("the latency SLO cannot be met: even an idle instance is slower at this quantile")
    base = math.ceil(failover / inst["capacity"])
    per_region_instances = base + f.spare_instances
    total = per_region_instances * f.regions
    mu = 1000 / f.mean_service_ms
    c = f.workers_per_instance

    def at(load_per_region: float, instances: int) -> dict:
        if instances < 1:
            return {"per_instance_qps": math.inf, "utilisation": math.inf, "p_latency_ms": math.inf}
        lam = load_per_region / instances
        m = mmc(lam, mu, c)
        p = mmc_response_quantile(lam, mu, c, f.slo_quantile) * 1000 if m["stable"] else math.inf
        return {"per_instance_qps": lam, "utilisation": m["rho"], "p_latency_ms": p}

    naive = math.ceil(design / inst["throughput_at_100_percent"])
    return {
        "inputs": asdict(f),
        "forecast_peak_qps": forecast,
        "design_peak_qps": design,
        "per_region_qps": per_region,
        "per_region_qps_in_failover": failover,
        "per_instance": inst,
        "instances_per_region": per_region_instances,
        "instances_total": total,
        "normal_peak": at(per_region, per_region_instances),
        "region_down_and_one_instance_down": (at(design / (f.regions - 1), per_region_instances - 1)
                                              if f.regions > 1 else None),
        "naive_plan": {"instances_total": naive, "why_wrong": "sized at 100% utilisation, one region, no spare",
                       **at(design, naive)},
    }


# ---------------------------------------------------------------------------
# Error budgets and burn-rate alerts
# ---------------------------------------------------------------------------
#: (severity, burn rate, long window min, short window min), from the Google SRE workbook.
MULTIWINDOW = (("page", 14.4, 60, 5), ("page", 6.0, 360, 30), ("ticket", 1.0, 4320, 360))


def burn_rate(error_ratio: float, slo: float) -> float:
    """How many times faster than "exactly on budget" the budget is being spent."""
    return error_ratio / (1 - slo)


def error_budget(slo: float, days: int, requests_per_min: float) -> dict:
    """The budget as a share, as a number of bad requests and as minutes of full outage."""
    total = requests_per_min * days * 1440
    return {"slo": slo, "days": days, "bad_share": 1 - slo, "bad_requests": total * (1 - slo),
            "full_outage_minutes": days * 1440 * (1 - slo)}


def _poisson(rng: random.Random, lam: float) -> int:
    """Knuth's method; fine for the small means of background errors."""
    limit, k, p = math.exp(-lam), 0, 1.0
    while True:
        p *= rng.random()
        if p <= limit:
            return k
        k += 1


@dataclass
class Incident:
    """A stretch of minutes with an error ratio."""

    name: str
    start_min: int
    minutes: int
    error_ratio: float


def error_series(minutes: int, per_min: int, background: float, incidents: list[Incident],
                 seed: int) -> tuple[list[int], list[int]]:
    """``(errors, totals)`` per minute: Poisson background errors plus the incidents' error ratios."""
    rng = random.Random(seed)
    errors = [_poisson(rng, per_min * background) for _ in range(minutes)]
    totals = [per_min] * minutes
    for inc in incidents:
        for m in range(inc.start_min, min(minutes, inc.start_min + inc.minutes)):
            errors[m] = max(errors[m], round(per_min * inc.error_ratio))
    return errors, totals


def evaluate_policy(errors: list[int], totals: list[int], slo: float, rules) -> list[tuple[int, str]]:
    """Minutes at which any rule fires: ``[(minute, severity), ...]`` (highest severity per minute)."""
    pe, pt = [0], [0]
    for e, t in zip(errors, totals):
        pe.append(pe[-1] + e)
        pt.append(pt[-1] + t)

    def ratio(m: int, w: int) -> float:
        lo = max(0, m + 1 - w)
        tot = pt[m + 1] - pt[lo]
        return (pe[m + 1] - pe[lo]) / tot if tot else 0.0

    fired = []
    for m in range(len(errors)):
        sev = None
        for severity, rate, long_w, short_w in rules:
            if burn_rate(ratio(m, long_w), slo) > rate and (short_w is None or
                                                            burn_rate(ratio(m, short_w), slo) > rate):
                if severity == "page" or sev is None:
                    sev = severity
        if sev:
            fired.append((m, sev))
    return fired


POLICIES = {
    "error ratio above 0.1% over 5 min": (("page", 1.0, 5, 5),),
    "burn rate 14.4 over 1 hour only": (("page", 14.4, 60, None),),
    "multi-window, multi-burn-rate": MULTIWINDOW,
}


def alert_report(errors: list[int], totals: list[int], slo: float, incidents: list[Incident],
                 grace_min: int = 360) -> list[dict]:
    """Per policy: how fast each incident paged (or ticketed), how long the page outlived it, and noise.

    An alert episode counts as explained when it overlaps an incident or the
    ``grace_min`` minutes after it; any other episode is noise.
    """
    out = []
    for name, rules in POLICIES.items():
        fired = dict(evaluate_policy(errors, totals, slo, rules))
        minutes = sorted(fired)
        episodes = []
        for m in minutes:
            if episodes and episodes[-1][1] == m - 1:
                episodes[-1][1] = m
            else:
                episodes.append([m, m])
        per_incident = []
        for inc in incidents:
            end = inc.start_min + inc.minutes
            window = [m for m in minutes if inc.start_min <= m < end + grace_min]
            pages = [m for m in window if fired[m] == "page"]
            per_incident.append({
                "incident": inc.name,
                "budget_spent": None,  # filled by the caller, which knows the budget
                "first_alert_after_min": window[0] - inc.start_min if window else None,
                "first_alert_severity": fired[window[0]] if window else None,
                "paged_after_min": pages[0] - inc.start_min if pages else None,
                "page_still_firing_after_end_min": max(0, pages[-1] + 1 - end) if pages else None,
                "any_alert_after_end_min": max(0, window[-1] + 1 - end) if window else None,
            })
        noise = [e for e in episodes
                 if not any(e[0] < i.start_min + i.minutes + grace_min and e[1] >= i.start_min for i in incidents)]
        out.append({"policy": name, "alert_episodes": len(episodes), "noise_episodes": len(noise),
                     "pages": sum(1 for e in episodes if any(fired[m] == "page" for m in range(e[0], e[1] + 1))),
                     "incidents": per_incident})
    return out

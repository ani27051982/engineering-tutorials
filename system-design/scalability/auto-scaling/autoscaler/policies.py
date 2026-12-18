"""Scaling policies: from what the metrics say to how many instances there should be.

Every policy answers one question, ``recommend(view)``: given the current
desired size, the instances that exist and the aggregated metrics, how many
instances should run? The controller (:mod:`autoscaler.controller`) then
stabilises, rate-limits and clamps that number. The policies:

* :class:`FixedPolicy`: no autoscaling (the baseline: sized for the peak).
* :class:`ThresholdPolicy`: "CPU above 70%: add one; below 30%: remove one",
  as in AWS simple scaling. Slow on a spike (one step per decision, usually
  with a cooldown) and easy to make flap.
* :class:`StepPolicy`: bigger steps for bigger breaches (AWS step scaling).
* :class:`TargetTrackingPolicy`: the Kubernetes HPA formula
  ``desired = ceil(current * metric / target)`` with a tolerance band (no
  change while the ratio is within 10% of 1). Instances that are not ready
  yet count as using nothing, so a scale-up already in flight is not
  repeated (the HPA does the same when it scales up).
  Proportional metrics (CPU, in flight, backlog, requests per instance) are
  summed over the ready instances: ``ceil(total / target)``.
* :class:`PredictivePolicy`: a seasonal forecast of the arrival rate,
  ``lead_s`` ahead (boot plus warm-up), times a safety margin, divided by the
  capacity of one instance at its target utilisation; the larger of that and
  a reactive policy wins (as AWS combines predictive and dynamic scaling).
* :class:`ScheduledPolicy`: a minimum size for known windows (a sale, a
  batch job, a match), on top of a reactive policy.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from dataclasses import dataclass

from autoscaler.signals import Aggregate

PROPORTIONAL = ("cpu", "in_flight", "backlog", "rps")


@dataclass(frozen=True)
class View:
    """What a policy sees."""

    now: float
    desired: int
    active: int       # booting + starting + ready
    ready: int
    min_size: int
    max_size: int
    agg: Aggregate


@dataclass(frozen=True)
class Recommendation:
    """A policy's answer, with the reason the controller logs."""

    desired: int
    reason: str
    metric: str | None = None
    value: float | None = None


class Policy:
    """Base class: ``recommend`` must be a pure function of the view (the controller may call it often)."""

    name = "policy"
    metric: str | None = None

    def recommend(self, view: View) -> Recommendation:  # pragma: no cover - interface
        raise NotImplementedError


class FixedPolicy(Policy):
    """Always ``n`` instances: what you run without an autoscaler."""

    def __init__(self, n: int) -> None:
        self.n = n
        self.name = f"fixed {n}"

    def recommend(self, view: View) -> Recommendation:
        return Recommendation(self.n, "fixed size")


class ThresholdPolicy(Policy):
    """Add ``step`` above ``high``, remove ``step`` below ``low``, else hold (relative to desired)."""

    def __init__(self, metric: str = "cpu", high: float = 0.70, low: float = 0.30, step: int = 1) -> None:
        if not low < high:
            raise ValueError("low must be below high")
        self.metric, self.high, self.low, self.step = metric, high, low, step
        self.name = f"threshold {metric} >{high:g} +{step}, <{low:g} -{step}"

    def recommend(self, view: View) -> Recommendation:
        m = view.agg.value(self.metric)
        if m > self.high:
            return Recommendation(view.desired + self.step, f"{self.metric} {m:.3f} > {self.high:g}", self.metric, m)
        if m < self.low:
            return Recommendation(view.desired - self.step, f"{self.metric} {m:.3f} < {self.low:g}", self.metric, m)
        return Recommendation(view.desired, f"{self.metric} {m:.3f} inside [{self.low:g}, {self.high:g}]",
                              self.metric, m)


def _adjust(current: int, adjustment: float) -> int:
    """An int adds or removes instances; a float is a share of ``current`` (rounded away from zero)."""
    if isinstance(adjustment, int):
        return adjustment
    delta = math.ceil(abs(adjustment) * current)
    return max(1, delta) if adjustment > 0 else -max(1, delta)


class StepPolicy(Policy):
    """Step adjustments: ``up`` holds (lower bound, adjustment) pairs, ``down`` (upper bound, adjustment).

    The default: CPU at 70% or more adds 1, at 85% adds 3, at 95% adds 50%
    of the current size; below 30% removes 1. The largest matching step wins.
    """

    def __init__(self, metric: str = "cpu", up=((0.70, 1), (0.85, 3), (0.95, 0.5)),
                 down=((0.30, -1),)) -> None:
        self.metric = metric
        self.up = sorted(up)
        self.down = sorted(down, reverse=True)
        self.name = f"step {metric}"

    def recommend(self, view: View) -> Recommendation:
        m = view.agg.value(self.metric)
        cur = view.desired
        hit = [adj for bound, adj in self.up if m >= bound]
        if hit:
            delta = _adjust(cur, hit[-1])
            return Recommendation(cur + delta, f"{self.metric} {m:.3f}: step {delta:+d}", self.metric, m)
        hit = [adj for bound, adj in self.down if m < bound]
        if hit:
            delta = _adjust(cur, hit[-1])
            return Recommendation(cur + delta, f"{self.metric} {m:.3f}: step {delta:+d}", self.metric, m)
        return Recommendation(cur, f"{self.metric} {m:.3f}: no step", self.metric, m)


class TargetTrackingPolicy(Policy):
    """``desired = ceil(current * metric / target)``, unchanged while ``|metric / target - 1| <= tolerance``."""

    def __init__(self, metric: str = "cpu", target: float = 0.6, tolerance: float = 0.1) -> None:
        if target <= 0 or tolerance < 0:
            raise ValueError("target must be positive and tolerance not negative")
        self.metric, self.target, self.tolerance = metric, target, tolerance
        unit = "%" if metric == "cpu" else ""
        shown = f"{target * 100:g}{unit}" if metric == "cpu" else f"{target:g}"
        self.name = f"target {metric} {shown}"

    def recommend(self, view: View) -> Recommendation:
        agg = view.agg
        m = agg.value(self.metric)
        if self.metric == "latency" and agg.p95_s is None:
            return Recommendation(view.desired, "no completed requests: hold", self.metric, None)
        base = max(view.active, 1)
        if self.metric in PROPORTIONAL:
            total = agg.total(self.metric)              # usage measured on the ready instances
            ratio = total / (self.target * base)        # not-ready instances count as using 0
            if abs(ratio - 1) <= self.tolerance:
                return Recommendation(view.desired, f"ratio {ratio:.3f} within tolerance", self.metric, m)
            new = math.ceil(total / self.target - 1e-9)
            if ratio > 1:
                new = max(new, view.desired)            # a scale-up signal never shrinks the fleet
            why = f"ceil({total:.3f} / {self.target:g}) = {new}, ratio {ratio:.3f}"
        else:  # a non-proportional value (latency): scale the current size by the ratio
            ratio = m / self.target
            if abs(ratio - 1) <= self.tolerance:
                return Recommendation(view.desired, f"ratio {ratio:.3f} within tolerance", self.metric, m)
            new = math.ceil(base * ratio - 1e-9)
            why = f"ceil({base} x {m:.3f} / {self.target:g}) = {new}"
        return Recommendation(new, why, self.metric, m)


class SeasonalForecaster:
    """Seasonal naive forecast: the mean of earlier periods at the same time of day, bucketed.

    ``fit`` takes (time, observed rate) points from earlier periods (days);
    ``forecast(t)`` interpolates linearly between bucket centres so a ramp is
    not a staircase. This is the simplest forecaster that knows a daily
    pattern; real ones (AWS predictive scaling uses machine-learning models
    on up to two weeks of history) do better on trends and holidays.
    """

    def __init__(self, period_s: float, bucket_s: float) -> None:
        if period_s % bucket_s:
            raise ValueError("period_s must be a multiple of bucket_s")
        self.period_s, self.bucket_s = period_s, bucket_s
        self.n = int(period_s // bucket_s)
        self.means: list[float] = [0.0] * self.n

    def fit(self, points) -> "SeasonalForecaster":
        sums, counts = [0.0] * self.n, [0] * self.n
        for t, rate in points:
            b = int((t % self.period_s) // self.bucket_s)
            sums[b] += rate
            counts[b] += 1
        self.means = [s / c if c else 0.0 for s, c in zip(sums, counts)]
        return self

    def forecast(self, t: float) -> float:
        x = (t % self.period_s) / self.bucket_s - 0.5
        i = math.floor(x)
        frac = x - i
        a, b = self.means[i % self.n], self.means[(i + 1) % self.n]
        return a + (b - a) * frac


class PredictivePolicy(Policy):
    """max(seasonal forecast ``lead_s`` ahead x margin / capacity per instance, the reactive policy)."""

    def __init__(self, forecaster: SeasonalForecaster, rps_per_instance: float, lead_s: float,
                 margin: float = 1.1, reactive: Policy | None = None) -> None:
        self.forecaster, self.rps_per_instance = forecaster, rps_per_instance
        self.lead_s, self.margin, self.reactive = lead_s, margin, reactive
        self.metric = reactive.metric if reactive else None
        self.name = "predictive + " + (reactive.name if reactive else "nothing")

    def planned(self, t: float) -> int:
        """Instances the forecast asks for at time ``t`` (already including the lead)."""
        return math.ceil(self.forecaster.forecast(t + self.lead_s) * self.margin / self.rps_per_instance - 1e-9)

    def recommend(self, view: View) -> Recommendation:
        plan = self.planned(view.now)
        if self.reactive is None:
            return Recommendation(plan, f"forecast needs {plan}")
        r = self.reactive.recommend(view)
        if plan >= r.desired:
            return Recommendation(plan, f"forecast needs {plan} (reactive {r.desired})", r.metric, r.value)
        return Recommendation(r.desired, f"reactive {r.desired} (forecast {plan}); {r.reason}", r.metric, r.value)


class ScheduledPolicy(Policy):
    """A floor of ``min_size`` instances inside each ``(start, end, min_size)`` window, over a reactive policy."""

    def __init__(self, actions, reactive: Policy) -> None:
        self.actions = [tuple(a) for a in actions]
        self.reactive = reactive
        self.metric = reactive.metric
        self.name = "scheduled + " + reactive.name

    def floor(self, t: float) -> int:
        return max([n for start, end, n in self.actions if start <= t < end], default=0)

    def recommend(self, view: View) -> Recommendation:
        r = self.reactive.recommend(view)
        f = self.floor(view.now)
        if f > r.desired:
            return Recommendation(f, f"scheduled floor {f} (reactive {r.desired})", r.metric, r.value)
        return r

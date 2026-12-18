"""Traffic shapes and request profiles for the simulation and the forecaster's history.

A shape is a function from time (seconds) to an arrival rate (requests per
second). The simulation turns it into Poisson arrivals, one second at a
time, with a seeded generator. The four shapes of the load test:

* :func:`steady`: the same rate all along;
* :func:`daily`: a sine wave, low at "midnight" and high at "noon", over a
  compressed day (``period_s``; the load test squeezes a day into 30 minutes,
  so boot and warm-up are a much larger share of a "day" than in real life);
* :func:`flash`: 10x within 30 s, held for minutes (a push notification, a TV
  ad, a sale going live);
* :func:`ramp`: a slow linear climb.

:func:`noisy` multiplies any shape by a seeded, piecewise-constant noise
(real traffic is burstier than Poisson). :func:`day_history` produces the
observed rates of earlier days for :class:`~autoscaler.policies.SeasonalForecaster`.

A :class:`RequestProfile` is the work one request does: CPU seconds and IO
(waiting) seconds, with lognormal jitter. CPU-bound work saturates the
cores; IO-bound work saturates the worker slots while the CPU stays low.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import random
from dataclasses import dataclass


@dataclass(frozen=True)
class RequestProfile:
    """Mean CPU and IO seconds of one request; ``jitter`` is the lognormal sigma (mean kept at 1)."""

    cpu_s: float = 0.2
    io_s: float = 0.0
    jitter: float = 0.3

    @property
    def mean_s(self) -> float:
        return self.cpu_s + self.io_s


CPU_BOUND = RequestProfile(cpu_s=0.2, io_s=0.0)      # 2 slots on 2 cores: 10 req/s per instance at 100% CPU
IO_BOUND = RequestProfile(cpu_s=0.01, io_s=0.39)     # 8 slots: 20 req/s per instance at 10% CPU


class Shape:
    """A named rate function (callable)."""

    def __init__(self, name: str, fn, describe: str) -> None:
        self.name, self._fn, self.describe = name, fn, describe

    def __call__(self, t: float) -> float:
        return max(0.0, self._fn(t))


def steady(rate: float) -> Shape:
    return Shape("steady", lambda t: rate, f"{rate:g} req/s")


def daily(low: float, high: float, period_s: float) -> Shape:
    """Low at t = 0 (midnight), high at period / 2 (noon)."""
    mid, amp = (low + high) / 2, (high - low) / 2
    return Shape("daily sine", lambda t: mid - amp * math.cos(2 * math.pi * t / period_s),
                 f"{low:g} to {high:g} req/s, period {period_s:g} s")


def flash(base: float, factor: float, at: float, rise_s: float = 30.0, hold_s: float = 300.0,
          fall_s: float = 60.0) -> Shape:
    """``base``, then up to ``base * factor`` within ``rise_s`` seconds, held, then back down."""
    peak = base * factor

    def rate(t: float) -> float:
        if t < at or t >= at + rise_s + hold_s + fall_s:
            return base
        if t < at + rise_s:
            return base + (peak - base) * (t - at) / rise_s
        if t < at + rise_s + hold_s:
            return peak
        return peak - (peak - base) * (t - at - rise_s - hold_s) / fall_s

    return Shape("flash spike", rate, f"{base:g} req/s, x{factor:g} within {rise_s:g} s at {at:g} s, "
                                      f"held {hold_s:g} s")


def ramp(start: float, end: float, over_s: float) -> Shape:
    return Shape("slow ramp", lambda t: start + (end - start) * min(1.0, max(0.0, t / over_s)),
                 f"{start:g} to {end:g} req/s over {over_s:g} s")


def noisy(shape: Shape, sigma: float, every_s: float, seed: int) -> Shape:
    """``shape`` times a lognormal factor (mean 1) that changes every ``every_s`` seconds."""
    cache: dict[int, float] = {}

    def factor(k: int) -> float:
        if k not in cache:
            cache[k] = random.Random(seed * 1_000_003 + k).lognormvariate(-sigma * sigma / 2, sigma)
        return cache[k]

    return Shape(shape.name, lambda t: shape(t) * factor(int(t // every_s)),
                 f"{shape.describe}, noise sigma {sigma:g} every {every_s:g} s")


def day_history(shape: Shape, period_s: float, days: int, bucket_s: float, seed: int,
                day_sigma: float = 0.08, point_sigma: float = 0.10) -> list[tuple[float, float]]:
    """Observed rates of ``days`` earlier days: one point per bucket, with day-level and point-level noise."""
    rng = random.Random(seed)
    points = []
    for d in range(days, 0, -1):
        level = rng.lognormvariate(-day_sigma ** 2 / 2, day_sigma)
        t = 0.0
        while t < period_s:
            mid = t + bucket_s / 2
            noise = rng.lognormvariate(-point_sigma ** 2 / 2, point_sigma)
            points.append((mid - d * period_s, shape(mid) * level * noise))
            t += bucket_s
    return points

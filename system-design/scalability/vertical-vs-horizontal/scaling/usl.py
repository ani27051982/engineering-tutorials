"""Amdahl's law and the Universal Scalability Law (USL), and fitting them to measurements.

Both laws describe how throughput ``X(N)`` grows with ``N`` cores (or nodes).

* **Amdahl**: a share ``sigma`` of every request is serial (it runs under one
  lock), so ``X(N) = lam * N / (1 + sigma * (N - 1))``. Throughput rises
  towards the ceiling ``lam / sigma`` and never falls.
* **USL** (Neil Gunther) adds **coherence** ``kappa``: every pair of cores
  pays to agree on shared state (cache lines bouncing between cores, a lock's
  waiters all spinning on one line). ``X(N) = lam * N / (1 + sigma * (N - 1) +
  kappa * N * (N - 1))``. The ``N * (N - 1)`` term grows faster than ``N``,
  so past ``N* = sqrt((1 - sigma) / kappa)`` adding cores **lowers**
  throughput: the retrograde region.

:func:`fit_usl` fits ``sigma`` and ``kappa`` by least squares on the
linearised form used by Gunther: with ``C(N) = X(N) / X(1)``,
``N / C(N) - 1 = sigma * (N - 1) + kappa * N * (N - 1)``, a linear model in
two unknowns with no intercept. :func:`fit_amdahl` is the same with ``kappa``
fixed at 0, which is why it cannot describe a curve that goes down
(``test_amdahl_fit_cannot_show_the_retrograde_region``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from collections.abc import Sequence
from dataclasses import asdict, dataclass


def amdahl(n: float, lam: float, sigma: float) -> float:
    """Throughput at ``n`` cores under Amdahl's law."""
    return lam * n / (1.0 + sigma * (n - 1.0))


def usl(n: float, lam: float, sigma: float, kappa: float) -> float:
    """Throughput at ``n`` cores under the Universal Scalability Law."""
    return lam * n / (1.0 + sigma * (n - 1.0) + kappa * n * (n - 1.0))


@dataclass(frozen=True)
class Fit:
    """A fitted scalability model.

    ``lam`` is the throughput of one core (requests/s), ``sigma`` contention,
    ``kappa`` coherence (0 for Amdahl), ``r2`` the coefficient of
    determination of the fitted throughput against the measured one.
    """

    model: str
    lam: float
    sigma: float
    kappa: float
    r2: float

    def predict(self, n: float) -> float:
        """Throughput the model predicts at ``n`` cores."""
        return usl(n, self.lam, self.sigma, self.kappa)

    @property
    def peak_n(self) -> float:
        """Cores at which throughput peaks (``inf`` when it never does)."""
        if self.kappa <= 0:
            return math.inf
        return math.sqrt(max(0.0, 1.0 - self.sigma) / self.kappa)

    @property
    def ceiling(self) -> float:
        """Highest throughput the model allows (at ``peak_n``, or the Amdahl limit)."""
        if self.kappa <= 0:
            return math.inf if self.sigma <= 0 else self.lam / self.sigma
        return self.predict(self.peak_n)

    def as_dict(self, digits: int = 6) -> dict:
        """JSON-friendly view with rounded numbers (stable golden files)."""
        out = {k: (round(v, digits) if isinstance(v, float) else v) for k, v in asdict(self).items()}
        out["peak_n"] = None if math.isinf(self.peak_n) else round(self.peak_n, 2)
        out["ceiling"] = None if math.isinf(self.ceiling) else round(self.ceiling, 1)
        return out


def _r2(ns: Sequence[float], xs: Sequence[float], fn) -> float:
    mean = sum(xs) / len(xs)
    ss_tot = sum((x - mean) ** 2 for x in xs)
    ss_res = sum((x - fn(n)) ** 2 for n, x in zip(ns, xs))
    return 1.0 - ss_res / ss_tot if ss_tot else 1.0


def _check(ns: Sequence[float], xs: Sequence[float]) -> float:
    if len(ns) != len(xs) or len(ns) < 3:
        raise ValueError("need at least three (cores, throughput) points")
    if 1 not in ns:
        raise ValueError("the measurements must include N = 1 (it fixes lambda)")
    if any(x <= 0 for x in xs):
        raise ValueError("throughput must be positive")
    return xs[list(ns).index(1)]


def fit_amdahl(ns: Sequence[float], xs: Sequence[float]) -> Fit:
    """Fit ``sigma`` of Amdahl's law (``kappa`` = 0) by least squares."""
    lam = _check(ns, xs)
    a = [n - 1.0 for n in ns]
    y = [n / (x / lam) - 1.0 for n, x in zip(ns, xs)]
    saa = sum(v * v for v in a)
    sigma = max(0.0, sum(ai * yi for ai, yi in zip(a, y)) / saa) if saa else 0.0
    return Fit("amdahl", lam, sigma, 0.0, _r2(ns, xs, lambda n: amdahl(n, lam, sigma)))


def fit_usl(ns: Sequence[float], xs: Sequence[float]) -> Fit:
    """Fit ``sigma`` and ``kappa`` of the USL by least squares (both kept at or above 0)."""
    lam = _check(ns, xs)
    a = [n - 1.0 for n in ns]
    b = [n * (n - 1.0) for n in ns]
    y = [n / (x / lam) - 1.0 for n, x in zip(ns, xs)]
    saa = sum(v * v for v in a)
    sbb = sum(v * v for v in b)
    sab = sum(p * q for p, q in zip(a, b))
    say = sum(p * q for p, q in zip(a, y))
    sby = sum(p * q for p, q in zip(b, y))
    det = saa * sbb - sab * sab
    sigma = (say * sbb - sby * sab) / det if det else 0.0
    kappa = (saa * sby - sab * say) / det if det else 0.0
    if kappa < 0:  # no measurable coherence cost: fall back to Amdahl
        amd = fit_amdahl(ns, xs)
        return Fit("usl", lam, amd.sigma, 0.0, amd.r2)
    if sigma < 0:  # all of the slowdown is coherence
        sigma = 0.0
        kappa = max(0.0, sby / sbb) if sbb else 0.0
    return Fit("usl", lam, sigma, kappa, _r2(ns, xs, lambda n: usl(n, lam, sigma, kappa)))

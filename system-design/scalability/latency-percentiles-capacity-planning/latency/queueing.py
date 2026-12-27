"""Queueing theory for capacity planning: M/M/1, M/M/c (Erlang C), Little's law and the USL.

The question a capacity plan has to answer is not "how many requests a
second can one instance do" (that is the 100% line, where the queue and
the latency grow without bound) but "how busy can an instance run before
the p99 breaks the SLO". Queueing theory answers it for the simplest model
of a server, and the simulations here check the formulas.

* **M/M/c**: Poisson arrivals at rate ``lam``, exponential service at rate
  ``mu`` per worker, ``c`` workers, one FIFO queue. Offered load
  ``a = lam / mu`` Erlangs, utilisation ``rho = a / c``. The chance that an
  arrival has to wait is Erlang C, ``C(c, a)``; the wait, when there is
  one, is exponential with rate ``c mu - lam``. So the mean wait is
  ``C / (c mu - lam)`` and ``P(wait > t) = C e^-(c mu - lam) t``. M/M/1 is
  ``c = 1``, where ``C = rho`` and the mean response is ``1 / (mu - lam) =
  S / (1 - rho)``: twice the service time at 50%, 5 times at 80%, 20 times
  at 95%. That curve is the "knee".
* **Little's law**: ``L = lam x W`` for any stable system (items inside =
  arrival rate x time inside), checked here by sampling the number in the
  system at fixed instants, independently of the response times.
* **Universal Scalability Law** (Neil Gunther): throughput at concurrency
  ``N`` is ``X(N) = X(1) N / (1 + sigma (N - 1) + kappa N (N - 1))``.
  ``sigma`` is contention (a serial part, Amdahl), ``kappa`` coherency
  (crosstalk that grows with the number of pairs). With ``kappa > 0``
  throughput peaks at ``N* = sqrt((1 - sigma) / kappa)`` and then falls.
  :func:`fit_usl` fits both from load-test measurements (least squares on
  the relative error of each point).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import heapq
import math
import random

from latency.sketches import exact_quantile


# ---------------------------------------------------------------------------
# Formulas
# ---------------------------------------------------------------------------
def erlang_c(c: int, a: float) -> float:
    """Probability that an arrival waits in an M/M/c queue with offered load ``a`` Erlangs."""
    if c < 1:
        raise ValueError("c must be at least 1")
    if a <= 0:
        return 0.0
    if a >= c:
        return 1.0
    b = 1.0  # Erlang B by the stable recurrence B(k) = a B(k-1) / (k + a B(k-1))
    for k in range(1, c + 1):
        b = a * b / (k + a * b)
    rho = a / c
    return b / (1 - rho * (1 - b))


def _hypo_tail(t: float, theta: float, mu: float) -> float:
    """P(X + Y > t) for X ~ Exp(theta), Y ~ Exp(mu)."""
    if abs(theta - mu) < 1e-12 * mu:
        return math.exp(-mu * t) * (1 + mu * t)
    return (theta * math.exp(-mu * t) - mu * math.exp(-theta * t)) / (theta - mu)


def mmc(lam: float, mu: float, c: int = 1) -> dict:
    """Steady-state numbers of an M/M/c queue (times in the unit of ``1 / mu``).

    Returns utilisation, the chance to wait, mean wait and response, and
    functions of nothing else: use :func:`mmc_response_quantile` and
    :func:`mmc_wait_quantile` for percentiles. ``stable`` is False at
    ``rho >= 1``, where every mean is infinite.
    """
    rho = lam / (c * mu)
    if rho >= 1:
        return {"rho": rho, "stable": False, "p_wait": 1.0, "mean_wait": math.inf, "mean_response": math.inf,
                "mean_in_system": math.inf}
    p_wait = erlang_c(c, lam / mu)
    mean_wait = p_wait / (c * mu - lam)
    mean_response = mean_wait + 1 / mu
    return {"rho": rho, "stable": True, "p_wait": p_wait, "mean_wait": mean_wait,
            "mean_response": mean_response, "mean_in_system": lam * mean_response}


def _check_quantile(q: float) -> None:
    if not 0 < q < 1:  # 99 instead of 0.99 would make the search below run for ever
        raise ValueError("the quantile must be between 0 and 1, for example 0.99")


def mmc_wait_quantile(lam: float, mu: float, c: int, q: float) -> float:
    """``t`` with ``P(wait <= t) = q``: 0 when fewer than ``1 - q`` arrivals wait at all."""
    _check_quantile(q)
    m = mmc(lam, mu, c)
    if not m["stable"]:
        return math.inf
    if m["p_wait"] <= 1 - q:
        return 0.0
    return math.log(m["p_wait"] / (1 - q)) / (c * mu - lam)


def mmc_response_quantile(lam: float, mu: float, c: int, q: float) -> float:
    """``t`` with ``P(response <= t) = q`` (wait plus exponential service), by bisection."""
    _check_quantile(q)
    m = mmc(lam, mu, c)
    if not m["stable"]:
        return math.inf
    theta = c * mu - lam
    pw = m["p_wait"]

    def tail(t: float) -> float:
        return (1 - pw) * math.exp(-mu * t) + pw * _hypo_tail(t, theta, mu)

    lo, hi = 0.0, 1 / mu
    while tail(hi) > 1 - q:
        hi *= 2
    for _ in range(100):
        mid = (lo + hi) / 2
        if tail(mid) > 1 - q:
            lo = mid
        else:
            hi = mid
    return (lo + hi) / 2


def max_arrival_rate_for_slo(mu: float, c: int, q: float, slo: float) -> float:
    """Largest ``lam`` whose response quantile ``q`` stays at or below ``slo`` (0 if even idle misses it)."""
    if mmc_response_quantile(1e-9 * mu, mu, c, q) > slo:
        return 0.0
    lo, hi = 0.0, c * mu * (1 - 1e-9)
    for _ in range(80):
        mid = (lo + hi) / 2
        if mmc_response_quantile(mid, mu, c, q) <= slo:
            lo = mid
        else:
            hi = mid
    return lo


# ---------------------------------------------------------------------------
# Simulation (to check the formulas, and Little's law, independently)
# ---------------------------------------------------------------------------
def simulate_mmc(lam: float, mu: float, c: int, arrivals: int, seed: int, warmup: int = 2_000) -> dict:
    """FIFO M/M/c by the free-time heap: each arrival takes the worker that frees up first.

    Exact for first-come first-served with identical workers. Times are in
    the unit of ``1 / mu``. Little's law is checked by sampling the number
    in the system at 2,000 evenly spaced instants (from arrival and departure
    times, not from response times).
    """
    rng = random.Random(seed)
    free = [0.0] * c
    t = 0.0
    arrive: list[float] = []
    depart: list[float] = []
    waits: list[float] = []
    responses: list[float] = []
    for i in range(arrivals + warmup):
        t += rng.expovariate(lam)
        start = max(t, heapq.heappop(free))
        done = start + rng.expovariate(mu)
        heapq.heappush(free, done)
        if i >= warmup:
            arrive.append(t)
            depart.append(done)
            waits.append(start - t)
            responses.append(done - t)
    t0, t1 = arrive[0], arrive[-1]
    dep_sorted = sorted(depart)
    samples = 2_000
    in_system = 0
    for k in range(samples):
        at = t0 + (t1 - t0) * (k + 0.5) / samples
        in_system += bisect.bisect_right(arrive, at) - bisect.bisect_right(dep_sorted, at)
    mean_in_system = in_system / samples
    rate = (len(arrive) - 1) / (t1 - t0)
    responses.sort()
    waits_sorted = sorted(waits)
    mean_response = sum(responses) / len(responses)
    return {
        "arrivals": arrivals,
        "mean_wait": sum(waits) / len(waits),
        "share_waited": sum(1 for w in waits if w > 0) / len(waits),
        "wait_p99": exact_quantile(waits_sorted, 0.99),
        "mean_response": mean_response,
        "response_p50": exact_quantile(responses, 0.5),
        "response_p99": exact_quantile(responses, 0.99),
        "arrival_rate": rate,
        "mean_in_system_sampled": mean_in_system,
        "littles_law_rate_x_response": rate * mean_response,
    }


# ---------------------------------------------------------------------------
# Universal Scalability Law
# ---------------------------------------------------------------------------
def usl_throughput(n: float, x1: float, sigma: float, kappa: float) -> float:
    """USL throughput at concurrency ``n``."""
    return x1 * n / (1 + sigma * (n - 1) + kappa * n * (n - 1))


def usl_peak(sigma: float, kappa: float) -> float:
    """Concurrency of the highest throughput (infinite without coherency cost)."""
    if kappa <= 0:
        return math.inf
    return math.sqrt((1 - sigma) / kappa)


def fit_usl(points: list[tuple[int, float]]) -> dict:
    """Fit ``sigma`` and ``kappa`` to load-test points ``[(N, X(N)), ...]`` (must include N = 1).

    Minimises the sum of squared *relative* errors ``((X - USL(N)) / X)^2``,
    so a point at N = 2 counts as much as one at N = 64 (the textbook
    linearised regression weights large N by ``N^2`` and drags the peak
    down). Two parameters, so a coarse-to-fine grid search is enough and
    is deterministic: 41 x 41 points, six rounds, each zooming in around
    the best point.
    """
    x1 = dict(points)[1]

    def error(sigma: float, kappa: float) -> float:
        return sum(((x - usl_throughput(n, x1, sigma, kappa)) / x) ** 2 for n, x in points)

    best = (math.inf, 0.0, 0.0)
    s0, s1, k0, k1 = 0.0, 0.5, 0.0, 0.02
    for _ in range(6):
        for i in range(41):
            for j in range(41):
                sigma, kappa = s0 + (s1 - s0) * i / 40, k0 + (k1 - k0) * j / 40
                e = error(sigma, kappa)
                if e < best[0]:
                    best = (e, sigma, kappa)
        _, sigma, kappa = best
        ds, dk = (s1 - s0) / 8, (k1 - k0) / 8
        s0, s1, k0, k1 = max(0.0, sigma - ds), sigma + ds, max(0.0, kappa - dk), kappa + dk
    _, sigma, kappa = best
    peak = usl_peak(sigma, kappa)
    rel = [abs(x - usl_throughput(n, x1, sigma, kappa)) / x for n, x in points]
    return {"x1": x1, "sigma": sigma, "kappa": kappa, "peak_concurrency": peak,
            "peak_throughput": usl_throughput(peak, x1, sigma, kappa) if math.isfinite(peak) else math.inf,
            "max_relative_error": max(rel)}


def simulate_contended_service(workers: int, completions: int, seed: int, parallel_ms: float = 4.0,
                               serial_ms: float = 0.4, coherency_ms: float = 0.005) -> dict:
    """A closed-loop load test of a service with a lock: what a USL fit is made from.

    ``workers`` requests are in flight at all times (no think time). Each
    one does ``parallel_ms`` (exponential) of independent work, then takes
    one global lock (FIFO) for ``serial_ms`` (exponential) plus
    ``coherency_ms x (workers - 1)``: the lock holder has to reconcile with
    every other worker (cache lines, a shared map, a gossip round). Returns
    the throughput in requests per second of virtual time.
    """
    rng = random.Random(seed)
    events: list[tuple[float, int, int]] = []  # (time, seq, worker) of "parallel part done"
    seq = 0
    for w in range(workers):
        heapq.heappush(events, (rng.expovariate(1 / parallel_ms), seq, w))
        seq += 1
    lock_free_at = 0.0
    done = 0
    first_done = last_done = None
    warm = completions // 10
    hold_extra = coherency_ms * (workers - 1)
    while done < completions + warm:
        t, _, w = heapq.heappop(events)
        start = max(t, lock_free_at)  # FIFO: requests reach the lock in time order
        finish = start + rng.expovariate(1 / serial_ms) + hold_extra
        lock_free_at = finish
        done += 1
        if done == warm:
            first_done = finish
        last_done = finish
        heapq.heappush(events, (finish + rng.expovariate(1 / parallel_ms), seq, w))
        seq += 1
    return {"workers": workers, "throughput_per_s": completions / (last_done - first_done) * 1000}

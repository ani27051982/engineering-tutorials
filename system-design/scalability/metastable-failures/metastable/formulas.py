"""The arithmetic of the danger point: small enough for the back of an envelope, and what the guard uses.

With ``Cp`` prices a second, ``Cd`` queries a second, hit ratio ``h``, load ``L`` (pages a second), and
``a`` attempts that a failing page really sends:

* advertised capacity = min(Cp, Cd / (1 - h)): what the shop serves while it is healthy;
* hidden capacity     = min(Cp / (a f), Cd / (a m)): below it, the shop always comes back. ``f`` is how much
  slower the price service gets when its line is long. ``m`` is the share of attempts that need a query when
  the cache has gone cold: 1, or less if late answers fill it;
* a retry budget limits ``a``: with 10% there are at most 1.1 attempts for each page. The circuit breaker is not in
  these formulas. While it is open nothing is sent, and how often it opens nobody can say on an envelope;
* above the hidden capacity, a shock is enough if it leaves a line that is longer than people wait:
  ``b0 > Cp T``. Then every attempt comes too late, each page sends all its attempts, and L a > Cp goes on;
* with a cache there is a race. The line at the database drains while the cache cools down. A line of ``b0``
  queries wins if ``b0 > Cd Tf + (Cd - L a (1 - h))^2 TTL / (2 L a h)``. Here ``h`` is what is left of the hit
  ratio when the shock ends. If the bracket is not above 0, the line does not drain at all, and the second part is
  0. The race only matters if ``L a > Cd``. It is an estimate: it takes the cache to cool evenly.

Where these are wrong, and by how much, is measured in examples 2, 3, 6 and 8.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass

from metastable.settings import Settings


def attempts_sent(s: Settings) -> int:
    """How many attempts a page sends when all of them fail. The page's own time may end before the attempts do."""
    sent, begins = 0, 0.0
    while sent < s.attempts and begins < s.page_deadline:
        sent += 1
        # Full jitter waits half of the longest pause on average.
        begins += s.attempt_timeout + min(s.backoff_cap, s.backoff * 2 ** (sent - 1)) / 2
    return sent


def attempts_on_average(s: Settings) -> float:
    """The same, but never more than the retry budget allows: over many pages, 10% make 1.1 attempts for each."""
    sent = attempts_sent(s)
    return sent if s.retry_budget is None else min(sent, 1 + s.retry_budget)


def pages_per_visit(reloads: int, share: float = 1.0) -> float:
    """How many pages one visit asks for when all of them fail: 1 + share + share^2 + ..."""
    return sum(share ** n for n in range(reloads + 1))


def prices_per_second(s: Settings) -> float:
    """What the workers of the price service can do."""
    return s.price_workers / s.price_cost


def queries_per_second(s: Settings) -> float:
    """What the database can do."""
    return s.db_limit / s.query_cost


@dataclass(frozen=True)
class Capacity:
    """Two capacities of the same shop, in pages a second, and which part sets the limit."""

    advertised: float
    hidden: float
    advertised_limit: str
    hidden_limit: str


def line_stays_useful(s: Settings, timeout: float, rate: float) -> bool:
    """Whether the rules of a waiting line keep out work that nobody waits for any more. Then its loop is broken."""
    crowd = s.in_flight * attempts_on_average(s) / s.page_deadline  # attempts a second when every page inside fails
    return s.drop_expired or s.pass_deadline or s.newest_first or s.queue_cap < timeout or crowd < rate


def capacity(s: Settings, hit: float, reloads: float = 1.0, prices: float | None = None,
             queries: float | None = None) -> Capacity:
    """Both capacities. ``prices`` and ``queries`` replace what the settings promise by what was measured."""
    prices = prices_per_second(s) if prices is None else prices
    queries = queries_per_second(s) if queries is None else queries
    miss = 1 - hit
    healthy = {"price": prices, "database": queries / miss if miss > 0 else float("inf")}
    attempts = attempts_on_average(s) * reloads
    slower = s.slowest if s.slow_from else 1.0
    # A cache that never forgets (hit ratio 1) cannot go cold. Any other one can, whatever its hit ratio is.
    cold = {"price": prices / slower, "database": healthy["database"]}
    if not line_stays_useful(s, s.attempt_timeout, prices):
        cold["price"] /= attempts
    if miss > 0 and not line_stays_useful(s, s.fetch_timeout, queries) and not (s.one_fetch and s.late_fill):
        cold["database"] = queries / attempts
    a, b = min(healthy, key=healthy.__getitem__), min(cold, key=cold.__getitem__)
    return Capacity(healthy[a], min(cold[b], healthy[a]), a, b)


def line_after(load: float, attempts: int, timeout: float, rate: float, depth: float, duration: float) -> float:
    """How much waits when a shock ends: what came, retries included, minus what was still done."""
    came = sum(load * max(0.0, duration - n * timeout) for n in range(attempts))
    return max(0.0, came - (1 - depth) * rate * duration)


def pages_inside(s: Settings, limit: float) -> int:
    """The largest number of pages at a time with which the shop always comes back.

    A failing page stays for the whole page deadline. So with N pages inside, N / deadline new ones can come in
    each second, and that has to stay below the hidden capacity ``limit``.
    """
    return int(limit * s.page_deadline)


#: The three things that can happen, from good to bad.
VERDICTS = ("at once", "slowly", "stuck")


def _drained(line: float, rate: float, timeout: float, inflow: float, at_once: float) -> str:
    """What becomes of a line at ``rate`` when nothing cools down: it is short, it drains, or it grows."""
    too_long = line - rate * timeout
    if too_long <= 0:
        return "at once"
    if inflow >= rate:
        return "stuck"
    return "at once" if too_long / (rate - inflow) <= at_once else "slowly"


def predict(s: Settings, hit: float, load: float, depth: float, duration: float, where: str, reloads: float = 1.0,
            at_once: float = 5.0) -> str:
    """At once, slowly or stuck: the prediction for one shock, from the formulas alone.

    It takes the worst case of every page: all attempts that fit into its time. A retry budget and a breaker are left out.
    """
    worst = "at once"
    attempts = attempts_sent(s)
    if where in ("price", "both"):
        rate = prices_per_second(s)
        line = line_after(load, attempts, s.attempt_timeout, rate, depth, duration)
        worst = _drained(line, rate, s.attempt_timeout, load * attempts * reloads, at_once)
    if where in ("database", "both") and hit < 1:
        rate = queries_per_second(s)
        left = hit * max(0.0, 1 - duration / s.ttl)  # the cache cools during the shock as well
        line = line_after(load * (1 - hit), attempts, s.attempt_timeout, rate, depth, duration)
        inflow = load * attempts * reloads
        spare = rate - inflow * (1 - left)
        too_long = line - rate * s.fetch_timeout
        if too_long <= 0:
            verdict = "at once"
        elif inflow > rate and (spare <= 0 or too_long > spare ** 2 * s.ttl / (2 * inflow * max(left, 1e-9))):
            verdict = "stuck"
        else:
            verdict = _drained(line, rate, s.fetch_timeout, min(inflow * (1 - left), rate * 0.999), at_once)
        worst = max(worst, verdict, key=VERDICTS.index)
    return worst

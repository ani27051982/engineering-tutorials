"""Availability math: one big box against one of N small boxes failing, in nines.

Availability is the share of requests answered (or of time the service is up).
Three building blocks:

* **One box**: down for ``repair`` hours after each of ``failures_per_year``
  failures: ``A = 1 - failures * repair / 8760``.
* **Active + standby** (the vertical answer to a single point of failure):
  each failure costs the failover time, and a failover that fails (the
  standby is broken too, or the switch is botched) costs a full repair.
* **N + k behind a load balancer** (the horizontal answer): a failure costs
  only the requests sent to the dead node until the health check notices
  (``detect_s`` times ``1/n`` of the traffic, counted here as lost; a client
  retry on another node wins most of them back); the service is short of capacity only when more than ``k``
  nodes are down at once, which is a binomial tail, not a product
  (``test_availability_of_n_plus_one_is_not_the_product_of_availabilities``).

Parts in series multiply: the app tier, the load balancer and the database
are all needed, so the whole is never better than its weakest shared part.
Scaling the app out to many nines does not help if every request still goes
through one database primary.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math

HOURS_PER_YEAR = 8760.0
SECONDS_PER_YEAR = HOURS_PER_YEAR * 3600


def nines(availability: float) -> float:
    """``-log10(1 - A)``: 0.999 is 3.0 nines (capped at 9 for A = 1)."""
    return 9.0 if availability >= 1.0 else round(-math.log10(1.0 - availability), 2)


def downtime_minutes_per_year(availability: float) -> float:
    """Minutes a year the service is down (or the request-weighted equivalent)."""
    return round((1.0 - availability) * HOURS_PER_YEAR * 60, 2)


def single_box(failures_per_year: float = 2.0, repair_hours: float = 4.0) -> float:
    """One box, no standby: down until it is repaired or rebuilt."""
    return 1.0 - failures_per_year * repair_hours / HOURS_PER_YEAR


def active_standby(failures_per_year: float = 2.0, failover_s: float = 120.0, failover_success: float = 0.95,
                   repair_hours: float = 4.0) -> float:
    """One box plus a standby: each failure costs a failover, a failed failover a full repair."""
    per_failure_h = failover_success * failover_s / 3600 + (1 - failover_success) * repair_hours
    return 1.0 - failures_per_year * per_failure_h / HOURS_PER_YEAR


def p_at_most_down(n_total: int, k: int, u: float) -> float:
    """P(at most ``k`` of ``n_total`` independent nodes are down), each down with probability ``u``."""
    return sum(math.comb(n_total, i) * u**i * (1 - u) ** (n_total - i) for i in range(k + 1))


def n_plus_k(n: int, k: int = 1, failures_per_year: float = 2.0, replace_minutes: float = 10.0,
             detect_s: float = 10.0) -> dict:
    """``n`` nodes needed, ``k`` spares, behind a load balancer with health checks and client retries.

    Returns the request-weighted availability and its parts: requests lost while
    a dead node is still in rotation, and requests lost because more than ``k``
    nodes are down at once (then the share of missing capacity is lost).
    """
    total = n + k
    u = failures_per_year * (replace_minutes / 60) / HOURS_PER_YEAR  # one node's unavailability
    # total * failures_per_year failures a year, each losing 1/total of the traffic for detect_s.
    detection_loss = failures_per_year * detect_s / SECONDS_PER_YEAR
    shortfall = 0.0
    for down in range(k + 1, total + 1):
        p = math.comb(total, down) * u**down * (1 - u) ** (total - down)
        shortfall += p * (down - k) / n
    a = 1.0 - detection_loss - shortfall
    return {
        "nodes": total,
        "spares": k,
        "node_unavailability": u,
        "p_short_of_capacity": 1.0 - p_at_most_down(total, k, u),
        "lost_to_detection": detection_loss,
        "lost_to_shortfall": shortfall,
        "availability": a,
    }


def series(*parts: float) -> float:
    """Availability of parts that are all needed (multiply)."""
    out = 1.0
    for a in parts:
        out *= a
    return out


def naive_product(n_total: int, node_availability: float) -> float:
    """The wrong formula: treating N + 1 nodes as all needed (series). Kept to test against."""
    return node_availability**n_total


def summary(n: int = 8) -> list[dict]:
    """The availability table of example 5 (illustrative: 2 failures per box per year)."""
    lb = 0.9999  # a managed load balancer (illustrative)
    hz = n_plus_k(n, 1)["availability"]
    db = active_standby()
    db_fast = active_standby(failover_s=30, failover_success=0.99)
    rows = [
        ("1 big box (app + database), no standby", single_box(), "everything until rebuilt (4 h)"),
        ("1 big box (app + database) + standby", db, "everything for the failover (120 s)"),
        ("app box + standby, database box + standby", series(db, db), "everything for either failover"),
        (f"{n} + 1 small app boxes (app tier alone)", hz, f"1/{n + 1} of requests for 10 s"),
        (f"{n} + 1 app boxes x load balancer x database + standby", series(hz, lb, db),
         "the shared parts set the total"),
        (f"{n} + 1 app boxes x load balancer x database, 30 s failover", series(hz, lb, db_fast),
         "now the load balancer dominates"),
    ]
    return [{"setup": name, "availability": round(a, 8), "nines": nines(a),
             "downtime_min_per_year": downtime_minutes_per_year(a), "failure_takes_out": what}
            for name, a, what in rows]

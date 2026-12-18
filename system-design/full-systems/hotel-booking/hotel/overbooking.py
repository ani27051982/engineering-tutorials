"""Overbooking: sell a few more rooms than exist, because some guests do not show up.

On a sold-out night some booked guests never arrive (no-shows) and some
cancel too late to resell. A hotel that sells exactly its capacity flies
with empty rooms; one that sells too many must **walk** guests: book them
into another hotel, pay the difference and the taxi, and apologise. Hotels
and airlines both set an **overbooking allowance** per night from the
expected no-show rate and the cost of a walk.

The inventory table carries the allowance per row
(``overbook_allowance = total_inventory * pct // 100``) and the CHECK
constraint ``total_reserved <= total_inventory + overbook_allowance`` is
what stops the sale at exactly that many, whatever the application does.

The model here: the night sells out (demand is above capacity plus the
allowance, as on a holiday weekend), each booked guest shows up
independently with probability ``1 - no_show_rate``, so the number of shows
is binomial. Revenue is ``rate * min(shows, capacity)``; every show beyond
capacity is a walk costing ``walk_cost``. Expectations are computed exactly
from the binomial distribution (no sampling), and a seeded Monte Carlo run
that books through the real store checks them.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
import random

from hotel.inventory import InventoryStore


def binomial_pmf(n: int, p: float) -> list[float]:
    """P(k successes) for k = 0..n."""
    return [math.comb(n, k) * p ** k * (1 - p) ** (n - k) for k in range(n + 1)]


def expected_night(capacity: int, booked: int, no_show_rate: float, rate_cents: int, walk_cost_cents: int) -> dict:
    """Exact expectations for one sold-out night with ``booked`` reservations."""
    pmf = binomial_pmf(booked, 1 - no_show_rate)
    revenue = sum(p * min(k, capacity) for k, p in enumerate(pmf)) * rate_cents
    walks = sum(p * max(0, k - capacity) for k, p in enumerate(pmf))
    empty = sum(p * max(0, capacity - k) for k, p in enumerate(pmf))
    p_walk = sum(p for k, p in enumerate(pmf) if k > capacity)
    net = revenue - walks * walk_cost_cents
    return {"booked": booked, "expected_shows": round(booked * (1 - no_show_rate), 2),
            "revenue_cents": round(revenue), "expected_walks": round(walks, 3), "expected_empty_rooms": round(empty, 2),
            "p_any_walk": round(p_walk, 4), "walk_cost_cents": round(walks * walk_cost_cents),
            "net_cents": round(net)}


def curve(capacity: int = 100, no_show_rate: float = 0.08, rate_cents: int = 18_000,
          walk_cost_cents: int = 45_000, pcts: range = range(0, 21, 2)) -> list[dict]:
    """Revenue, walks and net for each overbooking percentage (the trade-off curve)."""
    out = []
    for pct in pcts:
        allowance = capacity * pct // 100
        row = expected_night(capacity, capacity + allowance, no_show_rate, rate_cents, walk_cost_cents)
        out.append({"overbook_pct": pct, "allowance": allowance, **row})
    return out


def recommend(capacity: int, no_show_rate: float, rate_cents: int, walk_cost_cents: int, max_pct: int = 30) -> dict:
    """The allowance (in whole rooms) with the highest expected net revenue, and what it gives."""
    best = None
    for allowance in range(0, capacity * max_pct // 100 + 1):
        row = expected_night(capacity, capacity + allowance, no_show_rate, rate_cents, walk_cost_cents)
        if best is None or row["net_cents"] > best["net_cents"]:
            best = {"allowance": allowance, **row}
    best["overbook_pct_effective"] = round(100 * best["allowance"] / capacity, 1)
    return best


def monte_carlo_through_store(capacity: int, pct: int, no_show_rate: float, rate_cents: int,
                              walk_cost_cents: int, nights: int = 4000, seed: int = 17) -> dict:
    """Sell the night through the real store until it refuses, then sample shows ``nights`` times."""
    store = InventoryStore(name="overbooking")
    store.add_hotel("h", "x", "H", 3, [{"room_type": "std", "name": "Standard", "max_guests": 2, "rooms": capacity,
                                        "base_rate_cents": rate_cents, "overbook_pct": pct}], "2027-05-01", 1)
    sold = 0
    while store.increment_if_available("h", "std", "2027-05-01"):
        sold += 1
    refused_by = "conditional UPDATE"
    try:
        store.raw_increment("h", "std", "2027-05-01")
        refused_by = "nothing (bug)"
    except Exception as err:  # noqa: BLE001 - the CHECK constraint is what we expect here
        refused_by = f"CHECK constraint ({type(err).__name__})"
    store.close()
    rng = random.Random(seed)
    walks = revenue = 0
    nights_with_walks = 0
    for _ in range(nights):
        shows = sum(1 for _ in range(sold) if rng.random() >= no_show_rate)
        w = max(0, shows - capacity)
        walks += w
        nights_with_walks += w > 0
        revenue += min(shows, capacity) * rate_cents
    return {"sold": sold, "raw_increment_after_full_refused_by": refused_by, "nights": nights,
            "mean_walks": round(walks / nights, 3), "share_of_nights_with_walks": round(nights_with_walks / nights, 4),
            "mean_net_cents": round((revenue - walks * walk_cost_cents) / nights)}


def overbooking_example() -> dict:
    """Worked example 3: the curve, the best allowance for several no-show rates and walk costs, a check."""
    cap, ns, rate, walk = 100, 0.08, 18_000, 45_000
    sens = []
    for no_show in (0.03, 0.08, 0.12):
        for walk_cost in (27_000, 45_000, 90_000):
            r = recommend(cap, no_show, rate, walk_cost)
            sens.append({"no_show_rate": no_show, "walk_cost_cents": walk_cost, "best_allowance": r["allowance"],
                         "net_cents": r["net_cents"], "expected_walks": r["expected_walks"],
                         "p_any_walk": r["p_any_walk"]})
    best = recommend(cap, ns, rate, walk)
    return {"setup": {"capacity": cap, "no_show_rate": ns, "rate_cents": rate, "walk_cost_cents": walk},
            "curve": curve(cap, ns, rate, walk), "best": best, "sensitivity": sens,
            "monte_carlo": monte_carlo_through_store(cap, 8, ns, rate, walk)}

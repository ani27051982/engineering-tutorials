"""Prometheus text for the whole shop: what was asked, what was done, and what was any use.

The three belong on one graph. Each of them alone looks fine while the shop is stuck.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections import Counter
from typing import TYPE_CHECKING, Any

from metastable.levers import database_stats, gateway_stats, price_stats, shop_stats
from metastable.watching import STATES

if TYPE_CHECKING:
    from metastable.live import LiveShop


class Requests:
    """HTTP requests by service and status. Thread-safe."""

    def __init__(self) -> None:
        """Nothing yet."""
        self._count: Counter[tuple[str, int]] = Counter()
        self._lock = threading.Lock()

    def count(self, service: str, status: int) -> None:
        """One request has its answer."""
        with self._lock:
            self._count[service, status] += 1

    def samples(self) -> list[tuple[dict[str, str], float]]:
        """All counts with their labels."""
        with self._lock:
            return [({"service": s, "status": str(c)}, n) for (s, c), n in sorted(self._count.items())]


def _line(name: str, labels: dict[str, str], value: float) -> str:
    number = f"{value:.15g}"  # with fewer digits a counter above a million would stand still and then jump
    inside = ",".join(f'{key}="{text}"' for key, text in labels.items())
    return f"{name}{{{inside}}} {number}" if inside else f"{name} {number}"


def expose(shop: LiveShop, requests: Requests) -> str:
    """The body of ``GET /metrics``."""
    with shop.loop.lock:
        gate, service = gateway_stats(shop.gateway), shop_stats(shop.service)
        results = {status: shop.gateway.count[status] for status in shop.gateway.STATUS}
        price, database = price_stats(shop.prices), database_stats(shop.prices)
        offered, now = shop.gateway.count["offered"], shop.loop.now
        rows_late, old = shop.prices.count["late_rows"], shop.prices.count["old"]
    guard = shop.guards[0]
    limits = guard.judge.capacity() if guard.judge.last else None
    looked = guard.judge.last[-1].at if guard.judge.last else 0.0
    families: list[tuple[str, str, str, list[tuple[dict[str, str], Any]]]] = [
        ("http_requests_total", "counter", "Requests by service and status", requests.samples()),
        ("pages_total", "counter", "Pages by how they ended", [({"result": r}, n) for r, n in results.items()]),
        ("pages_offered_total", "counter", "Pages that customers asked for", [({}, offered)]),
        ("pages_again_total", "counter", "Of these, asked for again just after a failure, within the limit of the customer",
         [({}, gate["again"])]),
        ("pages_inside", "gauge", "Pages that are being made", [({}, gate["inside"])]),
        ("attempts_total", "counter", "Calls to the price service", [({}, service["attempts"])]),
        ("retries_total", "counter", "Of these, second and later attempts", [({}, service["retries"])]),
        ("timeouts_total", "counter", "Attempts that the shop gave up", [({}, service["timeouts"])]),
        ("breaker_state", "gauge", "1 for the state of the circuit breaker; none if the shop has none",
         [({"state": s}, s == service["breaker"]) for s in ("none", "closed", "open", "half_open")]),
        ("breaker_opened_total", "counter", "How often the circuit breaker has opened", [({}, service["breaker_opened"])]),
        ("late_rows_total", "counter", "Rows that arrived when nobody waited", [({}, rows_late)]),
        ("old_prices_total", "counter", "Prices served after their time", [({}, old)]),
        ("work_done_total", "counter", "Jobs that were finished",
         [({"station": "price"}, price["done"]), ({"station": "database"}, database["done"])]),
        ("waiting", "gauge", "Jobs that wait",
         [({"station": "price"}, price["line"]), ({"station": "database"}, database["line"])]),
        ("workers", "gauge", "Workers that are up",
         [({"station": "price"}, price["workers"]), ({"station": "database"}, database["workers"] * database["up"])]),
        ("cache_lookups_total", "counter", "Cache lookups",
         [({"result": "hit"}, price["hits"]), ({"result": "miss"}, price["misses"])]),
        ("cache_warm_share", "gauge", "Share of the questions so far that the cache could answer now", [({}, price["warm"])]),
        ("gateway_limit", "gauge", "Pages a second that the guard lets in; -1 for no limit",
         [({}, -1 if gate["limit"] is None else gate["limit"])]),
        ("guard_state", "gauge", "1 for the state the guard sees", [({"state": s}, s == guard.state) for s in STATES]),
        ("guard_on", "gauge", "1 if the guard may act, 0 if it only looks", [({}, guard.on)]),
        ("guard_seconds_since_look", "gauge", "Seconds since the guard had all counters; grows when it is blind or gone", [({}, now - looked)]),
        ("recovery_running", "gauge", "1 from the first step of a recovery to the last", [({}, shop.notebook.recovery.step != "idle")]),
        ("guard_term", "gauge", "Goes up each time somebody else takes over", [({}, shop.notebook.term)]),
        ("capacity_pages", "gauge", "Pages a second, estimated by the guard",
         [({"kind": "advertised"}, limits.advertised), ({"kind": "hidden"}, limits.hidden)] if limits else []),
    ]
    lines = []
    for name, kind, text, samples in families:
        lines += [f"# HELP {name} {text}", f"# TYPE {name} {kind}", *(_line(name, labels, v) for labels, v in samples)]
    return "\n".join(lines) + "\n"


def parse(text: str) -> dict[str, float]:
    """``name{labels}`` to value, for tests and the load test."""
    pairs = (line.rpartition(" ") for line in text.splitlines() if line and not line.startswith("#"))
    return {series: float(value) for series, _, value in pairs}

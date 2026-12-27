"""``make load-test``: the simulated day, then a short run over real HTTP that checks correctness and never speed.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import sys
import threading
import time
from collections import Counter
from typing import Any

from metastable.database import first_rows
from metastable.demo import show
from metastable.keys import Keys, make_login
from metastable.metrics import parse
from metastable.scenarios import LOAD_TEST, SCENARIOS
from metastable.server import Service
from metastable.settings import FULL, Settings
from metastable.shop_service import DISCOUNT
from metastable.sim.fixes import percentile

#: Every fix, and room for more pages than eight clients can ask for, so that most of them are served.
REAL = FULL.but(price_workers=8, price_cost=0.002, query_cost=0.005, products=200, ttl=0.5, rate_per_customer=1_000.0,
                burst_per_customer=1_000.0)
CLIENTS = 8


def call(port: int, method: str, path: str, login: str = "", body: Any = None, **headers: str) -> tuple[int, dict[str, str], Any]:
    """One HTTP request on a connection of its own: status, headers in lower case, decoded body."""
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=60)
    try:
        given = {"Authorization": f"Bearer {login}", **headers} if login else headers
        connection.request(method, path, None if body is None else json.dumps(body), given)
        response = connection.getresponse()
        raw = response.read()
        kind = response.getheader("Content-Type", "")
        return (response.status, {k.lower(): v for k, v in response.getheaders()},
                json.loads(raw) if kind == "application/json" else raw.decode())
    finally:
        connection.close()


def real_run(pages: int = 1_600, settings: Settings = REAL, seed: int = 7) -> dict[str, Any]:
    """``CLIENTS`` customers ask at the same time. In the middle prices change and an operator limits the door."""
    keys = Keys.from_env({})
    service = Service(settings, keys, reloads=1.0)
    shop, port, admin = service.shop, service.shop.front.port, service.shop.back.port
    operator = make_login(keys.admin, "oscar", 0.0, role="operator")
    rows = first_rows(settings.products)
    changed: dict[str, int] = {}  # product to the price that every later page must show
    seen: list[tuple[str, str, bool, int, Any]] = []
    seconds: list[float] = []
    each, half = pages // CLIENTS, threading.Event()
    stop, go = threading.Barrier(CLIENTS + 1), threading.Barrier(CLIENTS + 1)

    def customer(number: int) -> None:
        rng = random.Random(seed * 100 + number)
        name, group = f"customer-{number}", "member" if number % 2 else "standard"
        login = make_login(keys.login, name, 0.0, group=group)
        for n in range(each):
            if n == each // 2:
                half.set()  # the operator begins to change prices while everybody goes on
            if n == each * 3 // 4:
                stop.wait()  # and the limit is there before anybody asks again
                go.wait()
            product = f"p-{int(rng.random() ** 2 * settings.products):03d}"
            buys = rng.random() < 0.2
            known = product in changed
            began = time.perf_counter()
            status, _, body = call(port, *(("POST", f"/products/{product}/checkout") if buys else ("GET", f"/products/{product}")),
                                   login=login, **{"X-Attempt": "-5"})
            seconds.append(time.perf_counter() - began)
            seen.append((name, product, known, status, body))

    threads = [threading.Thread(target=customer, args=(n,)) for n in range(CLIENTS)]
    for thread in threads:
        thread.start()
    half.wait()
    for product in ("p-000", "p-001", "p-002"):
        status, _, _ = call(admin, "POST", f"/admin/products/{product}", operator, {"price_cents": 77_700})
        if status == 200:
            changed[product] = 77_700
    stop.wait()
    # One page in a hundred seconds, and two saved ones: from the third page on everybody is refused.
    call(admin, "POST", "/admin/levers", operator, {"limit": 0.01})
    go.wait()
    while not shop.gateway.count["limited"] and any(thread.is_alive() for thread in threads):
        time.sleep(0.01)
    call(admin, "POST", "/admin/levers", operator, {"limit": None})
    for thread in threads:
        thread.join()
    metrics = parse(call(port, "GET", "/metrics")[2])
    service.close()

    def right(name: str, product: str, known: bool, body: dict[str, Any]) -> bool:
        group = "member" if int(name[-1]) % 2 else "standard"
        # The price from the catalogue, or the new one. Who asked after the change must have the new one.
        prices = {changed[product]} if known else {rows[product].price_cents, changed.get(product, rows[product].price_cents)}
        return body["customer"] == name and body["product"] == product and body["price_cents"] in {
            p * (100 - DISCOUNT[group]) // 100 for p in prices}

    statuses = Counter(status for *_, status, _ in seen)
    results = {key: n for key, n in metrics.items() if key.startswith("pages_total")}
    times = [1000 * s for s in seconds]
    firsts, extra = shop.service.budget.firsts, shop.service.budget.retries
    return {
        "pages": len(seen), "clients": CLIENTS, "statuses": dict(sorted(statuses.items())), "retries": extra,
        "limited": shop.gateway.count["limited"], "queries": shop.prices.count["queries"],
        "p50_ms": round(percentile(times, 0.5), 1), "p99_ms": round(percentile(times, 0.99), 1),
        "checks": {
            "every page has exactly one answer": len(seen) == each * CLIENTS == sum(results.values()) == metrics["pages_offered_total"],
            "only documented answers": set(statuses) <= {200, 503, 504},
            "nobody sees the page of somebody else, and every price is right": all(
                right(name, product, known, body) for name, product, known, status, body in seen if status == 200),
            "retries stay inside the budget": extra <= settings.retry_budget * firsts if settings.retry_budget else True,
            "the database never runs more than its limit": shop.database.station.stats.peak_running <= settings.db_limit,
            "some were served, and the limit refused some": statuses[200] > 0 and shop.gateway.count["limited"] > 0,
        }}


def print_real_run(d: dict[str, Any]) -> None:
    """The numbers of the real run and its checks."""
    print("Real HTTP run (gateway, shop, price service and operators on loopback ports)\n")
    print(f"pages of {d['clients']} customers at the same time   {d['pages']:,}")
    print(f"answers by status                       {', '.join(f'{status}: {n:,}' for status, n in d['statuses'].items())}")
    print(f"refused by the operator's limit         {d['limited']:,}")
    print(f"retries, queries                        {d['retries']:,}, {d['queries']:,}")
    print(f"on this machine (not checked)           p50 {d['p50_ms']} ms, p99 {d['p99_ms']} ms")
    for claim, good in d["checks"].items():
        print(f"[{'ok' if good else 'FAIL'}] {claim}")


def main() -> int:
    """Both parts. Exit status 1 if a check fails."""
    well = show(LOAD_TEST, lambda name: SCENARIOS[name]())
    result = real_run()
    print_real_run(result)
    return 0 if well and all(result["checks"].values()) else 1


if __name__ == "__main__":
    sys.exit(main())

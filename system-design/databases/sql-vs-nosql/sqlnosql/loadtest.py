"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part 1 prints the table of :mod:`sqlnosql.simulation` (virtual clock, same
numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``).

Part 2 starts the real HTTP API in this process on a free port (port 0) and
sends a few thousand requests from several client threads over keep-alive
connections, spread over the four models: order histories, product pages,
top sellers, also-bought lists, orders (some retried with the same
``Idempotency-Key``, some for more than the stock of a limited product) and
reviews. Timings depend on the machine, so the run only *checks
correctness*: every status is one the API documents, a retried order
returns the first order, every order answered 201 is in its user's history
on that model, each model's stock went down by exactly the units of its
201 orders, and the counters on ``/metrics`` equal what the clients saw.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
import time

from sqlnosql.domain import CATEGORIES, LIMITED_STOCK, generate, product_id, user_id
from sqlnosql.http_api import make_server, serve_in_background
from sqlnosql.metrics import Histogram, parse_prometheus_text
from sqlnosql.models import MODELS
from sqlnosql.service import ShopService
from sqlnosql.simulation import run_all

LIMITED = "p0039"  # LIMITED_STOCK units: orders for it run out during the run


def _lat(lat: dict) -> str:
    return f"{lat['p50']:>8.2f}{lat['p95']:>8.2f}{lat['p99']:>8.2f}"


def print_simulation(results: dict) -> None:
    """Print the simulation table."""
    w = results["workload"]
    print(f"Simulation (virtual clock, deterministic): {w['operations']:,} operations in {w['duration_ms'] / 1000:g} s, "
          f"{w['rate_per_s']:g} ops/s steady plus a flash sale of {w['sale_rate_per_s']:,.0f} orders/s from "
          f"t = {w['sale_from_ms'] / 1000:g} s to {w['sale_to_ms'] / 1000:g} s.")
    print("Mix: " + ", ".join(f"{op} {share:.1%}" for op, share in w["mix"].items())
          + f". Node queue bounded at {w['queue_limit_ms']:g} ms; wide partitions accept "
          f"{w['partition_write_units_per_s']:,} write units/s.")
    print(f"Cost model: {w['rtt_ms']} ms per sequential round trip, {w['request_ms']} ms per request, {w['read_ms']} ms "
          f"per item read, {w['write_ms']} ms per item written (x{w['txn_factor']:g} in a multi-item transaction).")
    head = (f"\n{'model':<34}{'nodes':>6}{'ops/s':>8}{'err %':>8}{'p50':>8}{'p95':>8}{'p99':>8}{'cross':>7}"
            f"{'2pc':>6}{'hot node':>9}  {'hottest partition':<20}{'share':>6}{'thrott':>7}{'capacity':>9}")
    print(head)
    for r in results["rows"]:
        print(f"{r['name']:<34}{r['nodes']:>6}{r['ops_per_s']:>8,.1f}{r['error_rate']:>8.2%}{_lat(r['latency_ms'])}"
              f"{r['cross_node_share']:>7.0%}{r['distributed_commit_share_of_writes']:>6.0%}"
              f"{r['hottest_node_share']:>9.0%}  {r['hottest_partition']:<20}{r['hottest_partition_share']:>6.1%}"
              f"{r['throttled']:>7,}{r['capacity_ops_per_s']:>9,}")
    print("latency in ms; cross = operations touching more than one node; 2pc = writes needing a distributed commit;"
          "\nhot node = busiest node's share of all work; capacity = ops/s the layout carries with its busiest node "
          "at 100%.")


def _call(conn: http.client.HTTPConnection, method: str, path: str, rid: str, body: dict | None = None,
          key: str | None = None) -> tuple[int, bytes]:
    data = json.dumps(body).encode() if body is not None else b""
    headers = {"X-Request-ID": rid, "Content-Length": str(len(data))}
    if body is not None:
        headers["Content-Type"] = "application/json"
    if key:
        headers["Idempotency-Key"] = key
    conn.request(method, path, body=data, headers=headers)
    resp = conn.getresponse()
    return resp.status, resp.read()


ROUTES = {"history": "/users/{user}/orders", "page": "/products/{product}", "top": "/categories/{category}/top-sellers",
          "also": "/products/{product}/also-bought", "order": "/orders", "review": "/reviews"}
METHODS = {"history": "GET", "page": "GET", "top": "GET", "also": "GET", "order": "POST", "review": "POST"}
ALLOWED = {"history": {200}, "page": {200}, "top": {200}, "also": {200}, "order": {200, 201, 409}, "review": {201}}


def _plan(requests: int, clients: int, seed: int) -> list[list[tuple]]:
    """Per client: ``(kind, model, path, body, idempotency key, retry)``; retries reuse an earlier key."""
    ds = generate()
    users, products = len(ds.users), len(ds.products)
    rng = random.Random(seed)
    plan: list[list[tuple]] = [[] for _ in range(clients)]
    for i in range(requests):
        c, model = i % clients, MODELS[rng.randrange(len(MODELS))]
        u = rng.random()
        uid, pid = user_id(rng.randrange(users)), product_id(rng.randrange(products))
        if u < 0.30:
            op = ("history", model, f"/users/{uid}/orders?model={model}", None, None, False)
        elif u < 0.55:
            op = ("page", model, f"/products/{pid}?model={model}", None, None, False)
        elif u < 0.62:
            op = ("top", model, f"/categories/{rng.choice(CATEGORIES)}/top-sellers?model={model}", None, None, False)
        elif u < 0.67:
            op = ("also", model, f"/products/{pid}/also-bought?model={model}", None, None, False)
        elif u < 0.95:
            if rng.random() < 0.2:
                pid = LIMITED  # runs out: later orders get 409
            items = [{"product_id": pid, "qty": rng.randint(1, 3)}]
            other = product_id(rng.randrange(products))
            if other != pid and other != LIMITED and rng.random() < 0.5:
                items.append({"product_id": other, "qty": 1})
            key = f"load-{c}-{i}"
            op = ("order", model, f"/orders?model={model}", {"user_id": uid, "items": items}, key, False)
            if rng.random() < 0.15:  # the client "timed out" and sends the same order again
                plan[c].append(op)
                op = ("order", model, op[2], op[3], key, True)
        else:
            op = ("review", model, f"/reviews?model={model}",
                  {"user_id": uid, "product_id": pid, "rating": rng.randint(1, 5)}, None, False)
        plan[c].append(op)
    return plan


def run_http_load(requests: int = 3_000, clients: int = 8, seed: int = 7) -> dict:
    """Drive the real HTTP API with ``clients`` threads; return timings and checked counters."""
    service = ShopService()
    stock_before = {m: {product_id(i): service.stores[m].stock(product_id(i)) for i in range(len(service.products))}
                    for m in MODELS}
    server = make_server(service)
    serve_in_background(server)
    port = server.server_address[1]
    plan = _plan(requests, clients, seed)
    sent = sum(len(p) for p in plan)

    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    lock = threading.Lock()
    seen: dict = {"status": {}, "bad": [], "orders": [], "first": {}, "retries": []}

    def client(index: int) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
        try:
            for n, (kind, model, path, body, key, retry) in enumerate(plan[index]):
                started = time.perf_counter()
                status, raw = _call(conn, METHODS[kind], path, f"load-{index}-{n}", body, key)
                latency.observe(time.perf_counter() - started)
                out = json.loads(raw)
                with lock:
                    k = (kind, model, status)
                    seen["status"][k] = seen["status"].get(k, 0) + 1
                    if status not in ALLOWED[kind]:
                        seen["bad"].append((status, path, raw[:100]))
                    if kind == "order" and status == 201:
                        seen["orders"].append((model, body, out["result"]["order_id"]))
                        seen["first"][(model, key)] = out["result"]["order_id"]
                    elif kind == "order" and status == 200:
                        seen["retries"].append((model, key, out["result"]["order_id"]))
                    elif kind == "order" and status == 409 and out.get("error") != "out_of_stock":
                        seen["bad"].append((status, path, raw[:100]))
                    if status in (200, 201) and kind != "order" and out.get("model") != model:
                        seen["bad"].append(("wrong model", path, raw[:100]))
        finally:
            conn.close()

    threads = [threading.Thread(target=client, args=(i,)) for i in range(clients)]
    started = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall = time.perf_counter() - started

    # After the run: read the counters first (the checks below are requests too), then check
    # that every 201 order is in its user's history on that model.
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
    _, raw = _call(conn, "GET", "/metrics", "load-metrics")
    metrics = parse_prometheus_text(raw.decode())
    missing = 0
    by_user: dict[tuple[str, str], set[str]] = {}
    for model, body, oid in seen["orders"]:
        by_user.setdefault((model, body["user_id"]), set()).add(oid)
    for (model, uid), oids in sorted(by_user.items()):
        _, raw = _call(conn, "GET", f"/users/{uid}/orders?model={model}&limit=100", "load-verify")
        listed = {o["order_id"] for o in json.loads(raw)["result"]}
        missing += len(oids - listed)
    conn.close()
    server.shutdown()
    server.server_close()

    stock_ok = True
    for m in MODELS:
        taken: dict[str, int] = {}
        for model, body, _ in seen["orders"]:
            if model == m:
                for it in body["items"]:
                    taken[it["product_id"]] = taken.get(it["product_id"], 0) + it["qty"]
        for pid, before in stock_before[m].items():
            if service.stores[m].stock(pid) != before - taken.get(pid, 0):
                stock_ok = False

    def counted(kind: str, model: str, status: int) -> float:
        return metrics.get(f'http_requests_total{{method="{METHODS[kind]}",route="{ROUTES[kind]}",'
                           f'status="{status}",model="{model}"}}', 0.0)

    def ops(model: str, op: str, outcome: str) -> float:
        return metrics.get(f'db_operations_total{{model="{model}",op="{op}",outcome="{outcome}"}}', 0.0)

    st = seen["status"]
    created = {m: st.get(("order", m, 201), 0) for m in MODELS}
    limited_sold = {m: stock_before[m][LIMITED] - service.stores[m].stock(LIMITED) for m in MODELS}
    report = {
        "requests": sent, "clients": clients, "wall_s": wall, "req_per_s": sent / wall if wall else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "orders_created": created, "orders_retried": len(seen["retries"]),
        "out_of_stock": {m: st.get(("order", m, 409), 0) for m in MODELS},
        "limited_units_sold": limited_sold,
    }
    report["checks"] = {
        "only documented statuses, each answer from the model asked for": not seen["bad"],
        "a retried order returns the first order (Idempotency-Key)": all(
            seen["first"].get((m, k)) == oid for m, k, oid in seen["retries"]),
        "every order answered 201 is in its user's history on that model": missing == 0,
        "each model's stock fell by exactly the units of its 201 orders": stock_ok,
        f"the limited product ({LIMITED_STOCK} units) never oversold": all(v <= LIMITED_STOCK
                                                                           for v in limited_sold.values()),
        "metrics: every request counted under its route, status and model": all(
            counted(kind, model, status) == n for (kind, model, status), n in st.items()),
        "metrics: db_operations_total place_order ok = 201s, duplicate = retries": all(
            ops(m, "place_order", "ok") == created[m] for m in MODELS)
        and sum(ops(m, "place_order", "duplicate") for m in MODELS) == len(seen["retries"]),
        "client histogram saw every request": latency.count == sent,
    }
    return report


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    lat = report["latency_ms"]
    print(f"\nReal HTTP run (machine-dependent): {report['requests']:,} requests from {report['clients']} keep-alive "
          f"clients over the four models, in-process server on a free port")
    print(f"  {report['req_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, p95 {lat['p95']:.2f} ms, "
          f"p99 {lat['p99']:.2f} ms")
    print(f"  orders created {report['orders_created']}, retries answered with the first order "
          f"{report['orders_retried']}, out of stock {report['out_of_stock']}")
    for name, ok in report["checks"].items():
        print(f"  [{'ok' if ok else 'FAIL'}] {name}")


def main() -> int:
    """Run both parts; exit status 1 if a correctness check failed."""
    print_simulation(run_all())
    report = run_http_load()
    print_http_run(report)
    return 0 if all(report["checks"].values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())

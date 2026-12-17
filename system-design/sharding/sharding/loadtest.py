"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part (a) prints the virtual-clock table from :mod:`sharding.simulation`; its
numbers are identical on every machine and are also checked against
``tests/regression/golden/load_test.json``.

Part (b) starts the real :mod:`sharding.service` on a free port (port 0, so
it never clashes with ``make run``), sends a few thousand PUTs and GETs from
several client threads and prints requests per second and p50/p95/p99. Those
timings depend on the machine; the run only *checks* correctness: no errors,
every GET returns what was written, and the server's own request counter
agrees with the number of requests sent.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import threading
import time

from sharding import simulation
from sharding.metrics import percentile
from sharding.service import RouterService, make_server, serve_in_background


def http_load(clients: int = 8, requests_per_client: int = 300) -> dict[str, object]:
    """Real HTTP run on localhost; returns counts and wall-clock latency percentiles."""
    service = RouterService()
    server = make_server(service)
    serve_in_background(server)
    port = server.server_address[1]
    latencies: list[float] = []
    errors: list[str] = []
    lock = threading.Lock()

    def client(cid: int) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        mine, bad = [], []
        for i in range(requests_per_client // 2):
            key = f"load:{cid}:{i}"
            body = json.dumps({"value": {"client": cid, "i": i}})
            for method, payload in (("PUT", body), ("GET", None)):
                start = time.perf_counter()
                conn.request(method, f"/kv/{key}", body=payload, headers={"Content-Type": "application/json"})
                resp = conn.getresponse()
                data = json.loads(resp.read())
                mine.append(time.perf_counter() - start)
                if resp.status != 200 or data.get("value") != {"client": cid, "i": i}:
                    bad.append(f"{method} {key}: {resp.status} {data}")
        conn.close()
        with lock:
            latencies.extend(mine)
            errors.extend(bad)

    started = time.perf_counter()
    threads = [threading.Thread(target=client, args=(c,)) for c in range(clients)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    elapsed = time.perf_counter() - started
    counted = service.metrics.get("sharding_requests_total")
    server_side = counted.value(op="put", outcome="ok") + counted.value(op="get", outcome="ok")
    server.shutdown()
    server.server_close()
    sent = clients * (requests_per_client // 2) * 2
    return {"clients": clients, "sent": sent, "completed": len(latencies), "errors": errors,
            "server_counted": int(server_side), "keys_stored": sum(service.cluster.distribution().values()),
            "req_per_s": len(latencies) / elapsed, "p50_ms": 1000 * percentile(latencies, 50),
            "p95_ms": 1000 * percentile(latencies, 95), "p99_ms": 1000 * percentile(latencies, 99)}


def main() -> int:
    """Print both parts; exit status 1 if the real run found an error or a count mismatch."""
    print("== (a) deterministic simulation (virtual clock, same numbers on every machine)")
    print(simulation.describe())
    print(simulation.format_table(simulation.run_all()))
    print()
    print("== (b) real HTTP run on localhost (timings are machine-dependent; only correctness is checked)")
    result = http_load()
    print(f"{result['clients']} clients, {result['sent']} requests: {result['req_per_s']:.0f} req/s, "
          f"p50 {result['p50_ms']:.2f} ms, p95 {result['p95_ms']:.2f} ms, p99 {result['p99_ms']:.2f} ms")
    ok = (not result["errors"] and result["completed"] == result["sent"] == result["server_counted"]
          and result["keys_stored"] == result["sent"] // 2)
    print(f"correctness: errors={len(result['errors'])}, completed={result['completed']}, "
          f"server counted={result['server_counted']}, keys stored={result['keys_stored']} -> {'OK' if ok else 'FAIL'}")
    for line in result["errors"][:5]:
        print("  ", line)
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())

"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part 1 prints the tables of :func:`cachecheck.simulation.load_simulation`
(virtual clock, the same numbers on every machine).

Part 2 starts the real server on a free port, with the checker calling it over
HTTP. Client threads read, write and delete; then one bug is planted. Speed
depends on the machine, so the run only checks correctness: no finding while
the cache is healthy, and afterwards exactly the planted ones with the right
cause.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
import time
from collections import Counter
from collections.abc import Callable
from typing import Any

from cachecheck.demo import nines_text
from cachecheck.http_api import start_demo
from cachecheck.metrics import parse_metrics
from cachecheck.simulation import load_simulation


def print_simulation(d: dict[str, Any]) -> None:
    """Print the simulation tables."""
    w = d["workload"]
    # The order in which they are planted. A golden file keeps its names sorted, so do not take it from there.
    bugs = sorted(w["bug_starts_min"], key=w["bug_starts_min"].get)
    print(f"Simulation (virtual clock, deterministic): {w['minutes']} minutes, {w['writes']:,} writes on {w['keys']:,} "
          f"keys, {w['reads_per_s']} reads/s, {w['replicas']} replicas.")
    print("Minutes 3 to 7: r2 is slow twice. From minute 10: five bugs, ten minutes each. One checker per sampling "
          "rate watches the same fleet.\n")
    print("1. What each checker found, and the time from planting a bug to its first report")
    print(f"{'sampled':>8}{'bugs':>6}" + "".join(f"{bug:>18}" for bug in bugs))
    for r in d["checkers"]:
        cells = [r["found"][bug] for bug in bugs]
        print(f"{r['sample_rate']:>8.0%}{r['bugs_found']:>4}/5"
              + "".join(f"{f'{c['reported_s']:.0f} s ({c['findings']:,})' if c['findings'] else 'not found':>18}"
                        for c in cells))
    print("\n2. What it costs, and the nines at each age")
    print(f"{'sampled':>8}{'cache reads/s':>15}{'db reads':>10}{'naive db reads':>16}{'suspects':>10}{'late at 1 min':>15}"
          f"{'gone by 5 min':>15}{'1 min':>8}{'5 min':>8}{'10 min':>8}")
    for r in d["checkers"]:
        print(f"{r['sample_rate']:>8.0%}{r['cache_reads_per_s']:>15}{r['database_reads']:>10,}"
              f"{r['naive_database_reads']:>16,}{r['suspects']:>10,}{r['late_reported']:>15,}"
              f"{r['late_cleared_by_5_min']:>15,}" + "".join(f"{nines_text(a):>8}" for a in r["ages"]))
    a, t = d["audit"], d["trace"]
    print(f"\nAgainst the ground truth, the 100% checker: {a['true_findings']:,} true findings, {a['false_alarms']} false "
          f"alarms, {a['missed']} wrong entries missed. Trace: {t['kept']:,} of {t['offered']:,} records kept.")


def wait_until(condition: Callable[[], bool], timeout_s: float = 20) -> bool:
    """Poll ``condition``; False when it did not come true in time."""
    deadline = time.monotonic() + timeout_s
    while not condition():
        if time.monotonic() > deadline:
            return False
        time.sleep(0.02)
    return True


class _Client:
    """One keep-alive connection that counts its requests."""

    def __init__(self, port: int) -> None:
        self._connection = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        self.seen: Counter[tuple[str, int]] = Counter()
        self.seconds: list[float] = []

    def item(self, method: str, key: str, value: str | None = None, replica: str = "r1") -> dict[str, Any]:
        """One request to ``/items/<key>``."""
        started = time.perf_counter()
        body = json.dumps({"value": value}) if value is not None else None
        self._connection.request(method, f"/items/{key}?replica={replica}", body=body)
        response = self._connection.getresponse()
        answer = json.loads(response.read())
        self.seconds.append(time.perf_counter() - started)
        self.seen[method, response.status] += 1
        return answer


def run_http_load(requests: int = 2_000, clients: int = 8, planted: int = 40, seed: int = 7) -> dict[str, Any]:
    """Healthy traffic, then ``planted`` lost deletes; returns the numbers and the named checks."""
    service, server = start_demo()
    checker, fleet = service.checker, service.fleet
    workers = [_Client(server.server_address[1]) for _ in range(clients)]
    written: dict[tuple[str, int], str | None] = {}
    read: list[dict[str, Any]] = []

    def work(index: int) -> None:
        rng = random.Random(seed * 100 + index)
        for n in range(requests // clients):
            key, dice = f"item-{rng.randrange(200):03d}", rng.random()
            if dice < 0.70:
                read.append(workers[index].item("GET", key, replica=rng.choice(("r1", "r2", "r3"))))
            else:
                value = None if dice > 0.97 else f"{index}-{n}"
                event = workers[index].item("DELETE" if value is None else "PUT", key, value)
                written[key, event["version"]] = value

    threads = [threading.Thread(target=work, args=(i,)) for i in range(clients)]
    started = time.perf_counter()
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    wall = time.perf_counter() - started
    last_age = checker.config.report_ages_ms[-1]

    def decided(result: str | None = None) -> int:
        return sum(n for (age, _, r), n in list(checker.totals.items()) if age == last_age and result in (None, r))

    all_decided = wait_until(lambda: decided() == 3 * len(written))
    healthy = {"decided": decided(), "wrong": decided("wrong"), "findings": len(checker.findings)}

    fleet.plant("lost_delete")
    client = _Client(server.server_address[1])  # the others may have been idle for longer than the server waits
    workers.append(client)
    for i in range(planted):
        client.item("PUT", f"bad-{i}", "old")
        client.item("GET", f"bad-{i}")
    wait_until(lambda: all(fleet.get("r1", f"bad-{i}", 0).state == "hit" for i in range(planted)))
    for i in range(planted):
        client.item("PUT", f"bad-{i}", "new")
    wait_until(lambda: len(checker.findings) >= planted)
    service.stop()
    server.shutdown()
    server.server_close()

    seen = sum((w.seen for w in workers), Counter())
    text = "\n".join(line for family in service.families() for line in family.lines())
    metrics = parse_metrics(text)
    counted = {slot: metrics.get(f'http_requests_total{{method="{slot[0]}",route="/items/{{key}}",'
                                 f'status="{slot[1]}"}}') for slot in seen}
    found = checker.findings_view()
    times = sorted(s * 1000 for w in workers for s in w.seconds)
    return {
        "requests": sum(seen.values()), "clients": clients, "requests_per_s": requests / wall,
        "latency_ms": {f"p{p}": times[len(times) * p // 100] for p in (50, 95, 99)},
        "statuses": {f"{method} {status}": n for (method, status), n in sorted(seen.items())},
        "healthy": healthy, "found": len(found), "cache_reads": checker.stats["cache_reads"],
        "database_reads": checker.stats["database_reads"],
        "checks": {
            "only documented statuses (GET 200/404, PUT 200, DELETE 200)":
                set(seen) <= {("GET", 200), ("GET", 404), ("PUT", 200), ("DELETE", 200)},
            "every value read belongs to its version": all(
                r["value"] == written.get((r["key"], r["version"])) for r in read),
            "healthy cache: every write decided on every replica, no finding":
                all_decided and healthy["wrong"] == healthy["findings"] == 0,
            f"planted bug: exactly the {planted} lost deletes found, on r1, cause named":
                sorted((f["key"], f["replica"], f["cause"]) for f in found)
                == sorted((f"bad-{i}", "r1", "lost_delete") for i in range(planted)),
            "metrics: every client request counted under its route and status": counted == dict(seen),
        },
    }


def print_http_run(d: dict[str, Any]) -> None:
    """Print the real run and its checks."""
    lat = d["latency_ms"]
    print(f"\nReal HTTP run (machine-dependent): {d['requests']:,} requests from {d['clients']} keep-alive clients, the "
          "checker calls the same server over HTTP")
    print(f"  {d['requests_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, p95 {lat['p95']:.2f} ms, p99 {lat['p99']:.2f} "
          f"ms; {d['statuses']}")
    print(f"  healthy: {d['healthy']['decided']:,} samples decided, {d['healthy']['findings']} findings; planted: "
          f"{d['found']} findings; {d['cache_reads']:,} cache reads, {d['database_reads']} database reads")
    for name, ok in d["checks"].items():
        print(f"  [{'ok' if ok else 'FAIL'}] {name}")


def main() -> int:
    """Run both parts; exit status 1 if a check failed."""
    print_simulation(load_simulation())
    result = run_http_load()
    print_http_run(result)
    return 0 if all(result["checks"].values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())

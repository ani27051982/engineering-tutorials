"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part 1 prints the tables of :mod:`notifications.simulation` (virtual clock,
same numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``).

Part 2 starts the real HTTP API in this process on a free port (port 0),
with two SMS providers behind a :class:`~notifications.providers.RoutedProvider`
(the first one scripted to fail and to answer 429 for a while), sends a few
thousand ``POST /notifications`` from several client threads over keep-alive
connections (every tenth one a client retry with the same Idempotency-Key),
runs the worker and reads ``/metrics``. Timings depend on the machine, so the
run only *checks correctness*: statuses, the duplicate count, one send per
accepted notification, nothing left queued or dead-lettered, and counters
that add up.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import threading
import time

from notifications.channels import Channel, FakeProvider
from notifications.clock import SystemClock
from notifications.delivery import RetryPolicy
from notifications.http_api import make_server, serve_in_background
from notifications.metrics import Histogram, parse_prometheus_text
from notifications.preferences import UserProfile
from notifications.providers import CircuitBreaker, ProviderRouter, ProviderState, RoutedProvider, ScriptedProvider
from notifications.service import NotificationService
from notifications.simulation import run_all
from notifications.templates import sample_registry
from notifications.throttling import RateLimiter


def _ms(v: float) -> str:
    return f"{v:,.0f}" if v >= 100 else f"{v:.1f}"


def print_simulation(results: dict) -> None:
    """Print the three simulation tables."""
    main = results["main"]
    wl = main["workload"]
    print("Simulation (virtual clock, deterministic): "
          f"{wl['otp_per_s']:.0f} OTP/s on SMS and {wl['order_per_s']:.0f} order updates/s on push for "
          f"{wl['duration_s']} s, a {wl['campaign_audience']:,}-user push campaign from "
          f"{wl['campaign_start_s']:.0f} s;")
    print(f"sms-a (primary) down from {wl['outage'][0] / 1000:.0f} s to {wl['outage'][1] / 1000:.0f} s "
          "(connect timeouts); 0.1% read timeouts and 0.1% worker crashes everywhere.")
    head = (f"{'configuration':<50}{'OTP p50':>9}{'p95':>9}{'p99':>9}{'order p99':>11}{'campaign':>10}"
            f"{'prov err':>10}{'429s':>7}{'campaign/s':>11}{'peak/s':>9}{'DLQ':>5}{'dups':>6}{'order viol':>12}")
    print("\n1. Transactional traffic during a campaign, one provider failing (latencies in ms)\n" + head)
    for r in main["rows"]:
        o = r["otp_ms"]
        print(f"{r['config']:<50}{_ms(o['p50']):>9}{_ms(o['p95']):>9}{_ms(o['p99']):>9}"
              f"{_ms(r['order_ms']['p99']):>11}{r['campaign_s']:>9.1f}s{r['provider_error_rate']:>10.2%}"
              f"{r['throttled_429']:>7,}{r['campaign_sends_per_s']:>11,}{r['peak_sends_per_s']:>9,}{r['dead_lettered']:>5}"
              f"{r['duplicates']:>6}{r['ordering_violations']:>12,}")
    print("\n2. Consistency under 1% worker crashes and 2% read timeouts (30 s of transactional traffic)")
    print(f"{'configuration':<36}{'messages':>9}{'crashes':>9}{'timeouts':>9}{'reconciled':>11}"
          f"{'duplicates':>11}{'order viol':>11}{'final statuses':>34}")
    for r in results["exactly_once"]["rows"]:
        statuses = ", ".join(f"{k} {v:,}" for k, v in r["final_status"].items())
        print(f"{r['config']:<36}{r['messages']:>9,}{r['crashes']:>9}{r['ambiguous']:>9}{r['reconciled']:>11}"
              f"{r['duplicates']:>11}{r['ordering_violations']:>11}{statuses:>34}")
    print("\n3. The campaign alone (no rate limits): partitions and workers vs completion time")
    print(f"{'configuration':<30}{'bulk slots':>11}{'campaign':>10}{'sends/s':>10}{'provider calls':>16}{'dups':>6}")
    for r in results["scaling"]["rows"]:
        print(f"{r['config']:<30}{r['bulk_slots']:>11}{r['campaign_s']:>9.1f}s{r['sends_per_s']:>10,}"
              f"{r['provider_calls']:>16,}{r['duplicates']:>6}")


def build_service() -> NotificationService:
    """A service with a real clock, generous rate limits and two SMS providers behind a router."""
    clock = SystemClock()
    sms_a = ScriptedProvider(Channel.SMS, clock, "sms-a")
    sms_b = ScriptedProvider(Channel.SMS, clock, "sms-b")
    sms_a.throttle_next(3, retry_after_ms=1)  # the primary asks us to slow down...
    sms_a.fail_next(6)  # ...then fails a few calls (fewer than the breaker needs to open)
    router = ProviderRouter([
        ProviderState("sms-a", weight=3, max_in_flight=64, breaker=CircuitBreaker(open_ms=1_000)),
        ProviderState("sms-b", weight=1, max_in_flight=64, breaker=CircuitBreaker(open_ms=1_000)),
    ])
    providers = {Channel.EMAIL: FakeProvider(Channel.EMAIL, clock), Channel.PUSH: FakeProvider(Channel.PUSH, clock),
                 Channel.SMS: RoutedProvider(Channel.SMS, [sms_a, sms_b], router, clock)}
    service = NotificationService(clock, sample_registry(), providers=providers,
                                  rate_limiter=RateLimiter(clock, limit=1_000_000),
                                  retry=RetryPolicy(max_attempts=5, base_delay_ms=1))
    for i in range(200):
        service.preferences.set_profile(UserProfile(f"user{i}", phone=f"+1555{i:07d}", email=f"user{i}@example.com"))
    return service


def run_http_load(total: int = 3_000, clients: int = 8, retry_every: int = 10) -> dict:
    """Drive the real HTTP API with ``clients`` threads; return timings and checked counters."""
    service = build_service()
    server = make_server(service)
    serve_in_background(server)
    port = server.server_address[1]
    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    statuses: dict[int, int] = {}
    lock = threading.Lock()
    per_client = [total // clients + (1 if i < total % clients else 0) for i in range(clients)]

    def client(index: int, count: int) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            key = None
            for n in range(count):
                # Every retry_every-th request is a client retry of the previous one (same key, same body).
                if n % retry_every != retry_every - 1 or key is None:
                    key, user, code = f"c{index}-{n}", f"user{(index * 37 + n) % 200}", f"{n:06d}"
                body = json.dumps({"user_id": user, "template": "login_code", "variables": {"code": code},
                                   "channels": ["sms"], "priority": "urgent"})
                started = time.perf_counter()
                conn.request("POST", "/notifications", body=body,
                             headers={"Content-Type": "application/json", "Idempotency-Key": key,
                                      "X-Request-ID": f"load-{index}-{n}"})
                resp = conn.getresponse()
                resp.read()
                latency.observe(time.perf_counter() - started)
                with lock:
                    statuses[resp.status] = statuses.get(resp.status, 0) + 1
        finally:
            conn.close()

    threads = [threading.Thread(target=client, args=(i, n)) for i, n in enumerate(per_client)]
    started = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall = time.perf_counter() - started

    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
    processed = 0
    for _ in range(50):  # the worker: retries need a few ticks (1 ms back-off)
        conn.request("POST", "/worker/run")
        processed += json.loads(conn.getresponse().read())["processed"]
        if len(service.queue) == 0:
            break
        time.sleep(0.01)
    conn.request("GET", "/metrics")
    metrics = parse_prometheus_text(conn.getresponse().read().decode())
    conn.close()
    server.shutdown()
    server.server_close()

    retries = sum(sum(1 for n in range(c) if n % retry_every == retry_every - 1) for c in per_client)
    unique = total - retries
    sms = service.providers[Channel.SMS]
    report = {
        "requests": total,
        "clients": clients,
        "statuses": statuses,
        "wall_s": wall,
        "req_per_s": total / wall if wall else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "unique": unique,
        "routed": dict(sms.routed),
        "processed": processed,
    }
    accepted = metrics.get('http_requests_total{method="POST",route="/notifications",status="202"}', 0.0)
    replayed = metrics.get('http_requests_total{method="POST",route="/notifications",status="200"}', 0.0)
    checks = {
        "every request answered 202 (new) or 200 (client retry)": statuses == {202: unique, 200: retries},
        "server counted 202s and 200s like the clients": (accepted, replayed) == (unique, retries),
        "one notification per idempotency key": service.stats()["notifications"] == unique,
        "every notification sent exactly once": len(sms.sent) == unique
        and metrics.get('notification_deliveries{status="sent"}') == unique,
        "failover took the primary's failures": sms.routed["sms-b"] > 0 and sum(sms.routed.values()) == unique,
        "nothing queued or dead-lettered": metrics.get("notification_queue_depth") == 0
        and metrics.get("notification_dead_letters") == 0,
        "delivery histogram saw every send": metrics.get("notification_delivery_latency_seconds_count") == unique,
        "client histogram saw every request": latency.count == total,
    }
    report["checks"] = checks
    return report


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    lat = report["latency_ms"]
    print(f"\nReal HTTP run (machine-dependent): {report['requests']:,} POST /notifications from "
          f"{report['clients']} keep-alive clients to an in-process server on a free port")
    print(f"  {report['req_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, p95 {lat['p95']:.2f} ms, "
          f"p99 {lat['p99']:.2f} ms; {report['unique']:,} notifications, then the worker sent them "
          f"(sms-a {report['routed']['sms-a']:,}, sms-b {report['routed']['sms-b']:,}: weights 3:1, plus sms-a's failures)")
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

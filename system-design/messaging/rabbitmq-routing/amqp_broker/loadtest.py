"""``make load-test``: the deterministic simulation, the topic matcher timing, then a real HTTP run.

Part 1 prints the four tables of :mod:`amqp_broker.simulation` (virtual
clock, same numbers on every machine; the regression suite checks them
against ``tests/regression/golden/load_simulation.json``).

Part 2 times the trie and the regex matcher on this machine (the work
counts are deterministic and in ``topic_matching.json``; the microseconds
are not).

Part 3 starts the real HTTP API in this process on a free port (port 0):
publisher threads publish persistent messages to a topic exchange that
routes each one to two of three queues, and consumer threads (two per queue,
each on its own ``X-Channel``) pull batches, nack about 5% with requeue and
ack the rest with ``multiple``. Timings depend on the machine, so the run
only *checks correctness*: every publish confirmed, every copy consumed
exactly once (redeliveries aside), queues empty, and ``/metrics`` equal to
what the clients saw.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
import time
from collections import defaultdict

from amqp_broker.broker import Broker
from amqp_broker.clock import SystemClock
from amqp_broker.http_api import make_server, serve_in_background
from amqp_broker.matching import compare
from amqp_broker.metrics import Histogram, parse_prometheus_text
from amqp_broker.simulation import run_all


def _lat(lat: dict) -> str:
    return f"{lat['p50']:>9.1f}{lat['p95']:>9.1f}{lat['p99']:>10.1f}"


def print_simulation(r: dict) -> None:
    """Print the four simulation tables."""
    w = r["workloads"]
    p = w["prefetch"]
    print(f"Simulation (virtual clock, deterministic). Latency in ms, publish to processed.\n\n"
          f"1. Prefetch: {p['rate_per_s']:,}/s for {p['duration_s']} s to 4 consumers taking "
          f"{', '.join(str(x) for x in p['consumer_ms'])} ms per message, {p['one_way_ms']:g} ms network each way")
    print(f"{'prefetch':<12}{'done/s':>8}{'drained':>9}{'p50':>9}{'p95':>9}{'p99':>10}{'slow share':>12}"
          f"{'max held':>10}{'fast busy':>11}")
    for x in r["prefetch"]:
        print(f"{str(x['prefetch']):<12}{x['done_per_s_during_run']:>8,.0f}{x['drained_after_s']:>8.1f}s"
              f"{_lat(x['latency_ms'])}{x['slow_consumer_share']:>12.1%}{x['max_held_by_one_consumer']:>10,}"
              f"{x['fast_consumers_busy']:>11.0%}")
    c = w["crash"]
    print(f"\n2a. Broker crash at {c['crash_at_ms'] / 1000:g} s, back at {c['restart_at_ms'] / 1000:g} s: "
          f"{c['rate_per_s']:,}/s for {c['duration_s']} s, consumers paused {c['consumer_pause_ms'][0] / 1000:g} "
          f"to {c['consumer_pause_ms'][1] / 1000:g} s, fsync every {c['fsync_ms']} ms")
    print(f"{'configuration':<44}{'published':>10}{'lost':>7}{'dups':>7}{'p50':>9}{'p95':>9}{'p99':>10}"
          f"{'confirm p99':>13}")
    for x in r["crash"]:
        cp = "-" if x["confirm_p99_ms"] is None else f"{x['confirm_p99_ms']:.0f}"
        print(f"{x['name']:<44}{x['published']:>10,}{x['lost']:>7,}{x['duplicates']:>7,}{_lat(x['latency_ms'])}"
              f"{cp:>13}")
    print("\n2b. Replicated queue, 3 nodes: consumers paused 1 to 7 s; C restarts at 2 to 2.5 s, B dies at 5 s, "
          "leader A dies at 6 s and returns at 8 s")
    print(f"{'configuration':<38}{'published':>10}{'lost':>7}{'dups':>6}{'unavail':>9}{'copies':>8}{'p50':>9}"
          f"{'p99':>10}{'confirm p99':>13}")
    for x in r["replicated"]:
        lat = x["latency_ms"]
        print(f"{x['name']:<38}{x['published']:>10,}{x['lost_confirmed']:>7,}{x['duplicates']:>6,}"
              f"{x['unavailable_s']:>8.1f}s{x['safe_copies_before_leader_crash']:>8}{lat['p50']:>9.0f}"
              f"{lat['p99']:>10.0f}{x['confirm_p99_ms']:>13.0f}")
    pw = w["partitioning"]
    print(f"\n3. Partitioning and order: {pw['rate_per_s']:,}/s for {pw['duration_s']} s, {pw['keys']:,} keys "
          f"(Zipf {pw['zipf_s']:g}, hottest key {r['partitioning'][0]['hottest_key_share']:.1%}), "
          f"{pw['consumer_ms']:g} ms per message, prefetch {pw['prefetch']}, {pw['failure_prob']:.0%} transient failures")
    print(f"{'configuration':<44}{'done/s':>8}{'busiest':>9}{'out of order':>14}{'moved':>7}{'p50':>9}{'p95':>9}"
          f"{'p99':>10}")
    for x in r["partitioning"]:
        print(f"{x['name']:<44}{x['done_per_s']:>8,.0f}{x['busiest_consumer_utilisation']:>9.2f}"
              f"{x['out_of_order']:>14,}{x['keys_moved']:>7}{_lat(x['latency_ms'])}")
    b = w["backpressure"]
    print(f"\n4. Back-pressure: {b['rate_per_s']:,}/s of {b['message_bytes']:,}-byte messages for {b['duration_s']} s "
          f"into consumers that do about {b['consumers'] * 1000 / b['consumer_ms']:,.0f}/s; node memory "
          f"{b['node_memory_mb']} MB")
    print(f"{'mode':<16}{'published':>10}{'delivered':>11}{'lost':>8}{'refused':>9}{'waiting':>9}{'peak MB':>9}"
          f"{'OOM':>5}{'p50':>9}{'p95':>9}{'p99':>10}")
    for x in r["backpressure"]:
        print(f"{x['mode']:<16}{x['published']:>10,}{x['delivered']:>11,}{x['lost']:>8,}{x['refused']:>9,}"
              f"{x['publisher_blocked_s']:>8.1f}s{x['peak_memory_mb']:>9.1f}{x['oom_crashes']:>5}"
              f"{_lat(x['latency_ms'])}")


def print_matcher_timing() -> None:
    """Time both topic matchers on this machine."""
    print("\nTopic matching on this machine (machine-dependent): microseconds per message")
    print(f"{'bindings':>9}{'regex evals':>13}{'trie visits':>13}{'regex us':>10}{'trie us':>9}{'speed-up':>10}")
    for row in compare((100, 1_000, 10_000), messages=500, timed=True):
        print(f"{row['bindings']:>9,}{row['regex_evaluations_per_message']:>13,}"
              f"{row['trie_visits_per_message_mean']:>13.1f}{row['regex_us_per_message']:>10.1f}"
              f"{row['trie_us_per_message']:>9.1f}{row['regex_us_per_message'] / row['trie_us_per_message']:>9.0f}x")


QUEUES = {"load-eu": "load.eu.#", "load-us": "load.us.#", "load-all": "load.#"}


def run_http_load(publishers: int = 4, per_publisher: int = 500, consumers_per_queue: int = 2, batch: int = 20,
                  nack_share: float = 0.05, seed: int = 7) -> dict:
    """Drive the real HTTP API; return timings and the correctness checks."""
    broker = Broker(SystemClock())
    server = make_server(broker)
    serve_in_background(server)
    port = server.server_address[1]
    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    lock = threading.Lock()
    statuses: dict[int, int] = defaultdict(int)
    sent_requests = {"n": 0}

    def call(conn, method, path, body=None, channel="http", rid=None):
        headers = {"Content-Type": "application/json", "X-Channel": channel}
        if rid:
            headers["X-Request-ID"] = rid
        started = time.perf_counter()
        conn.request(method, path, body=json.dumps(body).encode() if body is not None else None, headers=headers)
        resp = conn.getresponse()
        raw = resp.read()
        latency.observe(time.perf_counter() - started)
        with lock:
            statuses[resp.status] += 1
            sent_requests["n"] += 1
        return resp.status, raw

    setup = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    call(setup, "PUT", "/exchanges/load", {"type": "topic"})
    for q, key in QUEUES.items():
        call(setup, "PUT", f"/queues/{q}", {"durable": True})
        call(setup, "POST", "/bindings", {"exchange": "load", "queue": q, "routing_key": key})

    expected: dict[str, set[str]] = {q: set() for q in QUEUES}
    confirms = defaultdict(int)
    publishing_done = threading.Event()

    def publisher(index: int) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            for n in range(per_publisher):
                mid = f"p{index}-{n:04d}"
                region = "eu" if n % 2 == 0 else "us"
                status, raw = call(conn, "POST", "/exchanges/load/publish",
                                   {"routing_key": f"load.{region}.order", "body": mid,
                                    "properties": {"delivery_mode": 2, "message_id": mid}},
                                   channel=f"pub-{index}", rid=f"load-{mid}")
                if status == 200:
                    r = json.loads(raw)
                    with lock:
                        confirms[r["confirm"]] += 1
                        for q in r["routed"]:
                            expected[q].add(mid)
        finally:
            conn.close()

    consumed: dict[str, dict[str, int]] = {q: defaultdict(int) for q in QUEUES}
    nacked = defaultdict(int)
    redelivered_seen = defaultdict(int)

    def consumer(queue: str, index: int) -> None:
        rng = random.Random(seed * 100 + index)
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        channel = f"{queue}-c{index}"
        try:
            while True:
                status, raw = call(conn, "POST", f"/queues/{queue}/get", {"count": batch}, channel=channel)
                msgs = json.loads(raw)["messages"] if status == 200 else []
                if not msgs:
                    with lock:
                        finished = publishing_done.is_set() and len(consumed[queue]) >= len(expected[queue])
                    if finished:
                        return
                    time.sleep(0.002)
                    continue
                keep = []
                for m in msgs:
                    if m["redelivered"]:
                        with lock:
                            redelivered_seen[queue] += 1
                    if rng.random() < nack_share:
                        call(conn, "POST", "/nack", {"delivery_tag": m["delivery_tag"], "requeue": True},
                             channel=channel)
                        with lock:
                            nacked[queue] += 1
                    else:
                        keep.append(m)
                if keep:
                    # Ack every kept delivery in one call when they are the newest tags, else one by one.
                    tags = [m["delivery_tag"] for m in keep]
                    if len(keep) == len(msgs):
                        call(conn, "POST", "/ack", {"delivery_tag": tags[-1], "multiple": True}, channel=channel)
                    else:
                        for t in tags:
                            call(conn, "POST", "/ack", {"delivery_tag": t}, channel=channel)
                    with lock:
                        for m in keep:
                            consumed[queue][m["body"]] += 1
        finally:
            conn.close()

    pubs = [threading.Thread(target=publisher, args=(i,)) for i in range(publishers)]
    cons = [threading.Thread(target=consumer, args=(q, i)) for q in QUEUES for i in range(consumers_per_queue)]
    started = time.perf_counter()
    for t in pubs + cons:
        t.start()
    for t in pubs:
        t.join()
    publishing_done.set()
    for t in cons:
        t.join()
    wall = time.perf_counter() - started

    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    conn.request("GET", "/metrics")
    metrics = parse_prometheus_text(conn.getresponse().read().decode())
    conn.close()
    server.shutdown()
    server.server_close()

    def m(name: str) -> float:
        return metrics.get(name, 0.0)

    published = publishers * per_publisher
    requests_counted = sum(v for k, v in metrics.items() if k.startswith("http_requests_total{"))
    report = {
        "publishers": publishers, "consumers": consumers_per_queue * len(QUEUES), "published": published,
        "copies": sum(len(v) for v in expected.values()), "requests": sent_requests["n"], "wall_s": wall,
        "req_per_s": sent_requests["n"] / wall if wall else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "nacked": sum(nacked.values()), "redelivered_seen": sum(redelivered_seen.values()),
        "statuses": dict(sorted(statuses.items())),
    }
    report["checks"] = {
        "only 200 and 201 answers": set(statuses) <= {200, 201},
        "every publish confirmed (ack)": confirms.get("ack", 0) == published and len(confirms) == 1,
        "each message routed to 2 of the 3 queues":
            all(len(expected["load-all"]) == published and len(expected[q]) == published // 2
                for q in ("load-eu", "load-us")),
        "every copy consumed exactly once (after redeliveries)":
            all(set(consumed[q]) == expected[q] and max(consumed[q].values()) == 1 for q in QUEUES),
        "queues empty: no ready and no unacked left":
            all(m(f'amqp_queue_messages_ready{{queue="{q}"}}') == 0
                and m(f'amqp_queue_messages_unacked{{queue="{q}"}}') == 0 for q in QUEUES),
        "metrics: published = publishes sent":
            m('amqp_messages_published_total{exchange="load"}') == published,
        "metrics: acked per queue = copies consumed":
            all(m(f'amqp_messages_acked_total{{queue="{q}"}}') == len(consumed[q]) for q in QUEUES),
        "metrics: requeued = nacks sent, redelivered >= redeliveries seen":
            sum(m(f'amqp_messages_requeued_total{{queue="{q}"}}') for q in QUEUES) == sum(nacked.values())
            and sum(m(f'amqp_messages_redelivered_total{{queue="{q}"}}') for q in QUEUES)
            >= sum(redelivered_seen.values()),
        "metrics: every HTTP request counted (setup included)": requests_counted == sent_requests["n"],
        "client histogram saw every request": latency.count == sent_requests["n"],
    }
    return report


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    lat = report["latency_ms"]
    print(f"\nReal HTTP run (machine-dependent): {report['publishers']} publisher and {report['consumers']} consumer "
          f"threads on keep-alive connections, in-process server on a free port")
    print(f"  {report['published']:,} publishes ({report['copies']:,} queue copies), {report['requests']:,} requests "
          f"in {report['wall_s']:.2f} s = {report['req_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, "
          f"p95 {lat['p95']:.2f} ms, p99 {lat['p99']:.2f} ms; {report['nacked']} nacks with requeue, "
          f"{report['redelivered_seen']} redeliveries seen")
    for name, ok in report["checks"].items():
        print(f"  [{'ok' if ok else 'FAIL'}] {name}")


def main() -> int:
    """Run all parts; exit status 1 if a correctness check failed."""
    print_simulation(run_all())
    print_matcher_timing()
    report = run_http_load()
    print_http_run(report)
    return 0 if all(report["checks"].values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())

"""``make load-test``: (a) the deterministic holiday-weekend simulation, (b) a short real HTTP run.

(a) prints the tables of :func:`hotel.simulation.run_all` (virtual clock,
same numbers on every machine; stored in ``golden/load_simulation.json``).

(b) starts the real server on a free port and sends about 3,800 requests
from 16 client threads, each on its own keep-alive connection: searches,
reservations for the holiday weekend in a few small hotels (so they sell
out), "my bookings" right after a booking, cancellations and date changes.
One reservation in five is sent a second time **at the same moment** from
another thread with the same ``Idempotency-Key`` (a double click, or a
retry racing the original); a 409 ``in_progress`` is retried. Then it
checks, and exits 1 if any check fails:

* no 5xx answer;
* no night sold beyond inventory plus allowance, no counter drift, no
  double charge, and the search cache equal to the shards once settled;
* the payment gateway holds exactly the money every reservation says;
* no guest holds two active reservations (each guest made one booking
  attempt, under one key), and both copies of a duplicated request got the
  same answer;
* "my bookings" with read-your-writes always showed the booking just made;
* ``/metrics`` agrees with what the clients saw.

Timings in (b) depend on the machine; the checks do not.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import argparse
import http.client
import json
import random
import sys
import threading
import time
from collections import Counter as Tally

from hotel.http_api import make_server, serve_in_background
from hotel.live import LiveConfig, LiveService
from hotel.metrics import Histogram, parse_prometheus_text
from hotel.simulation import run_all

#: Small hotels the clients book into, so the weekend sells out during the run.
TARGET_HOTELS = ("lis-001", "lis-003", "lis-005", "lis-008", "lis-013", "lis-021")
WEEKEND = [("2027-04-30", "2027-05-03"), ("2027-04-30", "2027-05-02"), ("2027-05-01", "2027-05-03"),
           ("2027-05-01", "2027-05-02")]


# -- (a) the simulation --------------------------------------------------------------------
def _lat(lat: dict) -> str:
    return f"{lat['p50']:>8,.1f}{lat['p95']:>8,.1f}{lat['p99']:>9,.1f}"


def print_simulation(r: dict) -> None:
    """Print every table of the load simulation."""
    s = r["setup"]
    print(f"Simulation (virtual clock, deterministic): a holiday weekend in {s['city']} ({s['hotels']} hotels), "
          f"{s['duration_s']:g} s of traffic rising from {s['base_rate']:g} to {s['peak_rate']:g} arrivals/s when a "
          f"stadium event goes on sale; mix {', '.join(f'{k} {v:.0%}' for k, v in s['mix'].items())}. "
          f"{s['payment_timeout_rate']:.0%} of payment calls time out, {s['duplicate_rate']:.0%} of bookings are "
          f"sent twice. A shard statement costs {s['stmt_ms']:g} ms + {s['row_ms']:g} ms per row read; requests "
          f"older than {s['deadline_s']:g} s are shed. Latency in ms.")
    print(f"\n1. Configurations (stadium hotels {', '.join(s['stadium_hotels'])})")
    print(f"{'configuration':<52}{'p50':>8}{'p95':>8}{'p99':>9}{'book p99':>10}{'search p99':>12}{'errors':>8}"
          f"{'busiest':>9}{'stale sold out':>16}{'oversold':>10}{'double':>8}")
    for x in r["runs"]:
        print(f"{x['name']:<52}{_lat(x['latency_ms'])}{x['reservation_latency_ms']['p99']:>10,.1f}"
              f"{x['search_p99_ms']:>12,.1f}{x['error_rate']:>8.2%}{x['busiest_shard']:>9.2f}"
              f"{x['counts'].get('sold_out_stale_cache', 0):>16}{x['over_allowance']:>10}{x['double_bookings']:>8}")
    titles = {"duplicate_requests": "duplicate requests (a retry or a double click)",
              "payment_timeouts": "payment gateway timeouts", "reordered_events": "inventory events reordered"}
    for n, (key, rows) in enumerate(r["failures"].items(), 2):
        print(f"\n{n}. Failure: {titles.get(key, key)}")
        print(f"{'configuration':<52}{'requests':>10}{'confirmed':>11}{'replays':>9}{'double bookings':>17}"
              f"{'double charges':>16}{'stale cache':>13}")
        for x in rows:
            stale = x["cache_stale_entries_after_settle"]
            print(f"{x['name']:<52}{x['requests']:>10,}{x['counts'].get('confirmed', 0):>11,}"
                  f"{x['counts'].get('replays', 0):>9,}{x['double_bookings']:>17}{x['double_charges']:>16}"
                  f"{'n/a' if stale is None else stale:>13}")
    p = r["partitioning"]
    a = p["add_shard"]
    print(f"\n{len(r['failures']) + 2}. Partitioning: {p['slots']} slots; hotels per shard {p['hotels_per_shard_4']}; "
          f"the stadium hotels sit on shards {p['stadium_shards_4']}. Adding a fifth shard moved {a['slots_moved']} "
          f"slots, {a['hotels_moved']} hotels and {a['rows_moved']:,} rows of theirs (now "
          f"{p['hotels_per_shard_5']}); pinning the stadium hotels to shards 0, 1 and 2 gives "
          f"{p['hotels_per_shard_pinned']}. Rows before and after: {p['inventory_rows_before']:,} and "
          f"{p['inventory_rows_after']:,}.")


# -- (b) the real HTTP run -------------------------------------------------------------------
class _Conn:
    """One keep-alive connection; returns (status, headers, json or text)."""

    def __init__(self, port: int) -> None:
        self.port = port
        self.conn = http.client.HTTPConnection("127.0.0.1", port, timeout=30)

    def call(self, method: str, path: str, body: dict | None = None,
             headers: dict | None = None) -> tuple[int, dict, object]:
        data = json.dumps(body).encode() if body is not None else None
        hdrs = {"Content-Type": "application/json", **(headers or {})}
        for attempt in range(2):
            try:
                self.conn.request(method, path, body=data, headers=hdrs)
                resp = self.conn.getresponse()
                raw = resp.read()
                break
            except (ConnectionError, http.client.HTTPException):
                self.conn.close()
                self.conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=30)
                if attempt:
                    raise
        h = {k.lower(): v for k, v in resp.getheaders()}
        payload = json.loads(raw) if h.get("content-type", "").startswith("application/json") else raw.decode()
        return resp.status, h, payload

    def close(self) -> None:
        self.conn.close()


def run_http_load(clients: int = 16, per_client: int = 190, duplicate_share: float = 0.2, seed: int = 1,
                  config: LiveConfig | None = None) -> dict:
    """Serve on a free port, send the mixed load, then check the invariants. Returns a report."""
    live = LiveService(config or LiveConfig(event_lag_s=0.2)).start()
    server = make_server(live, port=0)
    serve_in_background(server)
    port = server.server_address[1]
    lat = Histogram("client_latency_seconds", "", window=None)
    lock = threading.Lock()
    statuses: Tally = Tally()
    kinds: Tally = Tally()
    answers: dict[str, list[tuple[int, str | None]]] = {}
    replays_seen = 0
    ryw_misses = 0
    in_progress = 0
    sent = 0

    def bump(kind: str) -> None:
        with lock:
            kinds[kind] += 1

    def timed(conn: _Conn, method: str, path: str, body: dict | None = None, headers: dict | None = None):
        nonlocal sent
        t0 = time.perf_counter()
        status, h, payload = conn.call(method, path, body, headers)
        lat.observe(time.perf_counter() - t0)
        with lock:
            statuses[status] += 1
            sent += 1
        return status, h, payload

    def reserve(conn: _Conn, body: dict, key: str, rid_tag: str) -> tuple[int, dict, object]:
        nonlocal replays_seen, in_progress
        while True:
            status, h, payload = timed(conn, "POST", "/reservations", body,
                                       {"Idempotency-Key": key, "X-Request-ID": rid_tag})
            if status == 409 and isinstance(payload, dict) and payload.get("error") == "in_progress":
                with lock:
                    in_progress += 1
                time.sleep(0.02)
                continue
            with lock:
                if h.get("idempotent-replayed") == "true":
                    replays_seen += 1
                answers.setdefault(f"{body['guest_id']}/{key}", []).append(
                    (status, payload.get("reservation_id") if isinstance(payload, dict) else None))
            return status, h, payload

    def client(index: int) -> None:
        nonlocal ryw_misses
        rng = random.Random(seed * 1000 + index)
        conn = _Conn(port)
        mine: list[str] = []
        attempt = 0
        for _ in range(per_client):
            roll = rng.random()
            ci, co = rng.choice(WEEKEND)
            if roll < 0.50:
                bump("search")
                city = rng.choice(("lisbon", "lisbon", "porto"))
                source = "db" if rng.random() < 0.1 else "cache"
                timed(conn, "GET", f"/search?city={city}&check_in={ci}&check_out={co}&source={source}")
            elif roll < 0.82:
                bump("reservation")
                attempt += 1
                guest = f"c{index:02d}-g{attempt:03d}"
                key = f"k-{index:02d}-{attempt:03d}"
                body = {"guest_id": guest, "hotel_id": rng.choice(TARGET_HOTELS), "room_type": "std",
                        "check_in": ci, "check_out": co, "rooms": rng.choice((1, 1, 1, 2)),
                        "payment": {"mode": rng.choice(("pay_now", "pay_at_hotel")),
                                    "card": "tok_declined" if rng.random() < 0.03 else "tok_visa"}}
                dup = None
                if rng.random() < duplicate_share:
                    bump("duplicated")

                    def twin() -> None:
                        c2 = _Conn(port)
                        try:
                            reserve(c2, body, key, f"lt-{index:02d}-{attempt:03d}-b")
                        finally:
                            c2.close()
                    dup = threading.Thread(target=twin)
                    dup.start()
                status, _, payload = reserve(conn, body, key, f"lt-{index:02d}-{attempt:03d}-a")
                if dup is not None:
                    dup.join()
                if status == 201:
                    mine.append(payload["reservation_id"])
                    s2, _, mb = timed(conn, "GET", f"/guests/{guest}/reservations?consistency=read_your_writes")
                    if s2 != 200 or payload["reservation_id"] not in {r["reservation_id"] for r in
                                                                      mb["reservations"]}:
                        with lock:
                            ryw_misses += 1
            elif roll < 0.90:
                bump("my_bookings")
                guest = f"c{index:02d}-g{max(1, attempt):03d}"
                timed(conn, "GET", f"/guests/{guest}/reservations?consistency="
                      f"{rng.choice(('read_your_writes', 'replica'))}")
            elif roll < 0.95 and mine:
                bump("cancel")
                timed(conn, "POST", f"/reservations/{mine.pop(rng.randrange(len(mine)))}/cancel", {})
            elif mine:
                bump("modify")
                ci2, co2 = rng.choice(WEEKEND)
                timed(conn, "POST", f"/reservations/{rng.choice(mine)}/modify", {"check_in": ci2, "check_out": co2})
            else:
                bump("availability")
                timed(conn, "GET", f"/hotels/{rng.choice(TARGET_HOTELS)}/availability?check_in={ci}&check_out={co}")
        conn.close()

    started = time.perf_counter()
    threads = [threading.Thread(target=client, args=(i,)) for i in range(clients)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    burst_s = time.perf_counter() - started
    settled = live.settle(timeout_s=10.0)
    live.tick()
    admin = _Conn(port)
    _, _, audit = admin.call("GET", "/admin/audit")
    _, _, metrics_text = admin.call("GET", "/metrics")
    admin.close()
    m = parse_prometheus_text(metrics_text)

    active_per_guest: Tally = Tally()
    wrong_money = 0
    for store in live.inventory.stores:
        with store.lock:
            for row in store.conn.execute("SELECT guest_id FROM reservations WHERE status IN ('held', 'confirmed')"):
                active_per_guest[row["guest_id"]] += 1
            for row in store.conn.execute("SELECT * FROM reservations"):
                owed = row["fee_cents"] + (row["amount_cents"] if row["status"] == "confirmed"
                                           and row["payment_mode"] == "pay_now" else 0)
                wrong_money += not owed == row["charged_cents"] == live.payments.net_for(row["reservation_id"])
    confirmed_keys = sum(1 for v in answers.values() if v[0][0] == 201)
    duplicates = [v for v in answers.values() if len(v) > 1]
    mismatched = sum(1 for v in duplicates if len(set(v)) > 1)
    live.stop()
    server.shutdown()
    server.server_close()

    def metric(name: str) -> float:
        return m.get(name, 0.0)

    http_total = sum(v for k, v in m.items() if k.startswith("http_requests_total{")
                     and 'route="/metrics"' not in k and 'route="/admin/audit"' not in k)
    report = {
        "clients": clients, "requests": sent, "burst_s": round(burst_s, 2), "req_per_s": round(sent / burst_s, 1),
        "latency_ms": {k: round(v * 1000, 2) for k, v in lat.percentiles().items()},
        "statuses": {str(k): v for k, v in sorted(statuses.items())}, "kinds": dict(sorted(kinds.items())),
        "reservation_keys": len(answers), "confirmed_keys": confirmed_keys, "duplicated_keys": len(duplicates),
        "replays_seen": replays_seen, "in_progress_retries": in_progress, "audit": audit,
        "checks": {
            "no 5xx answers": all(s < 500 for s in statuses),
            "no night sold beyond inventory + allowance": audit["over_allowance"] == 0
            and audit["sold_beyond_allowance"] == 0,
            "no counter drift (reserved = sum of active reservations)": audit["drift"] == 0,
            "no guest with two active reservations": max(active_per_guest.values(), default=0) <= 1,
            "duplicated requests got the same answer": mismatched == 0,
            "no double charge": audit["double_charges"] == 0,
            "the money taken is what every reservation says": wrong_money == 0 and audit["pending_money"] == 0,
            "read-your-writes showed every new booking": ryw_misses == 0,
            "search cache equals the shards once settled": settled and audit["stale_cache_entries"] == 0,
            "some rooms sold out (the run had contention)": statuses.get(409, 0) > 0,
            "/metrics counts every request": http_total == sent,
            "/metrics counts the replays the clients saw": metric("hotel_idempotent_replays_total") == replays_seen,
            "/metrics nights over allowance is 0": metric("hotel_nights_over_allowance") == 0,
        },
    }
    return report


def print_http(r: dict) -> None:
    """Print the real run's report."""
    lat = r["latency_ms"]
    print(f"\nReal HTTP run (this machine, port 0; timings are machine-dependent): {r['clients']} clients sent "
          f"{r['requests']:,} requests in {r['burst_s']:.1f} s ({r['req_per_s']:,.0f} req/s); client latency ms "
          f"p50 {lat['p50']:.1f}, p95 {lat['p95']:.1f}, p99 {lat['p99']:.1f}")
    print(f"  mix {r['kinds']}; answers {r['statuses']}")
    a = r["audit"]
    print(f"  {r['reservation_keys']} reservation keys ({r['duplicated_keys']} sent twice at once), "
          f"{r['confirmed_keys']} confirmed, {r['replays_seen']} answered from the idempotency store, {r['in_progress_retries']} "
          f"retried after 409 in_progress; "
          f"{a['reserved_room_nights']:,} room-nights reserved, {a['active_reservations']} active reservations")
    for name, ok in r["checks"].items():
        print(f"  [{'ok' if ok else 'FAIL'}] {name}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--http-only", action="store_true", help="skip the simulation tables")
    args = parser.parse_args(argv)
    if not args.http_only:
        print_simulation(run_all())
    report = run_http_load()
    print_http(report)
    return 0 if all(report["checks"].values()) else 1


if __name__ == "__main__":
    sys.exit(main())

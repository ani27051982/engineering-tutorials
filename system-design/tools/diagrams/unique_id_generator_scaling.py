"""Extra diagram for system-design/unique-id-generator (Rust): running it at scale.

scaling: a fleet of ID nodes in two datacenters behind a router, each node
leasing its worker number from its datacenter's lease store; the lease
timeline through a GC pause (leases.json); the four clock-rollback strategies
(rollback.json); the load-test results for 1, 4 and 16 nodes (loadtest.json);
and how far IDs from different nodes land out of order as clock skew grows
(fleet.json). Every number is read from the golden files.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, zone

PATTERN = "unique-id-generator"


def _fleet(c: Canvas) -> None:
    clients = [box(c, 40, 200 + i * 190, 250, 300 + i * 190, f"Clients in DC {i}", ["GET /snowflake"], "gray",
                   title_size=20) for i in range(2)]
    router = box(c, 300, 250, 560, 440, "Router", ["least loaded", "ties taken in turn", "eject after 3 fails",
                                                   "retry once elsewhere"], "purple", title_size=21, line_size=17)
    for b in clients:
        c.arrow([(b.x1, b.cy), (275, b.cy), (275, router.cy), (router.x0, router.cy)])
    nodes = {}
    for d, x0 in enumerate([610, 1200]):
        zone(c, x0, 150, x0 + 570, 530, f"Datacenter {d}: IDs carry dc = {d}", "blue")
        col = []
        for i, w in enumerate([0, 1, 7]):
            col.append(box(c, x0 + 30, 200 + i * 95, x0 + 280, 275 + i * 95, f"node: worker {w}",
                           ["256 IDs per ms"], "blue", title_size=19, line_size=16))
        nodes[d] = col
        store = box(c, x0 + 330, 230, x0 + 550, 370, "Lease store", ["etcd / ZooKeeper", "TTL, CAS,", "fencing token"],
                    "green", title_size=20, line_size=16)
        for n in col:
            c.arrow([(n.x1, n.cy), (x0 + 305, n.cy), (x0 + 305, store.cy), (store.x0, store.cy)], dash=True)
        c.text(x0 + 30, 488, "same worker numbers in both DCs: the dc field keeps them apart", 15, color=QUIET)
    for n in nodes[0]:
        c.arrow([(router.x1, router.cy), (585, router.cy), (585, n.cy), (n.x0, n.cy)])
    for n in nodes[1]:
        c.arrow([(router.cx, router.y1), (router.cx, 565), (1190, 565), (1190, n.cy), (n.x0, n.cy)])
    c.text_c(810, 565, "clients of DC 1, and failover when DC 0 has no healthy node", 18, color=QUIET, bg=WHITE)


def _leases(c: Canvas) -> None:
    lz = golden(PATTERN, "leases.json")
    gc = lz["gc_pause"]
    zone(c, 20, 610, 890, 930, "Worker 0 through a GC pause (leases.json)", "green")
    x0, x1, span = 70, 860, 3500
    X = lambda ms: x0 + (x1 - x0) * ms / span  # noqa: E731
    fence = gc["fence_ms"]
    # A's lease and its pause.
    stroke, fill = PAL["blue"]
    c.rect(X(0), 680, X(fence), 712, 6, fill, stroke, 2)
    c.text_c((X(0) + X(fence)) / 2, 696, f"A: lease to {fence:,} ms", 15, bold=True)
    gs, gf = PAL["gray"]
    c.rect(X(gc["a_last_timestamp_ms"]), 680, X(3332), 712, 6, gf, gs, 1.5)
    c.text_c((X(fence) + X(3332)) / 2, 696, "A frozen (GC pause)", 15, color=QUIET)
    cs, cf = PAL["red"]
    c.circle(X(3332), 696, 9, cf, cs, 2.5)
    c.text(X(3332) - 14, 722, "wakes: refused", 15, color=cs, anchor="r")
    # C's lease, valid from the fence.
    stroke, fill = PAL["green"]
    c.rect(X(fence), 760, X(span), 792, 6, fill, stroke, 2)
    c.text_c((X(fence) + X(span)) / 2, 776, f"C: worker 0, valid from {fence:,} ms (acquired at 1,500)", 15,
             bold=True)
    c.line([(X(fence), 660), (X(fence), 808)], PAL["red"][0], 2.5, dash=True)
    for ms in range(0, span + 1, 1000):
        c.line([(X(ms), 816), (X(ms), 824)], QUIET, 2)
        c.text_c(X(ms), 838, f"{ms:,} ms", 14, color=QUIET)
    c.text(40, 860, f"A's last ID carries {gc['a_last_timestamp_ms']:,} ms, C's first {gc['c_first_timestamp_ms']:,} ms: "
                    f"{gc['distinct']} of {gc['a_ids'] + gc['c_ids']} distinct.", 16)
    c.text(40, 888, f"Without the fence: {gc['without_fence_duplicates_of_100']} of 100 IDs duplicated. "
                    f"Stale replica: both claimers got worker "
                    f"{lz['consistency']['stale_replica_workers'][0]}.", 16, color=PAL["red"][0])


def _rollback(c: Canvas) -> None:
    rb = golden(PATTERN, "rollback.json")
    zone(c, 910, 610, 1780, 930, "Clock steps back 5 ms, then 30 ms (rollback.json)", "amber")
    c.text(935, 652, f"{len(rb['strategies'])} strategies, 80 requests of {rb['ids_per_request']} IDs; "
                     "bar = requests refused", 16, color=QUIET)
    for i, s in enumerate(rb["strategies"]):
        y = 690 + i * 56
        name = s["strategy"].split(" (")[0]
        chip(c, 935, y, name, "amber", size=16, h=32)
        refused = s["refused_requests"]
        w = 260 * refused / s["requests"]
        stroke, fill = PAL["red"]
        if refused:
            c.rect(1120, y + 4, 1120 + w, y + 28, 5, fill, stroke, 2)
        c.text(1130 + w, y + 6, f"{refused} refused", 16, color=QUIET)
        if s["slept_ms"]:
            note = f"slept {s['slept_ms']} ms, queue up to {s['max_queue_delay_ms']} ms"
        elif s["borrowed_ids"]:
            note = f"timestamps up to {s['max_ahead_ms']} ms ahead"
        elif s["spare_switches"]:
            note = f"{s['spare_switches']} spare worker ids used up"
        else:
            note = "down for the whole step"
        c.text(1470, y + 6, note, 15, color=QUIET)


def _loadtest(c: Canvas) -> None:
    lt = golden(PATTERN, "loadtest.json")
    w = lt["workload"]
    zone(c, 20, 950, 1180, 1270, "make load-test: 1, 4 and 16 nodes on a virtual clock (loadtest.json)", "purple")
    c.text(40, 990, f"{w['base_ids_per_ms']} IDs/ms, bursts of {w['burst_ids_per_ms']} IDs/ms; "
                    f"{w['ids_per_ms_per_node']} IDs per ms per node; two clock steps; p99 on a log scale, red over 5 ms", 15,
           color=QUIET)
    heads = [(40, "config"), (330, "busiest 10 ms, /s"), (520, "waits"), (600, "errors"), (700, "p99 latency")]
    for x, h in heads:
        c.text(x, 1022, h, 16, bold=True)
    lo, hi = math.log10(10), math.log10(100_000)
    for i, r in enumerate(lt["configs"]):
        y = 1054 + i * 42
        c.text(40, y, r["name"], 16)
        c.text(330, y, f"{r['peak_ids_per_s']:,}", 16, mono=True)
        c.text(520, y, f"{r['exhaustion_waits']:,}", 16, mono=True)
        c.text(600, y, f"{r['error_pct']}%", 16, mono=True)
        frac = (math.log10(max(r["p99_us"], 10)) - lo) / (hi - lo)
        bw = 320 * frac
        kind = "red" if r["p99_us"] > 5_000 else "green"
        stroke, fill = PAL[kind]
        c.rect(700, y - 2, 700 + max(bw, 6), y + 22, 5, fill, stroke, 2)
        label = f"{r['p99_us'] / 1000:.1f} ms" if r["p99_us"] >= 1_000 else f"{r['p99_us']} us"
        c.text(710 + max(bw, 6), y, label, 16, color=QUIET)
    dups = sum(r["duplicates"] for r in lt["configs"])
    c.text(40, 1260 - 34, f"Duplicates across all four runs: {dups}. One node is capped by its 8-bit sequence; "
                          "sticky routing sends all of the hot client to one node.", 15, color=QUIET)


def _ksort(c: Canvas) -> None:
    fl = golden(PATTERN, "fleet.json")["ksort_by_skew"]
    zone(c, 1200, 950, 1780, 1270, "Order across nodes (fleet.json)", "teal")
    c.text(1220, 990, f"{fl['nodes']} nodes, {fl['ids']:,} IDs; how far behind", 15, color=QUIET)
    c.text(1220, 1012, "the newest earlier ID an ID can land", 15, color=QUIET)
    rows = fl["rows"]
    mx = max(r["max_lag_ms"] for r in rows) or 1
    for i, r in enumerate(rows):
        y = 1046 + i * 40
        spread = r["skew_spread_ms"]
        c.text(1220, y, f"skew +/-{spread} ms" if spread else "no skew", 15)
        bw = 230 * r["max_lag_ms"] / mx
        stroke, fill = PAL["teal"]
        c.rect(1400, y - 1, 1400 + max(bw, 4), y + 21, 5, fill, stroke, 2)
        c.text(1410 + max(bw, 4), y, f"{r['max_lag_ms']} ms", 15, color=QUIET, bg=WHITE)


def scaling() -> Canvas:
    c = Canvas(1384, "Unique ID generator at scale: leases, clocks, a fleet behind a router",
               "Worker numbers come from leases; the ID's own timestamp is the fence. Numbers from "
               "tests/regression/golden (leases, rollback, loadtest, fleet).")
    _fleet(c)
    _leases(c)
    _rollback(c)
    _loadtest(c)
    _ksort(c)
    legend(c, [("blue", "node / lease A"), ("green", "lease store / new holder / fast"), ("purple", "router"),
               ("amber", "rollback strategy"), ("red", "refused or too slow"), ("teal", "how far out of order"),
               ("gray", "frozen / clients"), ("arrow", "request"), ("dash", "lease, renewed every TTL/3"),
               ("dash-red", "fence: lease A ends")])
    return c


DIAGRAMS = {"scaling": scaling}

"""Third diagram of system-design/consistent-hashing (Go): running it at scale.

Adds ``docs/scaling.png`` (and ``.svg``) to the consistent-hashing lesson, next to
the architecture and algorithms images drawn in ``consistent-hashing.py``. Every
number is read from consistent-hashing/tests/regression/golden/*.json: the
virtual-clock load test (four schemes while a node joins and another crashes,
and its per-second p99 timeline), the hot-key comparison, the membership
changes under live traffic and the zone-aware replica placement.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, golden, legend, line_height, wrap, zone

PATTERN = "consistent-hashing"

SCHEME_KIND = ["gray", "green", "blue", "red"]  # ring, bounded load, rendezvous, jump
HOT_KIND = ["gray", "green", "purple", "teal"]  # none, bounded load, salting, read replicas


def _bar(c: Canvas, x, y, w, h, kind, label, size=16):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _para(c: Canvas, x, y, s, size, width):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=QUIET)
        y += 24
    return y


def _schemes_panel(c: Canvas) -> None:
    data = golden(PATTERN, "load_test_simulation.json")
    rows, wl = data["results"], data["workload"]
    zone(c, 20, 140, 890, 680, "1. Four schemes, one workload (load_test_simulation.json)", "blue")
    _para(c, 40, 176, f"{wl['rate_per_s']:,.0f} req/s for {wl['duration_s']:.0f} s, {wl['keys']:,} Zipf keys, 5 nodes of "
                      f"2,000 req/s. Node f joins at 10 s with a cold cache, node c crashes at 20 s.", 17, 830)
    max_p99 = max(r["p99_ms"] for r in rows)
    max_moved = max(r["keys_moved_on_crash"] for r in rows)
    c.text(40, 250, "p99 latency (250 ms timeout)", 18, bold=True)
    c.text(470, 250, "keys with a new owner (c crashes)", 18, bold=True)
    for i, r in enumerate(rows):
        yy = 288 + i * 82
        kind = SCHEME_KIND[i]
        c.text(40, yy, r["name"], 17, bold=True)
        c.text(470, yy, f"max/mean load {r['max_over_mean']:.2f}", 16, color=QUIET)
        _bar(c, 40, yy + 28, 250 * r["p99_ms"] / max_p99, 30, kind, f"{r['p99_ms']:.0f} ms")
        pct = 100 * r["keys_moved_on_crash"] / wl["keys"]
        _bar(c, 470, yy + 28, 250 * r["keys_moved_on_crash"] / max_moved, 30, kind,
             f"{r['keys_moved_on_crash']:,} ({pct:.0f}%)")
    jump = rows[3]
    _para(c, 40, 620, f"Jump hash cannot drop a middle bucket: renumbering moves {jump['keys_moved_on_crash']:,} keys "
                      f"and keeps p99 at the timeout to the end ({jump['error_rate_pct']:.2f}% errors).", 16, 830)


def _timeline_panel(c: Canvas) -> None:
    data = golden(PATTERN, "load_test_simulation.json")
    rows = data["results"]
    zone(c, 910, 140, 1780, 680, "2. p99 latency second by second (per_second_p99_ms)", "purple")
    _para(c, 930, 176, "Requests that arrived in each second. The ring's hot node is at its capacity until f takes "
                       "a key off it; then f is slow until its cache is warm.", 17, 830)
    x0, x1, y_top, y_bot = 1000, 1740, 300, 590
    top = 260.0
    sx = lambda s: x0 + (x1 - x0) * s / 30  # noqa: E731
    sy = lambda ms: y_bot - (y_bot - y_top) * min(ms, top) / top  # noqa: E731
    grey = (156, 163, 175)
    c.line([(x0, y_bot), (x1, y_bot)], grey, 2)
    c.line([(x0, y_top), (x0, y_bot)], grey, 2)
    for ms in (0, 100, 200):
        c.line([(x0 - 6, sy(ms)), (x0, sy(ms))], grey, 2)
        c.text(x0 - 12, sy(ms) - 10, f"{ms}", 15, color=QUIET, anchor="r")
    c.text(930, y_top - 36, "p99 ms", 15, color=QUIET)
    for s in range(0, 31, 5):
        c.line([(sx(s), y_bot), (sx(s), y_bot + 6)], grey, 2)
        c.text_c(sx(s), y_bot + 20, f"{s} s", 15, color=QUIET)
    for at, label in ((10, "f joins"), (20, "c crashes")):
        c.line([(sx(at), y_top - 8), (sx(at), y_bot)], grey, 2, dash=True)
        c.text(sx(at) + 6, y_top - 30, label, 15, bold=True, color=QUIET)
    for i, r in enumerate(rows):
        pts = [(sx(s + 0.5), sy(v)) for s, v in enumerate(r["per_second_p99_ms"])]
        c.line(pts, PAL[SCHEME_KIND[i]][0], 3)
    x = 930
    for i, r in enumerate(rows):
        stroke = PAL[SCHEME_KIND[i]][0]
        c.line([(x, 640), (x + 30, 640)], stroke, 4)
        x = c.text(x + 38, 630, r["name"], 15, color=QUIET)[2] + 22


def _hot_panel(c: Canvas) -> None:
    data = golden(PATTERN, "hot_key_simulation.json")
    rows, det = data["results"], data["detection"]
    top = det["top"][0]
    zone(c, 20, 700, 890, 1236, "3. One hot key, four answers (hot_key_simulation.json)", "amber")
    _para(c, 40, 736, f"Same workload with 5% writes, no membership change. The hottest key alone is "
                      f"{top['share_pct']:.1f}% of all requests; a 64-counter top-k found it exactly.", 17, 830)
    c.text(40, 810, "busiest node over the mean (1.00 = perfect)", 18, bold=True)
    for i, r in enumerate(rows):
        yy = 848 + i * 83
        c.text(40, yy, r["name"], 17, bold=True)
        c.text(470, yy, f"p99 {r['p99_ms']:.0f} ms, {r['work_per_request']:.2f} work per request", 16, color=QUIET)
        w = 420 * (r["max_over_mean"] - 1) / (max(x["max_over_mean"] for x in rows) - 1)
        _bar(c, 40, yy + 28, w + 20, 30, HOT_KIND[i], f"{r['max_over_mean']:.2f}x")
    b = rows[1]
    _para(c, 40, 1176, f"Bounded load sends {b['displaced']:,} requests to another node, and every write deletes the "
                       f"copies they left there ({b['cache_misses']:,} cache misses).", 16, 830)


def _membership_panel(c: Canvas) -> None:
    live = golden(PATTERN, "membership_live.json")
    zp = golden(PATTERN, "zone_placement.json")
    zone(c, 910, 700, 1780, 1236, "4. Membership changes and failure domains", "teal")
    _para(c, 930, 736, f"{live['keys']:,} keys on 4 nodes, 2 copies each unless noted (membership_live.json); "
                       f"zones: 9 nodes in 3 zones, 3 copies of 10,000 keys (zone_placement.json).", 17, 830)
    j, early = live["join_with_streaming"], live["join_reads_before_streaming"]
    nochk, chk = live["stale_client_without_version_check"], live["stale_client_with_version_check"]
    leave, rf1, rf2 = live["graceful_leave_b"], live["crash_b_rf1"], live["crash_b_rf2"]
    dn, dz = zp["distinct_nodes"], zp["distinct_zones"]
    rows = [
        ("Join: stream data, then take reads", f"0 missing, {j['copies_streamed']} copies streamed", j["reads_missing"]),
        ("Join: take reads before the data", f"{early['reads_missing']} reads missing", early["reads_missing"]),
        ("Old-ring client, no version check", f"{nochk['lost_updates']} updates lost", nochk["lost_updates"]),
        ("Old-ring client, version check", f"0 lost, {chk['redirects']} redirect", chk["lost_updates"]),
        ("Graceful leave of b", f"0 missing, {leave['copies_streamed']} copies handed over",
         leave["reads_missing_after"]),
        ("Crash of b, 1 copy per key", f"{rf1['reads_missing_after_removal']} keys lost",
         rf1["reads_missing_after_removal"]),
        ("Crash of b, 2 copies per key", f"0 lost, {rf2['copies_streamed']} re-replicated",
         rf2["reads_missing_after_removal"]),
        ("Zone down, copies on distinct nodes", f"{dn['z1_outage_keys_lost']} keys lost", dn["z1_outage_keys_lost"]),
        ("Zone down, copies in distinct zones", "0 lost, all keep 2 copies", dz["z1_outage_keys_lost"]),
    ]
    for i, (label, result, bad) in enumerate(rows):
        yy = 808 + i * 47
        c.text(930, yy + 7, label, 16)
        stroke, fill = PAL["red" if bad else "green"]
        c.rect(1310, yy, 1760, yy + 36, 8, fill, stroke, 2)
        c.text(1325, yy + (36 - line_height(16)) / 2, result, 16, bold=bool(bad), color=stroke)


def scaling() -> Canvas:
    c = Canvas(1320, "Consistent hashing at scale: schemes, hot keys, live membership changes",
               "Numbers read from consistent-hashing/tests/regression/golden/: the virtual-clock load test, the "
               "hot-key comparison, membership and zone scenarios.")
    _schemes_panel(c)
    _timeline_panel(c)
    _hot_panel(c)
    _membership_panel(c)
    legend(c, [("gray", "ring / no mitigation"), ("green", "bounded load / safe outcome"), ("blue", "rendezvous"),
               ("red", "jump hash / data lost"), ("purple", "key salting"), ("teal", "read replicas")])
    return c


DIAGRAMS = {"scaling": scaling}

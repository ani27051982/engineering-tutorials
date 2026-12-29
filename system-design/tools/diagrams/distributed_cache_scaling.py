"""Third diagram of system-design/distributed-cache (Go): running it at scale.

Adds ``docs/scaling.png`` (and ``.svg``) to the distributed-cache lesson, next
to the architecture and algorithms images drawn by ``distributed-cache.py``.
Every number is read from distributed-cache/tests/regression/golden/*.json:
the virtual-clock load test (replication factor and mode, a crash and a
join), memory pressure on the slab store, the gossip failure detector and
the replication failover stories.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from render_diagrams import PAL, QUIET, Canvas, golden, legend, line_height, wrap, zone

PATTERN = "distributed-cache"

CONFIG_KIND = ["red", "blue", "purple", "green"]  # RF 1, RF 2 async, RF 2 sync, RF 2 async warm
AXIS = (156, 163, 175)


def _para(c: Canvas, x, y, s, size=17, width=830, step=24):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=QUIET)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=16):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _sim_panel(c: Canvas) -> None:
    data = golden(PATTERN, "load_test_simulation.json")
    rows, wl = data["results"], data["workload"]
    zone(c, 20, 140, 890, 700, "1. Load test: replication factor and mode (load_test_simulation.json)", "blue")
    _para(c, 40, 176, f"{wl['reads_per_s']:,} Zipf reads/s + {wl['updates_per_s']} updates/s for "
                      f"{wl['duration_s']} s over {wl['keys']:,} keys; {wl['crash_node']} crashes at "
                      f"{wl['crash_at_ms'] / 1000:.2f} s, {wl['join_node']} joins at {wl['join_at_ms'] // 1000} s. "
                      f"Database: {wl['db_capacity_qps']:,} queries/s at most. Virtual clock.", 17, 830)
    c.text(40, 256, "busiest database second", 18, bold=True)
    c.text(470, 256, "p99 latency, all requests", 18, bold=True)
    cap = wl["db_capacity_qps"]
    max_p99 = max(r["p99_ms"] for r in rows)
    for i, r in enumerate(rows):
        yy = 284 + i * 88
        c.text(40, yy, f"{r['name']}: {r['hit_ratio_pct']:.2f}% hits", 17, bold=True)
        kind = CONFIG_KIND[i]
        _bar(c, 40, yy + 28, 300 * r["db_peak_qps"] / cap, 28, kind, f"{r['db_peak_qps']:,} q/s")
        _bar(c, 470, yy + 28, 260 * r["p99_ms"] / max_p99, 28, kind, f"{r['p99_ms']:.0f} ms")
        c.text(40, yy + 62, f"errors {r['errors']:,}, stale reads {r['stale_reads']}", 15, color=QUIET)
    rf1, sync = rows[0], rows[2]
    _para(c, 40, 644,
          f"RF 1: the crashed node's keys all miss at once and the database refuses {rf1['errors']:,} requests. "
          f"RF 2: replicas serve them; async loses the queued updates ({rows[1]['stale_reads']} stale reads follow), "
          f"sync loses {sync['stale_reads']}.",
          16, 830)


def _timeline_panel(c: Canvas) -> None:
    data = golden(PATTERN, "load_test_simulation.json")
    rows, wl = data["results"], data["workload"]
    zone(c, 910, 140, 1780, 700, "2. Database queries per second over the run", "red")
    _para(c, 930, 176, "The cache's job is to keep this line low. The dashed line is what the database can serve; "
                       "above it requests are refused.", 17, 830)
    x0, x1, y0, y1 = 1000, 1750, 260, 600  # plot area: y0 is the top
    top = 1300
    sx = lambda s: x0 + (x1 - x0) * s / wl["duration_s"]  # noqa: E731
    sy = lambda q: y1 - (y1 - y0) * q / top  # noqa: E731
    c.line([(x0, y1), (x1, y1)], AXIS, 2)
    c.line([(x0, y0), (x0, y1)], AXIS, 2)
    for q in (0, 400, 800, 1200):
        c.text(x0 - 10, sy(q) - line_height(15) / 2, f"{q:,}", 15, color=QUIET, anchor="r")
    for s in range(0, wl["duration_s"] + 1, 10):
        c.line([(sx(s), y1), (sx(s), y1 + 6)], AXIS, 2)
        c.text_c(sx(s), y1 + 20, f"{s} s", 15, color=QUIET)
    c.line([(x0, sy(wl["db_capacity_qps"])), (x1, sy(wl["db_capacity_qps"]))], PAL["red"][0], 1.5, dash=True)
    for at, label in ((wl["crash_at_ms"] / 1000, f"{wl['crash_node']} crashes"),
                      (wl["join_at_ms"] / 1000, f"{wl['join_node']} joins")):
        c.line([(sx(at), y0), (sx(at), y1)], AXIS, 1.5, dash=True)
        c.text(sx(at) + 6, y0 - 26, label, 15, bold=True, color=QUIET)
    for i, r in enumerate(rows):
        pts = [(sx(s + 0.5), sy(q)) for s, q in enumerate(r["db_qps_by_second"])]
        c.line(pts, PAL[CONFIG_KIND[i]][0], 2.5)
    cold, warm = rows[1], rows[3]
    join = {p["name"]: p for p in cold["phases"]}["join"]
    wjoin = {p["name"]: p for p in warm["phases"]}["join"]
    _para(c, 930, 640, f"After the join: cold peak {join['db_peak_qps']} q/s, warm peak {wjoin['db_peak_qps']} q/s "
                       f"({warm['handed_off_on_join']:,} entries handed to the new node first).", 16, 830)


def _memory_panel(c: Canvas) -> None:
    data = golden(PATTERN, "memory_eviction.json")
    zone(c, 20, 720, 890, 1290, "3. Memory pressure on the slab store (memory_eviction.json)", "amber")
    _para(c, 40, 756, f"{data['reads']:,} Zipf reads over {data['keys']:,} keys of {data['value_bytes']} bytes "
                      f"(working set {data['working_set_bytes'] / 1e6:.2f} MB), {data['page_bytes'] // 1024} KiB "
                      "pages, size classes x1.25.", 17, 830)
    c.text(40, 818, "hit ratio by memory per node", 18, bold=True)
    for i, r in enumerate(data["hit_ratio_by_memory"]):
        yy = 852 + i * 44
        c.text(40, yy + 4, f"{r['max_bytes'] // (1 << 20)} MiB ({r['memory_vs_working']:.0f}%)", 16)
        _bar(c, 190, yy, 180 * r["hit_ratio_pct"] / 100, 28, "amber",
             f"{r['hit_ratio_pct']:.1f}%, {r['evictions']:,} evicted")
    frag = data["hit_ratio_by_memory"][0]["fragmentation_pct"]
    c.text(40, 1032, f"Chunk rounding wastes about {frag:.0f}% of memory.", 16, color=QUIET)
    c.text(600, 818, "sizes shift: 100 B -> 1 KB", 18, bold=True)
    for i, r in enumerate(data["calcification"]):
        yy = 852 + i * 70
        label = "with automove" if r["automove"] else "no automove"
        c.text(600, yy, label, 16, bold=True)
        _bar(c, 600, yy + 26, 110 * r["phase2_hit_ratio_pct"] / 100, 26, "green" if r["automove"] else "red",
             f"{r['phase2_hit_ratio_pct']:.1f}% hits, {r['phase2_refused_writes']:,} refused")
    c.text(600, 1000, "value size -> memory", 18, bold=True)
    y = 1034
    for r in data["big_values"]:
        if r["stored"]:
            s = f"{r['value_kib']} KiB -> {r['chunk_bytes'] / 1024:.0f} KiB ({r['waste_pct']}% waste)"
        else:
            s = f"{r['value_kib']} KiB -> refused ({r['error']})"
        c.text(600, y, s, 16, color=QUIET)
        y += 26
    _para(c, 40, 1164, "Without moving pages between classes, memory filled by small items cannot hold the new "
                       "size: every write is refused and nothing hits. Automove takes the page whose oldest item "
                       "is oldest.", 16, 830)


def _failure_panel(c: Canvas) -> None:
    fd = golden(PATTERN, "failure_detection.json")
    rf = golden(PATTERN, "replication_failover.json")
    zone(c, 910, 720, 1780, 1290, "4. Detecting failure, and what a failover can lose", "purple")
    _para(c, 930, 756, f"Gossip among {fd['members']} nodes every {fd['round_ms']} ms, fanout {fd['fanout']}, "
                       "dead = a majority of observers heard nothing for the timeout. False 'dead' rounds over "
                       "10 minutes of packet loss:", 17, 830)
    cols = [930, 1170, 1380, 1580]
    hy = 842
    for x, h in zip(cols, ["dead after", "detected in", "30% loss", "60% loss"]):
        c.text(x, hy, h, 17, bold=True)
    for i, r in enumerate(fd["rows"]):
        yy = hy + 34 + i * 32
        bad = r["loss_30_pct_false_dead_rounds"] + r["loss_60_pct_false_dead_rounds"] > 0
        kind = "red" if bad else "green"
        c.text(cols[0], yy, f"{r['dead_after_ms'] / 1000:g} s", 16)
        c.text(cols[1], yy, f"{r['mean_detection_ms']:,} ms", 16)
        c.text(cols[2], yy, f"{r['loss_30_pct_false_dead_rounds']:,}", 16, color=PAL[kind][0], bold=bad)
        c.text(cols[3], yy, f"{r['loss_60_pct_false_dead_rounds']:,}", 16, color=PAL[kind][0], bold=bad)
    y = 1000
    c.text(930, y, "Primary crashes with an update not yet replicated", 18, bold=True)
    for i, r in enumerate(rf["primary_crash"]):
        yy = y + 34 + i * 30
        if r["stale_read"]:
            s = (f"{r['mode']}: the promoted replica answers version {r['version_read']}, "
                 f"the database has {r['database_version']} (stale read)")
            kind = "red"
        else:
            s = (f"{r['mode']}: the replica already had the invalidation, so the read is a "
                 f"{r['read_after_failover']} and refills version {r['database_version']}")
            kind = "green"
        c.text(930, yy, s, 16, color=PAL[kind][0])
    y = 1110
    c.text(930, y, "Old primary cut off but still running", 18, bold=True)
    for i, r in enumerate(rf["partition"]):
        yy = y + 34 + i * 30
        if r["fencing"]:
            s = (f"epoch + lease fencing: refused the write, client retried {r['stale_client_retries']} time "
                 "on the new primary")
            kind = "green"
        else:
            s = "no fencing: two primaries; the old one's flush overwrote the new primary's write"
            kind = "red"
        c.text(930, yy, s, 16, color=PAL[kind][0])
    _para(c, 930, 1210, "The 1.5 s lease normally ends before the 2 s dead timeout; if it still runs, the coordinator "
                        "waits. So the old primary stops accepting writes before anyone is promoted.", 16, 830)


def scaling() -> Canvas:
    c = Canvas(1380, "Distributed cache at scale: replication, memory, failure detection",
               "Numbers read from distributed-cache/tests/regression/golden/: the virtual-clock load test, slab "
               "memory pressure, gossip detection and failover.")
    _sim_panel(c)
    _timeline_panel(c)
    _memory_panel(c)
    _failure_panel(c)
    legend(c, [("red", "RF 1 / no fencing / refused"), ("blue", "RF 2 async"), ("purple", "RF 2 sync"),
               ("green", "RF 2 async, warm join / fenced"), ("amber", "memory")])
    return c


DIAGRAMS = {"scaling": scaling}

"""Diagrams of system-design/databases/replication-read-replicas (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
databases/replication-read-replicas/tests/regression/golden/*.json, so the
images show what the lesson code produced: commit latency and durability
per commit mode, the read anomalies and the routing policies that prevent
them, a partitioned primary with and without fencing, catch-up from WAL or
a snapshot, cascading replicas, and the virtual-clock simulations (write
latency, read scaling, stale reads per policy, failover, sharding).

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "databases/replication-read-replicas"

MODE_KIND = {"async": "amber", "semisync": "blue", "quorum": "green"}


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _n(v):
    return f"{v:,.0f}"


def _mb(b):
    return f"{b / 1e6:.2f} MB"


def _cap(s):
    return s[:1].upper() + s[1:]


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    teal, amber = PAL["teal"][0], PAL["amber"][0]
    c = Canvas(1262, "Replication and read replicas: one primary, WAL shipping, a lag-aware router, failover",
               "databases/replication-read-replicas/ (Go, standard library). Simulated network and disks; the same "
               "code runs on a virtual clock (tests) or the wall clock (HTTP).")
    cl = box(c, 20, 140, 260, 274, "Clients", ["PUT /kv/{key}?mode=", "GET ?consistency=", "X-Session-LSN token"],
             "gray", title_size=20, line_size=17)
    hd = box(c, 350, 140, 930, 274, "HTTP service (service.go)",
             ["request id and a JSON log line for /kv, /replicas and /admin", "GET /metrics, GET /replicas, POST /admin/*"], "blue",
             title_size=20, line_size=17)
    rt = box(c, 470, 324, 930, 486, "Router (router.go)",
             ["strong: primary only", "session: replica applied >= the session's LSN",
              "any: lag-aware, skip replicas behind > 1 s", "else fall back to the primary"],
             "blue", title_size=20, line_size=17)

    zone(c, 1060, 140, 1780, 770, "Replicas: one per zone of us-east-1", "teal")
    for i, z in enumerate(("us-east-1a", "us-east-1b", "us-east-1c")):
        y0 = 185 + i * 160
        box(c, 1085, y0, 1755, y0 + 140, f"replica-{i + 1}",
            [z, "own WAL (fsync 0.2 ms, then ack), own engine (apply in order)",
             "serves reads; lag in bytes and in seconds"], "teal", title_size=19, line_size=17)
    _para(c, 1085, 672, "A replica refuses WAL from an older epoch, rewinds a forked tail with before images, and "
                        "catches up from WAL or, when the WAL is gone, from a snapshot plus WAL.", 670, 17, step=26)

    zone(c, 20, 540, 930, 900, "us-east-1a", "amber")
    pr = box(c, 45, 585, 560, 875, "Primary (cluster.go, wal.go)",
             ["append record: LSN = byte offset, epoch, before image", "group commit: one fsync (0.5 ms)",
              "for every waiting write", "async: ack now; semisync: 1 replica ack;", "quorum: (n+1)/2 replica acks",
              "past its lease: takes and acknowledges nothing"],
             "amber", title_size=20, line_size=17)
    eng = box(c, 660, 645, 905, 745, "Engine (in memory)", ["key -> value, LSN, epoch", "serves the reads"], "gray",
              title_size=18, line_size=16)
    wal = box(c, 660, 770, 905, 875, "WAL", ["4 MB kept per node,", "or a slot per replica"], "gray",
              title_size=18, line_size=16)
    zone(c, 1060, 810, 1715, 970, "eu-west-1, 35 ms one way (only in example 5)", "gray")
    eu1 = box(c, 1085, 855, 1345, 950, "eu-1 (relay)", ["streams from primary,", "re-ships to eu-2, eu-3"], "teal",
              title_size=18, line_size=16)
    eu2 = box(c, 1440, 855, 1690, 950, "eu-2, eu-3", ["stream from eu-1: one", "copy crosses the ocean"], "teal",
              title_size=18, line_size=16)
    co = box(c, 20, 1035, 1780, 1145, "Coordinator (failover.go)",
             ["lease 2 s, renewed by the primary every 667 ms; the primary stops writing 200 ms early",
              "lease lost: if enough members answer, promote the one with the newest epoch, then the most WAL; epoch + 1"],
             "purple", title_size=20, line_size=17)

    c.arrow([(cl.x1, 207), (hd.x0, 207)])
    c.text_c(305, 189, "HTTP", 17, color=QUIET)
    c.arrow([(700, hd.y1), (700, rt.y0)])
    c.text(714, 286, "GET", 17, color=QUIET)
    c.arrow([(400, hd.y1), (400, pr.y0)])
    c.text(388, 380, "PUT: writes", 17, color=QUIET, anchor="r")
    c.arrow([(520, rt.y1), (520, pr.y0)])
    c.text(534, 501, "reads (strong, fallback)", 17, color=QUIET)
    c.arrow([(rt.x1, 395), (1060, 395)])
    c.text_c(993, 377, "reads", 17, color=QUIET)
    c.arrow([(1060, 612), (pr.x1, 612)], color=teal, dash=True)
    c.text_c(995, 594, "acks", 17, color=QUIET)
    c.arrow([(pr.x1, 695), (eng.x0, 695)])
    c.text_c(608, 677, "apply", 17, color=QUIET)
    c.arrow([(pr.x1, 825), (wal.x0, 825)])
    c.text_c(608, 807, "append", 17, color=QUIET)
    c.arrow([(eng.x1, 695), (1060, 695)], color=amber, dash=True)
    c.text_c(995, 677, "snapshot", 17, color=QUIET)
    c.arrow([(wal.x1, 785), (1010, 785), (1010, 750), (1060, 750)], color=amber)
    c.text_c(970, 767, "WAL", 17, color=QUIET)
    c.arrow([(wal.x1, 850), (1010, 850), (1010, 905), (eu1.x0, 905)], color=amber)
    c.text_c(970, 832, "WAL", 17, color=QUIET)
    c.arrow([(eu1.x1, 905), (eu2.x0, 905)], color=amber)
    c.text_c(1390, 887, "WAL", 17, color=QUIET)
    c.arrow([(300, co.y0), (300, pr.y1)], color=PAL["purple"][0], dash=True, both=True)
    c.text(314, 955, "lease: renew, grant or refuse", 17, color=QUIET)
    c.arrow([(1748, co.y0), (1748, 770)], color=PAL["purple"][0], dash=True)
    c.text(1734, 992, "promote, epoch + 1", 17, color=QUIET, anchor="r")
    legend(c, [("amber", "primary"), ("teal", "replica"), ("purple", "coordinator"), ("blue", "request path"),
               ("gray", "client, storage, region"), ("arrow", "request, read or write"), ("arrow-amber", "WAL stream"),
               ("dash-amber", "snapshot, when the WAL is gone"), ("dash-teal", "flush ack"),
               ("dash-purple", "lease, promotion")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _commit_panel(c: Canvas) -> None:
    d = _g("commit_modes")
    zone(c, 20, 140, 890, 570, "1. Commit modes (commit_modes.json)", "blue")
    y = _para(c, 40, 176, _cap(d["setup"]) + ".", 830, 15, step=21)
    y += 12
    mx = max(m["commit_latency_ms"] for m in d["modes"])
    for m in d["modes"]:
        kind = MODE_KIND[m["mode"]]
        c.text(40, y + 2, m["mode"], 16, bold=True)
        surv = "survives the crash" if m["survives_primary_crash_at_ack"] else "LOST in the failover"
        _bar(c, 150, y, 300 * m["commit_latency_ms"] / mx, 24, kind,
             f"{m['commit_latency_ms']:g} ms, {m['acks']} ack(s): {surv}", 15)
        y += 40
    y += 6
    c.text(40, y, "Semisync, one write (time, node, event):", 15, bold=True)
    y += 26
    for line in d["semisync_trace"][:6]:
        parts = line.split()
        t, node, rest = parts[0], parts[2], " ".join(parts[3:])
        s = f"{float(t):.2f} ms  {node}: {rest}"
        lines = wrap(s, 13, 830)
        for i, ln in enumerate(lines):
            c.text(40 + (24 if i else 0), y, ln, 13, color=QUIET)
            y += 18
    y += 8
    q = ", ".join(f"{r['replicas']} -> {r['acks_needed']}" for r in d["quorum_sizes"])
    _para(c, 40, y, f"Quorum acks needed by replicas: {q}.", 830, 14, step=19)


def _anomaly_panel(c: Canvas) -> None:
    d = _g("read_anomalies")
    zone(c, 910, 140, 1780, 570, "2. Read anomalies and routing (read_anomalies.json)", "teal")
    y = _para(c, 930, 176, _cap(d["setup"]) + ".", 830, 15, step=21)
    for part, title in (("read_your_writes", "Alice reads her own write"), ("monotonic_reads", "Bob reads 4 times")):
        y += 10
        c.text(930, y, title, 15, bold=True)
        y += 26
        for pt in d[part]:
            c.text(930, y + 5, pt["policy"], 14)
            x = 1040
            newest = 0
            for r in pt["reads"]:
                old = r["value"].endswith("v0") and part == "read_your_writes"
                back = r["value"].endswith("v0") and newest == 1
                newest = max(newest, 0 if r["value"].endswith("v0") else 1)
                kind = "red" if (old or back) else ("green" if r["value"].endswith("v1") else "gray")
                b = chip(c, x, y, f"{r['value'][-2:]} {r['node'].replace('replica-', 'r')}", kind, size=13, h=26, pad=6)
                x = b.x1 + 6
            an = pt["anomaly"]
            color = PAL["red"][0] if an != "none" else PAL["green"][0]
            lines = wrap(an if an != "none" else "no anomaly", 13, 1770 - x - 10)
            for i, ln in enumerate(lines[:2]):
                c.text(x + 6, y + 5 + 15 * i - (7 if len(lines) > 1 else 0), ln, 12, color=color)
            y += 34
    _para(c, 930, y + 8, "Pinned keeps Bob on one replica (monotonic, still stale). The LSN floor and the session "
                         "token never go below what the client saw or wrote.", 830, 14, step=19)


def _partition_panel(c: Canvas) -> None:
    d = _g("partitioned_primary")
    zone(c, 20, 590, 890, 1040, "3. A partitioned primary (partitioned_primary.json)", "red")
    y = _para(c, 40, 626, _cap(d["setup"]) + ".", 830, 14, step=19)
    y += 10
    heads = [(40, "mode"), (150, "fencing"), (250, "acked"), (340, "lost"), (420, "split brain"),
             (550, "refused"), (650, "timed out")]
    for x, h in heads:
        c.text(x, y, h, 14, bold=True)
    y += 24
    for r in d["rows"]:
        bad = r["acked_by_old_after_new_elected"] > 0
        lost = r["acked_writes_lost"] > 0
        vals = [r["mode"], "on" if r["fencing"] else "off", str(r["acked_by_old_primary"]), str(r["acked_writes_lost"]),
                str(r["acked_by_old_after_new_elected"]), str(r["refused_by_old_primary"]),
                str(r["timed_out_on_old_primary"])]
        for i, ((x, _), v) in enumerate(zip(heads, vals)):
            color = QUIET
            if (i == 3 and lost) or (i == 4 and bad):
                color = PAL["red"][0]
            elif i in (3, 4):
                color = PAL["green"][0]
            c.text(x, y, v, 14, color=color, mono=i >= 2)
        y += 22
    y += 8
    c.text(40, y, "Async with fencing (time, node, event):", 14, bold=True)
    y += 22
    for line in d["trace_async"]:
        parts = line.split()
        s = f"{float(parts[0]):.0f} ms  {parts[2]}: {' '.join(parts[3:])}"
        for i, ln in enumerate(wrap(s, 13, 830)):
            c.text(40 + (24 if i else 0), y, ln, 13, color=QUIET)
            y += 17


def _catchup_panel(c: Canvas) -> None:
    d = _g("catch_up")
    r = _g("cascading_regions")
    zone(c, 910, 590, 1780, 1040, "4. Catch-up and cascading (catch_up.json, cascading_regions.json)", "amber")
    y = _para(c, 930, 626, "A replica comes back after an outage; the primary keeps 4 MB of WAL (about 4 s). "
                           "Past that, it ships a snapshot first.", 830, 14, step=19)
    y += 8
    rows = d["rows"]
    mx = max(x["wal_bytes_streamed"] + x["snapshot_bytes"] for x in rows)
    for x in rows:
        c.text(930, y, f"{x['case']}: {x['method']}, caught up in {x['caught_up_after_ms']:g} ms", 14, bold=True)
        y += 22
        ws = 330 * x["wal_bytes_streamed"] / mx
        ss = 330 * x["snapshot_bytes"] / mx
        if ss:
            stroke, fill = PAL["red"]
            c.rect(930, y, 930 + ss, y + 20, 5, fill, stroke, 2)
        _bar(c, 930 + ss, y, ws, 20, "amber",
             (f"snapshot {_mb(x['snapshot_bytes'])} + " if ss else "") + f"WAL {_mb(x['wal_bytes_streamed'])}; "
             f"primary kept {_mb(x['primary_wal_kept_bytes_at_restart'])}", 13)
        y += 32
    y += 10
    c.text(930, y, "5 replicas, 3 of them in eu-west-1: bytes across the ocean", 14, bold=True)
    y += 24
    mxb = max(x["cross_region_bytes"] for x in r["rows"])
    for x in r["rows"]:
        c.text(930, y, x["topology"], 13)
        y += 20
        _bar(c, 930, y, 330 * x["cross_region_bytes"] / mxb, 20, "teal",
             f"{_mb(x['cross_region_bytes'])} cross-region, primary sent {_mb(x['primary_egress_bytes'])}, "
             f"eu-3 p99 lag {x['p99_lag_ms']['eu-3']:g} ms", 13)
        y += 30
    y += 4
    q = r["quorum"]
    _para(c, 930, y, f"Quorum commit p50: {q[0]['commit_p50_ms']:g} ms with voters in one region, "
                     f"{q[1]['commit_p50_ms']:g} ms when one ack must cross the ocean.", 830, 14, step=19)


def algorithms() -> Canvas:
    c = Canvas(1130, "Replication: commit modes, read routing, fencing a partitioned primary, catch-up",
               "Every number is read from databases/replication-read-replicas/tests/regression/golden/ (virtual "
               "clock, fixed seeds).")
    _commit_panel(c)
    _anomaly_panel(c)
    _partition_panel(c)
    _catchup_panel(c)
    legend(c, [("amber", "async / WAL"), ("blue", "semisync"), ("green", "quorum / current value"),
               ("red", "stale, lost, snapshot"), ("teal", "replica / cross-region"), ("gray", "old value, no anomaly for Bob")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _latency_panel(c: Canvas) -> None:
    d = _g("write_latency_simulation")
    w = d["workload"]
    zone(c, 20, 140, 890, 580, "1. Write latency by commit mode (write_latency_simulation.json)", "blue")
    _para(c, 40, 176, f"{_n(w['ops_per_s'])} ops/s, {w['write_fraction'] * 100:.0f}% writes, {_n(w['keys'])} keys, "
                      f"replicas over 3 zones. Bars: p50, line: p99.", 830, 15)
    rows = d["results"]
    mx = max(r["write_p99_ms"] for r in rows)
    y = 216
    for r in rows:
        kind = MODE_KIND[r["mode"]]
        c.text(40, y + 2, r["name"], 14)
        x0 = 250
        stroke, fill = PAL[kind]
        w50 = 380 * r["write_p50_ms"] / mx
        w99 = 380 * r["write_p99_ms"] / mx
        c.rect(x0, y, x0 + w50, y + 20, 5, fill, stroke, 2)
        c.line([(x0 + w50, y + 10), (x0 + w99, y + 10)], stroke, 2)
        c.line([(x0 + w99, y + 3), (x0 + w99, y + 17)], stroke, 2)
        c.text(x0 + 390, y + 2, f"p50 {r['write_p50_ms']:g}, p99 {r['write_p99_ms']:g} ms", 14, color=QUIET)
        y += 31
    _para(c, 40, y + 8, "One replica ack (semisync) costs about one round trip plus a replica fsync; a quorum of "
                        "3 or 7 waits for the second or fourth fastest.", 830, 14, step=19)


def _reads_panel(c: Canvas) -> None:
    d = _g("read_scaling_simulation")
    w, cap = d["workload"], d["capacity"]
    zone(c, 910, 140, 1780, 580, "2. Read throughput by replica count (read_scaling_simulation.json)", "teal")
    _para(c, 930, 176, f"{_n(w['ops_per_s'])} ops/s, {w['write_fraction'] * 100:.0f}% writes; each node has "
                       f"{cap['workers']} workers at 2 ms a read (8,000 reads/s); excess reads are shed.", 830, 15)
    rows = d["results"]
    mx = max(r["reads_per_s"] for r in rows)
    y = 220
    for r in rows:
        c.text(930, y, r["name"], 15, bold=True)
        y += 24
        kind = "red" if r["reads_shed"] else "green"
        _bar(c, 930, y, 420 * r["reads_per_s"] / mx, 24, kind,
             f"{_n(r['reads_per_s'])} reads/s, {_n(r['reads_shed'])} shed, read p99 {r['read_p99_ms']:g} ms", 14)
        y += 36
        c.text(950, y - 6, f"{_n(r['writes_per_s'])} writes/s, {_n(r['write_errors'])} dropped, write p99 {r['write_p99_ms']:g} ms",
               13, color=PAL["red"][0] if r["write_errors"] else QUIET)
        y += 22
    _para(c, 930, y + 4, "Reads on the primary crowd out its writes too (4 of 5 are dropped); one replica takes the reads off it.", 830, 14,
          step=19)


def _routing_panel(c: Canvas) -> None:
    d = _g("routing_simulation")
    zone(c, 20, 600, 890, 1050, "3. Stale reads by routing policy (routing_simulation.json)", "amber")
    _para(c, 40, 636, _cap(d["replicas"]) + ". 100 sessions re-read their own writes.", 830, 15)
    rows = d["results"]
    heads = [(40, "policy"), (240, "stale vs primary"), (560, "RYW"), (640, "mono"), (730, "fallback")]
    y = 700
    for x, h in heads:
        c.text(x, y, h, 14, bold=True)
    y += 26
    mx = max(r["stale_reads"] for r in rows)
    for r in rows:
        c.text(40, y + 2, r["name"], 14)
        pct = 100 * r["stale_reads"] / max(r["reads_served"], 1)
        _bar(c, 240, y, 200 * r["stale_reads"] / mx, 20, "amber" if r["stale_reads"] else "green", f"{pct:.1f}%", 13)
        for x, k in ((560, "read_your_writes_violations"), (640, "monotonic_violations"), (730, "primary_fallbacks")):
            v = r[k]
            color = PAL["red"][0] if (v and k != "primary_fallbacks") else QUIET
            c.text(x, y + 2, _n(v), 14, mono=True, color=color)
        y += 32
    _para(c, 40, y + 8, "RYW: a session read older than its own write. mono: older than a value it read before. "
                        "Only the session token and the LSN floor reach 0 RYW without sending every read to the "
                        "primary.", 830, 14, step=19)


def _failover_panel(c: Canvas) -> None:
    d = _g("failover_simulation")
    zone(c, 910, 600, 1780, 1050, "4. Primary crash (failover_simulation.json)", "red")
    w = d["workload"]
    _para(c, 930, 636, f"{_n(w['ops_per_s'])} ops/s, {w['write_fraction'] * 100:.0f}% writes; {d['crash']}.", 830,
          15)
    rows = d["results"]
    mx = max(r["failover_ms"] for r in rows)
    y = 676
    for r in rows:
        lost = r.get("acked_writes_lost", 0)
        c.text(930, y, r["name"], 14, bold=True)
        c.text(1770, y, f"{_n(lost)} acked writes lost", 14, anchor="r",
               color=PAL["red"][0] if lost else PAL["green"][0])
        y += 22
        stroke, fill = PAL["purple"]
        we = 420 * r["elected_after_ms"] / mx
        c.rect(930, y, 930 + we, y + 20, 5, fill, stroke, 2)
        _bar(c, 930 + we, y, 420 * (r["failover_ms"] - r["elected_after_ms"]) / mx, 20, "green",
             f"elected {r['elected_after_ms']:g} ms, first write {r['failover_ms']:g} ms", 13)
        y += 34
    _para(c, 930, y + 4, "Purple: waiting for the lease to run out. Green: promotion. Replicas in another region "
                         "are behind at the crash: async loses what they had not received.", 830, 14, step=19)


def _shard_panel(c: Canvas) -> None:
    d = _g("partitioning")
    zone(c, 20, 1070, 1780, 1320, "5. Past one primary's writes: shards of replication groups (partitioning.json)",
         "purple")
    _para(c, 40, 1106, _cap(d["setup"]) + ".", 1720, 15)
    y = 1146
    mx = max(s["write_share_pct"] for s in d["shards"])
    for s in d["shards"]:
        hot = " (hot key)" if s["shard"] == d["hot_key_shard"] else ""
        c.text(40, y, s["shard"], 14)
        _bar(c, 130, y - 2, 300 * s["write_share_pct"] / mx, 20, "red" if hot else "purple",
             f"{s['write_share_pct']:g}% of writes, {_n(s['keys'])} keys{hot}", 13)
        y += 28
    x = 920
    c.text(x, 1146, f"Hot key {d['hot_key']}: {d['hot_key_share_pct']:g}% of all traffic, on one shard.", 15)
    c.text(x, 1176, f"Adding shard-4 moved {_n(d['add_shard_moved_keys'])} keys ({d['add_shard_moved_pct']:g}%), "
                    f"{_n(d['add_shard_bytes_copied'])} bytes copied", 15)
    c.text(x, 1206, f"hash mod N would move {d['mod_n_would_move_pct']:g}%.", 15)
    _bar(c, x, 1240, 6 * d["add_shard_moved_pct"], 20, "purple", f"ring: {d['add_shard_moved_pct']:g}%", 13)
    _bar(c, x, 1270, 6 * d["mod_n_would_move_pct"], 20, "red", f"mod N: {d['mod_n_would_move_pct']:g}%", 13)


def scaling() -> Canvas:
    c = Canvas(1410, "Replication at scale: commit latency, read scaling, stale reads, failover, sharding",
               "Virtual-clock simulations that drive the real cluster, router and failover code; numbers read from "
               "databases/replication-read-replicas/tests/regression/golden/.")
    _latency_panel(c)
    _reads_panel(c)
    _routing_panel(c)
    _failover_panel(c)
    _shard_panel(c)
    legend(c, [("amber", "async / stale"), ("blue", "semisync"), ("green", "quorum / fine"),
               ("red", "shed, lost, hot"), ("purple", "lease wait / shards"), ("teal", "replicas")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

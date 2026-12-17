"""Extra diagram for system-design/distributed-kv-store (Rust): running it at scale.

scaling: one node's LSM storage engine (WAL, memtable, SSTables with a sparse
index and a Bloom filter, compaction) with the crash-recovery results
(storage_engine.json); write, read and space amplification of size-tiered,
size-tiered without Bloom filters and leveled compaction (load_test.json);
phi accrual against fixed timeouts on one heartbeat trace
(failure_detector.json); the stale-read grid of per-request consistency
levels (consistency.json); the load-test results for four R/W settings with a
node crashing (load_test.json); and rebalancing plus hot keys
(rebalance.json). Every number is read from the golden files.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import INK, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, zone

PATTERN = "distributed-kv-store"


def _engine(c: Canvas) -> None:
    se = golden(PATTERN, "storage_engine.json")["crash_recovery"]
    zone(c, 20, 140, 880, 590, "One node's storage engine (engine.rs, storage_engine.json)", "blue")
    put = box(c, 45, 200, 205, 280, "put / delete", ["key, versions"], "gray", title_size=19, line_size=16)
    wal = box(c, 250, 190, 500, 290, "WAL", ["len | CRC-32 | record", "fsync per write or group"], "amber",
              title_size=20, line_size=15)
    mem = box(c, 545, 190, 855, 290, "Memtable", ["sorted, in memory", "flush when full"], "blue", title_size=20,
              line_size=15)
    c.arrow([(put.x1, put.cy), (wal.x0, wal.cy)], "1")
    c.arrow([(wal.x1, wal.cy), (mem.x0, mem.cy)], "2")
    tables = box(c, 545, 340, 855, 450, "SSTables", ["immutable, sorted", "sparse index + Bloom filter"], "green",
                 title_size=20, line_size=15)
    c.arrow([(mem.cx, mem.y1), (tables.cx, tables.y0)], "flush", at=(mem.cx + 46, 315))
    comp = box(c, 250, 340, 500, 450, "Compaction", ["newest entry per key wins", "tombstones after gc grace"],
               "purple", title_size=20, line_size=15)
    c.arrow([(tables.x0, 375), (comp.x1, 375)])
    c.arrow([(comp.x1, 415), (tables.x0, 415)])
    get = box(c, 45, 340, 205, 450, "get", ["memtable, then", "tables newest", "first"], "gray", title_size=19,
              line_size=15)
    c.arrow([(get.x1, 470), (700, 470), (700, tables.y1)], dash=True)
    fs, gc, torn, flip = (se["fsync_every_write"], se["group_commit"], se["torn_last_record"],
                          se["flipped_bit_in_last_record"])
    c.text(45, 492, "Crash recovery replays the WAL and stops at the first bad record:", 16, bold=True)
    rows = [
        (f"fsync every write: {fs['replayed']} of {fs['writes']} replayed, nothing lost", "green"),
        (f"group commit of {gc['wal_sync_every']}: {gc['acknowledged_but_lost']} acknowledged write lost", "amber"),
        (f"torn last record: {torn['dropped_bytes']} bytes cut, {torn['replayed']} replayed", "red"),
        (f"flipped bit: CRC mismatch, {flip['dropped_bytes']} bytes cut, {flip['replayed']} replayed", "red"),
    ]
    for i, (s, kind) in enumerate(rows):
        x, y = 45 + (i % 2) * 420, 522 + (i // 2) * 30
        c.circle(x + 7, y + 10, 6, PAL[kind][1], PAL[kind][0], 2)
        c.text(x + 20, y, s, 14)


def _compaction(c: Canvas) -> None:
    st = golden(PATTERN, "load_test.json")["storage"]
    zone(c, 900, 140, 1780, 590, "Compaction styles: 20,000 writes, 10% deletes (load_test.json)", "purple")
    c.text(925, 180, "write amp = disk bytes / user bytes (WAL included); read amp = blocks per get;", 15,
           color=QUIET)
    c.text(925, 202, "space amp = table bytes / live bytes. Shorter is better.", 15, color=QUIET)
    kinds = ["amber", "red", "teal"]
    names = ["size-tiered", "size-tiered, no Bloom", "leveled"]
    metrics = [("write amp", "write_amp_x100"), ("read amp", "read_amp_x100"), ("space amp", "space_amp_x100")]
    x0, scale = 1060, 160  # px per 1.0x
    for g, (label, field) in enumerate(metrics):
        y = 240 + g * 108
        c.text(925, y + 30, label, 17, bold=True)
        for i, r in enumerate(st):
            v = r[field] / 100
            yy = y + i * 32
            stroke, fill = PAL[kinds[i]]
            c.rect(x0, yy, x0 + max(v * scale, 4), yy + 24, 5, fill, stroke, 2)
            c.text(x0 + max(v * scale, 4) + 10, yy + 2, f"{v:.2f}x  {names[i]}", 15, color=QUIET)
    lv, s0 = st[2], st[0]
    c.text(925, 560, f"Tombstones purged: size-tiered {s0['tombstones_purged']}, no Bloom "
                     f"{st[1]['tombstones_purged']}, leveled {lv['tombstones_purged']}; leveled tables "
                     f"per level {lv['tables_per_level']}.", 14, color=QUIET)


def _detector(c: Canvas) -> None:
    fd = golden(PATTERN, "failure_detector.json")
    tr = fd["trace"]
    zone(c, 20, 610, 1050, 960, "Failure detection on one heartbeat trace (failure_detector.json)", "teal")
    x0, x1, y0, y1 = 80, 640, 680, 860
    span, top = tr["end_ms"], 12.0
    X = lambda ms: x0 + (x1 - x0) * ms / span  # noqa: E731
    Y = lambda phi: y1 - (y1 - y0) * min(phi, top) / top  # noqa: E731
    for (a, b), kind, label in [(tr["pause_ms"], "amber", "pause"), (tr["congested_ms"], "gray", "congested")]:
        stroke, fill = PAL[kind]
        c.rect(X(a), y0, X(b), y1, 0, fill)
        c.text_c((X(a) + X(b)) / 2, y0 + 14, label, 14, color=QUIET)
    c.line([(x0, y1), (x1, y1)], QUIET, 2)
    c.line([(x0, y0), (x0, y1)], QUIET, 2)
    for v in (0, 4, 8, 12):
        c.text(x0 - 10, Y(v) - 9, str(v), 14, color=QUIET, anchor="r")
    c.text(x0 - 10, y0 - 34, "phi", 15, bold=True, anchor="r")
    for th, kind in ((8, "red"), (5, "amber")):
        c.line([(x0, Y(th)), (x1, Y(th))], PAL[kind][0], 2, dash=True)
        c.text(x1 + 8, Y(th) - 10, f"phi {th}", 14, color=PAL[kind][0])
    pts = [(X(t), Y(p)) for t, p in fd["phi_timeline"]]
    c.line(pts, PAL["blue"][0], 3)
    crash = tr["crash_ms"]
    c.line([(X(crash), y0), (X(crash), y1)], PAL["red"][0], 2.5)
    c.text(X(crash) + 8, y0 - 4, f"crash at {crash // 1000} s", 14, color=PAL["red"][0])
    for s in range(0, span + 1, 2000):
        c.text_c(X(s), y1 + 14, f"{s // 1000} s", 14, color=QUIET)
    c.text(80, 900, f"Heartbeat every {tr['heartbeat_ms']} ms; phi 8 needs about "
                    f"{fd['phi_8_silence_to_suspect_ms']:,.0f} ms of silence at that rate.", 14, color=QUIET)
    c.text(705, 668, "detector", 15, bold=True)
    c.text(860, 668, "false", 15, bold=True)
    c.text(935, 668, "detects", 15, bold=True)
    for i, r in enumerate(fd["detectors"]):
        y = 702 + i * 36
        c.text(705, y, r["detector"], 15)
        bad = r["false_suspicions"] > 0
        c.text(875, y, str(r["false_suspicions"]), 15, mono=True, color=PAL["red"][0] if bad else QUIET)
        c.text(935, y, f"{r['detection_ms']:,} ms", 15, mono=True)
    ro = fd["routing"]
    c.text(705, 860, f"Until c is suspected: {ro['writes_before_suspicion']['copies_lost']} copies lost;", 14,
           color=PAL["red"][0])
    c.text(705, 884, f"after: {ro['writes_after_suspicion']['copies_hinted']} hinted, then handed off;", 14,
           color=PAL["green"][0])
    c.text(705, 908, f"anti-entropy repairs the {ro['anti_entropy_repaired']} lost.", 14, color=PAL["green"][0])


def _consistency(c: Canvas) -> None:
    cs = golden(PATTERN, "consistency.json")
    zone(c, 1070, 610, 1780, 960, "Consistency per request (consistency.json)", "red")
    c.text(1095, 650, "Write acknowledged by W replicas, the rest still in flight;", 15, color=QUIET)
    c.text(1095, 672, "the read asks R others first. Stale when R + W <= N = 3.", 15, color=QUIET)
    levels = ["one", "quorum", "all"]
    gx, gy, cw, ch = 1300, 740, 115, 44
    c.text_c(gx + 1.5 * cw, gy - 34, "read level (R)", 15, bold=True)
    for j, lv in enumerate(levels):
        c.text_c(gx + j * cw + cw / 2, gy - 12, lv.upper(), 14)
    c.text(1095, gy + 1.5 * ch - 30, "write", 15, bold=True)
    c.text(1095, gy + 1.5 * ch - 8, "level (W)", 15, bold=True)
    cells = {(g["write"], g["read"]): g for g in cs["stale_read_grid"]}
    for i, w in enumerate(levels):
        c.text(gx - 12, gy + i * ch + 12, w.upper(), 14, anchor="r")
        for j, r in enumerate(levels):
            g = cells[(w, r)]
            kind = "red" if g["stale"] else "green"
            stroke, fill = PAL[kind]
            x, y = gx + j * cw, gy + i * ch
            c.rect(x + 3, y + 3, x + cw - 3, y + ch - 3, 6, fill, stroke, 2)
            c.text_c(x + cw / 2, y + ch / 2, "stale" if g["stale"] else "fresh", 15, bold=g["stale"])
    down = cs["one_replica_down"]
    fails = [r["level"].upper() for r in down["results"] if not r["read"]["ok"]]
    c.text(1095, 890, f"One replica ({down['down']}) down: reads at {', '.join(fails)} fail; ONE and QUORUM", 14,
           color=QUIET)
    c.text(1095, 914, "still answer. Writes at ALL succeed only by counting a hint (sloppy quorum).", 14,
           color=QUIET)


def _loadtest(c: Canvas) -> None:
    lt = golden(PATTERN, "load_test.json")
    w = lt["workload"]
    o = w["outage"]
    zone(c, 20, 980, 1050, 1300, "make load-test: node c crashes, four R/W settings (load_test.json)", "purple")
    c.text(45, 1020, f"{w['ops_per_s']:,} requests/s for {w['duration_ms'] // 1000} s, {w['read_pct']}% reads, "
                     f"{w['keys']:,} Zipf keys; {o['node']} down {o['crash_ms'] // 1000} s to "
                     f"{o['recover_ms'] // 1000} s; p99 on a log scale", 14, color=QUIET)
    heads = [(45, "R / W"), (240, "ok/s"), (320, "errors"), (420, "stale reads"), (560, "read p99"),
             (830, "write p99")]
    for x, h in heads:
        c.text(x, 1050, h, 15, bold=True)
    lo, hi = math.log10(100), math.log10(100_000)

    def bar(x, y, us, width):
        frac = (math.log10(max(us, 100)) - lo) / (hi - lo)
        bw = max(width * frac, 6)
        kind = "red" if us > 10_000 else ("amber" if us > 2_000 else "green")
        stroke, fill = PAL[kind]
        c.rect(x, y, x + bw, y + 22, 5, fill, stroke, 2)
        c.text(x + bw + 8, y + 1, f"{us / 1000:.1f} ms", 14, color=QUIET)

    for i, r in enumerate(lt["simulation"]):
        y = 1084 + i * 40
        c.text(45, y, r["name"], 15)
        c.text(240, y, f"{r['ok_per_s']:,}", 15, mono=True)
        c.text(320, y, f"{r['error_pct']}%", 15, mono=True, color=PAL["red"][0] if r["error_pct"] > 1 else INK)
        c.text(420, y, f"{r['stale_reads']} ({r['stale_pct']}%)", 15, mono=True,
               color=PAL["red"][0] if r["stale_reads"] else INK)
        bar(560, y - 1, r["read_p99_us"], 170)
        bar(830, y - 1, r["write_p99_us"], 120)
    q = lt["simulation"][1]
    c.text(45, 1250, f"Crash detected in {q['detection_ms']} ms. QUORUM / QUORUM: {q['lost_copies']} copies lost "
                     f"before that, {q['hints_stored']} hinted, {q['divergent_keys']} keys diverged, anti-entropy "
                     f"repaired {q['anti_entropy_repaired']}.", 14, color=QUIET)


def _rebalance(c: Canvas) -> None:
    rb = golden(PATTERN, "rebalance.json")
    hk = rb["hot_keys"]
    zone(c, 1070, 980, 1780, 1300, "Rebalancing and hot keys (rebalance.json)", "green")
    add, rm = rb["add_node"], rb["remove_node"]
    chip(c, 1095, 1020, f"node {add['node']} joins: {add['keys_streamed']} copies streamed, "
                        f"{add['keys_dropped']} dropped", "green", size=15, h=30)
    chip(c, 1095, 1058, f"node {rm['node']} leaves: {rm['keys_streamed']} copies streamed to new replicas",
         "amber", size=15, h=30)
    c.text(1095, 1098, f"{rb['keys']:,} keys stay readable; {rb['after_remove']['copies']:,} copies, 3 per key.",
           14, color=QUIET)
    c.text(1095, 1128, f"Busiest node's load over the mean ({hk['requests']:,} requests, hottest key "
                       f"{hk['hottest_key_share_pct']:.1f}%):", 14, bold=True)
    rows = [("5 nodes, uniform keys", hk["uniform"]["busiest_over_mean_pct"], "gray"),
            ("5 nodes, Zipf keys", hk["zipf"]["busiest_over_mean_pct"], "amber"),
            ("5 nodes, top 10 split 16 ways", hk["zipf_top_10_split_16_ways"]["busiest_over_mean_pct"], "green"),
            ("30 nodes, Zipf keys", hk["thirty_nodes"]["zipf"], "red"),
            ("30 nodes, top 10 split 16 ways", hk["thirty_nodes"]["zipf_top_10_split_16_ways"], "green")]
    for i, (label, pct, kind) in enumerate(rows):
        y = 1158 + i * 27
        c.text(1095, y, label, 14)
        stroke, fill = PAL[kind]
        bw = 160 * pct / 300
        c.rect(1370, y, 1370 + bw, y + 20, 4, fill, stroke, 2)
        c.text(1380 + bw, y + 1, f"{pct / 100:.2f}x", 14, color=QUIET, bg=WHITE)


def scaling() -> Canvas:
    c = Canvas(1390, "Distributed key-value store at scale: storage, failure detection, consistency, load",
               "Each node runs an LSM engine; a phi-accrual detector decides who is up; reads and writes pick "
               "their own consistency level. Numbers from tests/regression/golden.")
    _engine(c)
    _compaction(c)
    _detector(c)
    _consistency(c)
    _loadtest(c)
    _rebalance(c)
    legend(c, [("blue", "memtable, phi"), ("amber", "WAL, size-tiered"), ("green", "fresh, ok"),
               ("red", "stale, lost, slow"), ("purple", "compaction"), ("teal", "leveled"),
               ("arrow", "write"), ("dash", "read")])
    return c


DIAGRAMS = {"scaling": scaling}

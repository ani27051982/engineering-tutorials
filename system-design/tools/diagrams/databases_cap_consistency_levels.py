"""Diagrams of system-design/databases/cap-consistency-levels (Rust): architecture, algorithms, scaling.

architecture: two regions (3 + 2 replicas on a consistent-hash ring), the coordinator path for
              each consistency level, hints, read repair and Merkle anti-entropy, the HTTP service
              and the offline checker.
algorithms:   (1) R + W > N by enumeration and which level pairs overlap; (2) the linearizability
              checker on a real QUORUM run with and without blocking read repair; (3) CP vs AP
              through a partition: refusals, lost updates, siblings, CRDTs; (4) session tokens,
              sloppy quorum, Merkle trees and the hint window.
scaling:      (1) availability per level and region during a 10 s partition; (2) latency without
              a partition (PACELC's else); (3) what each level guaranteed (checker results) and
              convergence; (4) rebalancing, hot keys and the retry storm.

Every number drawn is read from databases/cap-consistency-levels/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import EDGE, PAL, QUIET, Box, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "databases/cap-consistency-levels"

GRID = (226, 230, 236)
SHADE = (254, 243, 199)
LEVEL_KIND = {"ONE": "red", "ONE + session tokens": "amber", "LOCAL_QUORUM": "purple", "QUORUM": "blue",
              "ALL": "green"}


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 1.8)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _log(a0, a1, p0, p1):
    return lambda v: p0 + (p1 - p0) * (math.log10(v) - math.log10(a0)) / (math.log10(a1) - math.log10(a0))


def _n(v):
    return f"{v:,}"


def _cfg(lt, name):
    return [x for x in lt["configs"] if x["name"] == name][0]


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1335, "CAP and consistency levels: one key on 5 replicas in 2 regions",
               "databases/cap-consistency-levels/ (Rust, standard library). The level is chosen per request; the "
               "coordinator asks every replica.")
    red, amber = PAL["red"][0], PAL["amber"][0]
    # Clients and the HTTP service.
    zone(c, 20, 130, 380, 420, "Clients", "gray")
    box(c, 40, 175, 360, 280, "client in us-east", ["?cl=quorum&region=us-east"], "blue", title_size=20,
        line_size=17)
    box(c, 40, 300, 360, 405, "client in eu-west", ["X-Session-Token: k=73650.0"], "teal", title_size=20,
        line_size=17)
    http = box(c, 20, 510, 380, 915, "HTTP service (server.rs)",
               ["GET / PUT /kv/{key}?cl=", "503 refused, 504 timed out,", "409 too many siblings", "", "GET /replicas/{key}",
                "POST /admin/partition, heal,", "crash, clock/advance", "", "GET /metrics (Prometheus)",
                "one JSON log line per request"], "gray",
               title_size=20, line_size=17)
    c.arrow([(200, 420), (200, http.y0)])
    c.text(214, 454, "read or write", 17, color=QUIET)

    # The coordinator, step by step.
    zone(c, 480, 130, 1240, 915, "Coordinator: a home replica in the client's region (cluster.rs)", "purple")
    ring = box(c, 500, 175, 840, 335, "1 Placement (ring.rs)",
               ["16 virtual nodes per node; home:", "the first 3 distinct us-east and", "2 distinct eu-west nodes",
                "clockwise from the key's hash"], "purple", title_size=19, line_size=17)
    fd = box(c, 910, 175, 1220, 335, "2 Failure detector (net.rs)",
             ["sees a crash or partition", "1 s late: until then, requests", "time out (504) instead of",
              "failing fast (503)"], "purple", title_size=19, line_size=17)
    lv = Box(500, 400, 1220, 620)
    stroke, fill = PAL["purple"]
    c.rect(lv.x0, lv.y0, lv.x1, lv.y1, 14, fill, stroke, 2.5)
    c.text_c(lv.cx, 424, "3 Ask every replica, reply when the level is met (rf = [3, 2], N = 5)", 18, bold=True)
    rows = [("ONE", "any 1 replica"), ("LOCAL_QUORUM", "2 in the coordinator's region"),
            ("QUORUM", "3 of 5 anywhere: eu-west must wait for us-east"), ("ALL", "all 5: always crosses the ocean")]
    for i, (name, what) in enumerate(rows):
        y = 446 + i * 41
        chip(c, 530, y, name, "gray", size=16, h=32, pad=10, bold=True)
        c.text(715, y + 6, what, 17)
    repair = box(c, 610, 655, 1220, 750, "4 Read repair",
                 ["blocking: write the newest value back to stale answerers", "before replying (QUORUM stays monotonic)"],
                 "amber", title_size=19, line_size=17)
    hint = box(c, 610, 770, 1220, 900, "5 Hinted handoff",
               ["keep a hint for each replica that missed a write, if believed", "down < 5 s; replay it. Sloppy quorum "
                "(off by default): healthy", "nodes stand in, then hand the data back"], "amber",
               title_size=19, line_size=17)
    c.arrow([(http.x1, http.cy), (480, http.cy)])
    c.arrow([(ring.x1, ring.cy), (fd.x0, fd.cy)])
    c.arrow([(fd.cx, fd.y1), (fd.cx, lv.y0)])
    c.text(fd.cx + 14, 356, "enough up", 17, color=QUIET)
    c.arrow([(555, lv.y1), (555, repair.cy), (repair.x0, repair.cy)], color=amber)
    c.arrow([(555, repair.cy), (555, hint.cy), (hint.x0, hint.cy)], color=amber)

    # The two regions.
    zone(c, 1370, 130, 1780, 915, "Home replicas of the key", "gray")
    zone(c, 1382, 175, 1768, 390, "us-east: 3 replicas (rf 3)", "blue")
    zone(c, 1382, 680, 1768, 900, "eu-west: 2 replicas (rf 2)", "teal")
    for i in range(3):
        box(c, 1392 + i * 124, 215, 1510 + i * 124, 335, f"a{i}", ["store", "hints", "Merkle tree"], "blue",
            title_size=20, line_size=16)
    for i in range(2):
        box(c, 1392 + i * 188, 720, 1570 + i * 188, 815, f"b{i}", ["store, hints", "Merkle tree"], "teal",
            title_size=20, line_size=16)
    c.text(1575, 353, "in a region: 0.25 ms + exp(0.15 ms)", 16, color=QUIET, anchor="m")
    c.text(1575, 830, "between regions: 35 ms + exp(2 ms)", 16, color=QUIET, anchor="m")
    c.text(1575, 856, "each way, a 74 ms round trip", 16, color=QUIET, anchor="m")
    ae = box(c, 1400, 460, 1750, 610, "Anti-entropy (merkle.rs)",
             ["every 2 s each node compares", "a depth-6 Merkle tree with a", "peer, swaps differences"], "amber",
             title_size=19, line_size=17)
    c.arrow([(ae.cx, ae.y0), (ae.cx, 390)], both=True, color=amber)
    c.arrow([(ae.cx, ae.y1), (ae.cx, 680)], both=True, color=amber)
    for y, label, color in [(510, "every replica", EDGE), (repair.cy, "repair write", amber),
                            (hint.cy, "replay hint", amber)]:
        c.arrow([(lv.x1, y), (1370, y)], color=color)
        c.text_c(1303, y - 18, label, 16, color=QUIET if color == EDGE else amber)

    # Tokens, the simulation with its checker, conflicts.
    tok = box(c, 20, 1000, 380, 1215, "Session tokens (session.rs)",
              ["the client sends the newest", "version it has seen per key;", "even a ONE read then waits",
               "for a replica that new"], "gray", title_size=20, line_size=17)
    c.arrow([(200, tok.y0), (200, http.y1)], dash=True)
    zone(c, 480, 985, 1240, 1215, "Checking what a level guaranteed", "red")
    sim = box(c, 950, 1030, 1220, 1200, "Simulation (sim.rs)",
              ["virtual clock, 20 clients,", "30 s, a 10 s partition,", "every level"], "red", title_size=19,
              line_size=17)
    chk = box(c, 500, 1030, 840, 1200, "History checker (checker.rs)",
              ["linearizability: Wing and Gong", "search, memoised; timed-out", "writes as unknown outcomes;",
               "read-your-writes, monotonic,", "causal, stale reads"], "red", title_size=19, line_size=16)
    c.arrow([(sim.cx, sim.y0), (sim.cx, 915)], color=red)
    c.text(sim.cx - 14, 938, "drives the same cluster code, without HTTP", 17, color=red, anchor="r")
    c.arrow([(sim.x0, sim.cy), (chk.x1, chk.cy)], color=red)
    c.text_c(895, sim.cy - 18, "history", 17, color=red)
    con = box(c, 1370, 1000, 1780, 1215, "Conflicts (version.rs, crdt.rs)",
              ["last writer wins by (timestamp, node),", "vector clocks with siblings (a write sends",
               "X-Causal-Context to replace what it saw)", "or CRDTs (G-counter, OR-set) that merge"], "gray", title_size=20, line_size=17)
    c.arrow([(con.cx, con.y0), (con.cx, 915)], dash=True)
    legend(c, [("gray", "client side, levels, rules"), ("purple", "coordinator step"), ("blue", "us-east"),
               ("teal", "eu-west"), ("amber", "repair of stale replicas"), ("red", "simulation and checker"),
               ("arrow", "request"), ("arrow-amber", "repair step"), ("arrow-red", "simulated run"),
               ("dash", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _quorum_panel(c: Canvas) -> None:
    q = _g("quorum_math")
    zone(c, 20, 130, 890, 780, "1. R + W > N, by enumeration (quorum_math.json)", "blue")
    _para(c, 40, 166, "N = 5. Share of (write set, read set) pairs that share a replica, over every choice of "
                      "W and R replicas. Only R + W > N is 100%: anything less can miss the write.", 830, 15, step=21)
    x0, y0, cell = 150, 250, 62
    for w in range(1, 6):
        c.text(x0 + (w - 1) * cell + cell / 2, y0 - 26, f"W={w}", 14, bold=True, anchor="m")
    for r in range(1, 6):
        c.text(x0 - 12, y0 + (r - 1) * cell + cell / 2 - 9, f"R={r}", 14, bold=True, anchor="r")
    for row in q["r_w_table"]:
        x = x0 + (row["w"] - 1) * cell
        y = y0 + (row["r"] - 1) * cell
        kind = "green" if row["r_plus_w_gt_n"] else ("amber" if row["overlap_pct"] >= 70 else "red")
        stroke, fill = PAL[kind]
        c.rect(x + 2, y + 2, x + cell - 2, y + cell - 2, 6, fill, stroke, 1.6)
        c.text(x + cell / 2, y + cell / 2 - 9, f"{row['overlap_pct']:.0f}%", 14, anchor="m")
    c.text(x0, y0 + 5 * cell + 12, "R = W = 3 is QUORUM; R = W = 2 overlaps 70%.", 14, color=QUIET)
    # Level pairs.
    x = 500
    y = 250
    c.text(x, y - 30, "Level pairs with rf = [3, 2]:", 15, bold=True)
    for p in q["pairs"]:
        kind = "green" if p["guaranteed"] else "red"
        ch = chip(c, x, y, "always" if p["guaranteed"] else "can miss", kind, size=12, h=22, pad=6)
        c.text(ch.x1 + 8, y + 2, f"{p['write']} / {p['read']}", 12, color=QUIET)
        y += 30
    lq = [p for p in q["pairs"] if not p["guaranteed"]][0]
    y += 6
    y = _para(c, x, y, f"Counter-example: written on {', '.join(lq['written_on'])}, read from "
                       f"{', '.join(lq['read_from'])}.", 370, 13, step=18)
    y = max(y, y0 + 5 * cell + 50)
    c.text(40, y, "Runs on the cluster (read issued right after the write is acknowledged):", 15, bold=True)
    y += 28
    for run in q["runs"]:
        kind = "red" if run["stale"] else "green"
        ch = chip(c, 40, y, "stale" if run["stale"] else "fresh", kind, size=13, h=24, pad=8)
        c.text(ch.x1 + 10, y + 3, f"{run['case']}: read {run['read_ms']} ms", 13, color=QUIET)
        y += 32


def _lin_panel(c: Canvas) -> None:
    g = _g("linearizability")
    zone(c, 910, 130, 1780, 780, "2. Linearizability, checked (linearizability.json)", "red")
    _para(c, 930, 166, "a0 is cut off for 2 ms while it coordinates the write of v2, so only a0 stores it; the write "
                       "times out (outcome unknown). Client 2 reads v2 through a0; then a0 crashes and client 3 reads through a1.", 830, 15, step=21)
    x0, x1 = 1100, 1740
    t0, t1 = 70.0, 230.0

    def xp(t):
        return x0 + (x1 - x0) * (min(t, t1) - t0) / (t1 - t0)

    y = 250
    for v in [80, 120, 160, 200]:
        c.line([(xp(v), y - 8), (xp(v), y + 360)], GRID, 1.2)
        c.text(xp(v), y + 364, f"{v} ms", 12, color=QUIET, anchor="m")
    for run in g["cluster_runs"]:
        ok = run["linearizable"]
        c.text(930, y, run["name"], 14, bold=True)
        chip(c, 1500, y - 4, "linearizable" if ok else f"{run['violations']} violation", "green" if ok else "red",
             size=12, h=22, pad=6)
        y += 30
        for op in run["ops"][1:]:
            c.text(930, y + 2, op["who"], 13, color=QUIET)
            end = op["end_ms"]
            kind = "amber" if op["outcome"] == "timeout" else ("blue" if op["op"] == "put" else "teal")
            stroke, fill = PAL[kind]
            c.rect(xp(op["start_ms"]), y, xp(end), y + 20, 4, fill, stroke, 1.6)
            label = f"{op['value']}" + (" (timeout at 1,074 ms)" if op["outcome"] == "timeout" else "")
            lx = xp(op["start_ms"]) + 6 if op["outcome"] == "timeout" else xp(end) + 6
            c.text(lx, y + 2, label, 12, color=stroke)
            y += 28
        y += 26
    y = max(y + 30, 250 + 364 + 34)
    verdicts = ", ".join(f"{h['name']}: {'yes' if h['linearizable'] else 'no'}" for h in g["histories"])
    _para(c, 930, y, "Without read repair client 3 reads v1 after client 2 read v2: no order of the operations "
                     "explains both. Blocking repair writes v2 back to a1 and a2 before client 2's answer. "
                     f"Scripted histories: {verdicts}.", 830, 14, step=19)


def _cap_panel(c: Canvas) -> None:
    g = _g("cap")
    zone(c, 20, 800, 890, 1280, "3. CP or AP through a partition (cap.json)", "purple")
    _para(c, 40, 836, "likes = 100 and cart = {eggs, milk}; then 10 s of partition: us-east adds 30 likes, eu-west "
                      "20 (read-modify-write or CRDT increment), and each side edits the cart.", 830, 15, step=21)
    y = 905
    for x, h, anchor in [(40, "variant", "l"), (470, "available", "r"), (600, "likes", "r"), (700, "lost", "r"),
                         (720, "cart after healing", "l")]:
        c.text(x, y, h, 14, bold=True, anchor=anchor)
    for run in g["partition_runs"]:
        y += 34
        kind = "blue" if run["name"].startswith("CP") else ("green" if "CRDT" in run["name"] else "amber")
        c.line([(40, y + 9), (60, y + 9)], PAL[kind][0], 4)
        c.text(68, y, run["name"], 13)
        c.text(470, y, f"{run['availability_pct']:.1f}%", 13, anchor="r")
        likes = run.get("likes", " / ".join(run["likes_siblings"]))
        c.text(600, y, str(likes), 13, anchor="r")
        lost = run.get("lost_increments", "siblings")
        c.text(700, y, str(lost), 13, anchor="r", color=PAL["red"][0] if lost not in (0, "siblings") else QUIET)
        cart = run.get("cart", " | ".join(run["cart_siblings"]))
        c.text(720, y, cart, 13)
    vc = [r for r in g["partition_runs"] if "vector" in r["name"]][0]
    y += 50
    y = _para(c, 40, y, f"Vector clocks keep both versions; the application must merge. Taking the max loses "
                        f"{vc['resolve_likes_by_max']['lost_increments']} likes, the sum double counts "
                        f"{vc['resolve_likes_by_sum']['double_counted']}, a union of carts brings back "
                        f"{' and '.join(vc['resolve_cart_by_union']['removed_items_back'])} that were removed. "
                        "CRDTs merge correctly: every like counts and a remove wins over what it saw.",
              830, 15, step=21)
    sk = g["lww_clock_skew"]
    y += 10
    _para(c, 40, y, f"No partition needed for LWW to lose data: with a1's clock {sk['a1_clock_ahead_ms']} ms "
                    f"ahead, a write through a0 {sk['second']['at_ms']} ms later is older by timestamp; reading "
                    f"both returns \"{sk['read_after_both']}\".", 830, 15, step=21)


def _repair_panel(c: Canvas) -> None:
    s = _g("sessions")
    sl = _g("sloppy_quorum")
    ae = _g("anti_entropy")
    zone(c, 910, 800, 1780, 1280, "4. Sessions, sloppy quorum, repair", "teal")
    y = 836
    c.text(930, y, "Session anomalies at ONE (sessions.json): without a token / with one", 15, bold=True)
    y += 28
    for case in s["cases"]:
        name = case["case"].replace("_", " ")
        v = case["plain"]["violations"]
        bad = v["read_your_writes"] + v["monotonic_reads"] + v["causal"]
        c.text(930, y + 2, name, 14)
        chip(c, 1140, y, f"{bad} flagged, {case['plain']['last_read_ms']} ms", "red", size=12, h=22, pad=6)
        chip(c, 1360, y, f"0 flagged, {case['with_token']['last_read_ms']} ms", "green", size=12, h=22, pad=6)
        y += 30
    y += 8
    sl_run = sl["runs"][1]
    y = _para(c, 930, y, f"Sloppy quorum (sloppy_quorum.json, N = 3, R = W = 2, home replicas cut off): the write "
                         f"succeeds on {sl_run['write_during_partition']['acks']} fallback nodes, yet a QUORUM read on "
                         f"the home side returns {sl_run['read_on_home_side']['value']}: R + W > N no longer means "
                         f"overlap. Handed back {sl_run['handed_off_ms_after_heal']} ms after healing.",
              830, 14, step=19)
    y += 14
    c.text(930, y, "Merkle tree: 10,000 keys, 25 differ. Keys exchanged per depth:", 15, bold=True)
    y += 28
    xp = _log(1, 10_000, 1100, 1700)
    for d in ae["merkle"]["by_depth"]:
        c.text(930, y + 2, f"depth {d['depth']}", 13)
        k = max(d["keys_in_differing_leaves"], 1)
        _bar(c, 1030, y, 30 + 0.45 * (xp(k) - 1100), 18, "teal",
             f"{k:,.0f} keys, {d['hashes_compared']} hashes compared", 12)
        y += 24
    y += 8
    rr, both = ae["replica_missed_500_writes"]
    hw = ae["hint_window_5s"]
    _para(c, 930, y, f"A replica that missed 500 writes: read repair alone fixes the {rr['repaired_by_read_repair']} "
                     f"keys that were read ({rr['divergent_after_20_s']} stay divergent); with anti-entropy all "
                     f"converge {both['converged_ms_after_restart']} ms after the restart. Hints: down {hw[0]['down_s']} s, all "
                     f"{hw[0]['hints_delivered']} delivered; down {hw[1]['down_s']} s, "
                     f"{hw[1]['hints_skipped_window']} writes past the 5 s window get no hint.", 830, 14, step=19)


def algorithms() -> Canvas:
    c = Canvas(1380, "Quorums, linearizability, CAP and repair, measured",
               "Every number is read from databases/cap-consistency-levels/tests/regression/golden/ (scripted "
               "operations on a virtual clock).")
    _quorum_panel(c)
    _lin_panel(c)
    _cap_panel(c)
    _repair_panel(c)
    legend(c, [("green", "guaranteed / correct"), ("red", "can miss / anomaly"), ("amber", "AP, last writer wins"),
               ("blue", "write / CP"), ("teal", "read"), ("purple", "partition")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _availability_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    w = lt["workload"]
    zone(c, 20, 130, 890, 720, "1. Availability while the regions are partitioned", "blue")
    _para(c, 40, 166, f"{w['clients_per_region'][0]} + {w['clients_per_region'][1]} clients for "
                      f"{w['duration_ms'] // 1000} s, partition from {w['partition_ms'][0] // 1000} s to "
                      f"{w['partition_ms'][1] // 1000} s, {w['roam_share'] * 100:.0f}% of requests sent to the other "
                      "region's coordinator. Share of requests answered during the partition, by client region.",
          830, 15, step=21)
    y = 255
    for cfg in lt["configs"]:
        kind = LEVEL_KIND[cfg["name"]]
        c.text(40, y, cfg["name"], 15, bold=True)
        y += 24
        for reg, label in [("us_east", "us-east (3 of 5)"), ("eu_west", "eu-west (2 of 5)")]:
            v = cfg["partition_availability_pct"][reg]
            c.text(60, y + 1, label, 13, color=QUIET)
            _bar(c, 230, y, 5.2 * v, 18, kind, f"{v:.1f}%", 13)
            y += 22
        y += 12
    lt_q = _cfg(lt, "QUORUM")
    rs = lt["retry_storm_quorum_eu_west_during_partition"]
    _para(c, 40, y, f"Refused requests are cheap but not free: without backoff, eu-west's QUORUM clients sent "
                    f"{_n(rs['without_backoff']['requests'])} requests in the partition instead of "
                    f"{_n(rs['with_backoff']['requests'])}. QUORUM over the whole run: "
                    f"{lt_q['availability_pct']}%.", 830, 14, step=19)


def _latency_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    zone(c, 910, 130, 1780, 720, "2. Latency with no partition (PACELC: else latency)", "amber")
    _para(c, 930, 166, "p50 and p99 of requests to a coordinator in the client's own region, outside the "
                       "partition (log scale). QUORUM is local for us-east and crosses the ocean for eu-west.",
          830, 15, step=21)
    x0, x1 = 1180, 1690
    xp = _log(0.5, 200, x0, x1)
    y = 238
    for v in [0.5, 1, 2, 5, 10, 20, 50, 100, 200]:
        c.line([(xp(v), y), (xp(v), y + 5 * 76 + 6)], GRID, 1.2)
        c.text(xp(v), y + 5 * 76 + 10, f"{v:g} ms", 12, color=QUIET, anchor="m")
    for cfg in lt["configs"]:
        kind = LEVEL_KIND[cfg["name"]]
        stroke, fill = PAL[kind]
        c.text(930, y + 8, cfg["name"], 14, bold=True)
        for i, (reg, label) in enumerate([("us_east", "us-east"), ("eu_west", "eu-west")]):
            lat = cfg["normal_latency"][reg]
            yy = y + 4 + i * 34
            c.text(1170, yy + 1, label, 12, color=QUIET, anchor="r")
            c.rect(x0, yy, xp(lat["p50_ms"]), yy + 14, 3, fill, stroke, 1.4)
            c.line([(xp(lat["p50_ms"]), yy + 7), (xp(lat["p99_ms"]), yy + 7)], stroke, 2)
            c.circle(xp(lat["p99_ms"]), yy + 7, 4, stroke)
            c.text(xp(lat["p99_ms"]) + 8, yy, f"{lat['p50_ms']} / {lat['p99_ms']} ms", 12, color=QUIET)
        y += 76
    y += 32
    _para(c, 930, y, "Bar: p50; dot: p99. Without a partition the choice is latency against consistency: "
                     "LOCAL_QUORUM answers in about 1.5 ms everywhere but can miss a write made in the other region; "
                     "QUORUM does not miss it (while the clocks agree) but costs eu-west one round trip (74 ms).", 830, 14, step=19)


def _guarantee_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    zone(c, 20, 740, 1210, 1110, "3. What each level guaranteed (the checker on every history)", "red")
    y = 776
    cols = [(40, "level", "l"), (380, "lin. violations", "r"), (520, "stale reads", "r"),
            (650, "RYW", "r"), (740, "mono.", "r"), (850, "causal", "r"), (1010, "lost incr.", "r"),
            (1180, "converged", "r")]
    for x, h, anchor in cols:
        c.text(x, y, h, 14, bold=True, anchor=anchor)
    for cfg in lt["configs"]:
        y += 34
        kind = LEVEL_KIND[cfg["name"]]
        c.line([(40, y + 9), (62, y + 9)], PAL[kind][0], 4)
        c.text(70, y, cfg["name"], 14)
        lin = cfg["linearizability"]
        vals = [f"{_n(lin['violations'])} ({lin['keys_violating']} keys)", _n(cfg["stale_reads"]),
                _n(cfg["read_your_writes_violations"]), _n(cfg["monotonic_read_violations"]),
                _n(cfg["causal_violations"]), f"{_n(cfg['lost_updates'])} of {_n(cfg['increments_acked'])}",
                f"{cfg['converge_ms'] / 1000:.2f} s"]
        for (x, _, _), v in zip(cols[1:], vals):
            bad = v.split(" ")[0] not in ("0",) and x < 900
            c.text(x, y, v, 14, anchor="r", color=PAL["red"][0] if bad else QUIET)
    y += 50
    one = _cfg(lt, "ONE")
    _para(c, 40, y, f"At ONE: {_n(one['reads_checked'])} reads checked for stale and session anomalies, "
                    f"{_n(one['linearizability']['operations'])} register reads and writes with a Wing and Gong search per key. "
                    "QUORUM and ALL: no violation and nothing unknown. Session tokens remove every session anomaly "
                    "at ONE but not stale reads or linearizability. Lost increments: concurrent read-modify-write "
                    "under last writer wins loses updates at every level (a linearizable register is not an "
                    "atomic increment); CRDT counters lose none. Converged: time after healing until every "
                    "replica has all that existed at the heal (hints, read repair, anti-entropy).", 1150, 14, step=19)


def _scale_panel(c: Canvas) -> None:
    p = _g("loadtest")["partitioning"]
    zone(c, 1230, 740, 1780, 1110, "4. Partitioning at 12 nodes", "green")
    y = 776
    _para(c, 1250, y, f"{_n(p['keys'])} keys on 6 + 6 nodes, rf 3 + 2, 16 virtual nodes each.", 510, 14, step=19)
    y = 820
    c.text(1250, y, "Share of all copies per node:", 14, bold=True)
    y += 26
    for reg, label in [("us_east", "us-east"), ("eu_west", "eu-west")]:
        s = p["copies_per_node_pct"][reg]
        c.text(1250, y + 1, label, 13)
        _bar(c, 1340, y, 22 * s["max"], 18, "green", f"{s['min']}-{s['max']}% (ideal {s['ideal']}%)", 12)
        y += 26
    y += 10
    c.text(1250, y, "Keys that move when a 13th node joins:", 14, bold=True)
    y += 26
    a = p["add_13th_node_us_east"]
    for label, v, kind in [("ring", a["keys_moved_pct"], "green"), ("ideal 3/7", a["ideal_moved_pct"], "gray"),
                           ("hash mod N", p["hash_mod_6_to_7_us_east_moved_pct"], "red")]:
        c.text(1250, y + 1, label, 13)
        _bar(c, 1340, y, 3.0 * v, 18, kind, f"{v:.1f}%", 12)
        y += 26
    z = p["zipf_1_1"]
    y += 10
    _para(c, 1250, y, f"Hot key (Zipf 1.1): {z['hottest_key_share_pct']}% of requests on its 5 replicas; the busiest "
                      f"node serves {z['busiest_node_pct']}% of replica work, "
                      f"{z['busiest_node_pct_with_hot_key_split_8_ways']}% if each request touches only one of 8 sub-keys.",
          510, 14, step=19)


def scaling() -> Canvas:
    c = Canvas(1210, "Every consistency level through a 10 s partition between the regions",
               "Virtual clock, seed 7, 3 + 2 replicas, last writer wins, blocking read repair, hints, "
               "anti-entropy every 2 s (loadtest.json).")
    _availability_panel(c)
    _latency_panel(c)
    _guarantee_panel(c)
    _scale_panel(c)
    legend(c, [("red", "ONE / hash mod N"), ("amber", "ONE + session tokens"), ("purple", "LOCAL_QUORUM"), ("blue", "QUORUM"),
               ("green", "ALL / ring"), ("gray", "ideal")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

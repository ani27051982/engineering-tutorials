"""Diagrams of system-design/scalability/partitioning-rebalancing (Rust): architecture, algorithms, scaling.

Every number drawn is read from
scalability/partitioning-rebalancing/tests/regression/golden/*.json, so the
images show what the lesson code produced (the placement comparison, the
online move and its unfenced bug, range splits, hot keys, the hot-spot
policy and the virtual-clock load test with a node joining and one dying).

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import (EDGE, PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone)

PATTERN = "scalability/partitioning-rebalancing"

GRID = (226, 230, 236)
SHADE = (254, 243, 199)
SHADE_RED = (254, 226, 226)


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22, bold=False):
    for line in wrap(s, size, width, bold):
        c.text(x, y, line, size, color=color, bold=bold)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 1.8)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    t = _g("triggers")
    mv = _g("online_move")["fenced"]
    lt = _g("loadtest")["workload"]
    add = t["node_added"][0]
    red, amber, purple, teal = (PAL[k][0] for k in ("red", "amber", "purple", "teal"))
    c = Canvas(1416, "Partitioning and rebalancing: a placement driver, storage nodes and online moves",
               f"scalability/partitioning-rebalancing/ (Rust, standard library). {lt['partitions']} fixed partitions, "
               f"replication {lt['replication']}; node n5 has just joined and partitions are moving onto it.")

    # who sends requests
    cl = box(c, 120, 140, 540, 270, "Smart clients", ["cache the routing table:", "leader and epoch per partition",
                                                      "/node/{n}/kv/{key} with X-Epoch"], "gray", title_size=20, line_size=17)
    gw = box(c, 760, 140, 1240, 270, "Gateway (server.rs)", ["PUT / GET /kv/{key}, with its own cached table",
                                                            "follows 421 MOVED, waits on 503 TRY_AGAIN,",
                                                            "at most 8 attempts"], "blue", title_size=20, line_size=17)
    ca = box(c, 1450, 140, 1770, 270, "Other callers", ["cache nothing, know", "no node and no epoch"], "gray",
             title_size=20, line_size=17)
    c.arrow([(ca.x0, 205), (gw.x1, 205)])
    c.text_c(1345, 187, "PUT, GET", 17, color=QUIET)

    # storage nodes
    zone(c, 100, 370, 1770, 560, "Storage nodes (replicas per node after the join)", "blue")
    reps, leads = add["replicas_per_node"], add["leaders_per_node"]
    nodes = []
    for i, n in enumerate(sorted(reps)):
        x0 = 125 + i * 338
        sub = [f"{reps[n]} replicas, {leads[n]} leaders", "new: moves arrive"] if n == "n5" else \
            [f"{reps[n]} replicas", f"{leads[n]} leaders"]
        nodes.append(box(c, x0, 414, x0 + 268, 540, n, sub, "green" if n == "n5" else "blue", title_size=20,
                         line_size=17))
    c.arrow([(nodes[3].x1, 478), (nodes[4].x0, 478)], color=amber)
    c.text_c((nodes[3].x1 + nodes[4].x0) / 2, 460, "move", 17, color=amber)
    for x in (200, 840):
        c.arrow([(x, 270), (x, 370)])
        c.text(x + 12, 310, "with X-Epoch", 17, color=QUIET)
        c.arrow([(x + 150, 370), (x + 150, 270)], color=red, dash=True)
        c.text(x + 162, 310, "421 MOVED: leader, new epoch", 17, color=red)

    # placement driver
    zone(c, 100, 680, 1500, 974, "Placement driver (cluster.rs, planner.rs)", "purple")
    rt = box(c, 125, 724, 445, 954, "Routing table", ["version, epoch per partition",
                                                      f"p{mv['partition']}: {', '.join(mv['before']['replicas'])} epoch {mv['before']['epoch']}, then",
                                                      f"{', '.join(mv['after']['replicas'])} epoch {mv['after']['epoch']}",
                                                      "first replica = leader", "every change: epoch + 1"],
             "purple", title_size=20, line_size=17)
    rb = box(c, 530, 724, 800, 954, "Rebalancer", ["fewest moves,", "2 per node at a time", "throttle 32 MiB/s", "per node",
                                                   "leaders evened out"], "amber", title_size=20, line_size=17)
    tr = box(c, 880, 702, 1140, 958, "Triggers", [f"node added: {add['replicas_moved']} of {add['of_replicas']}", "replicas move to n5",
                                                  f"node failed: {t['node_failed']['re_replication_moves']} replicas",
                                                  "re-made from survivors",
                                                  f"node drained: its {t['node_drained']['replicas_before']}", "replicas move away",
                                                  "hot spot: a library policy,", "the service does not run it"],
             "amber", title_size=20, line_size=16)
    fd = box(c, 1220, 724, 1480, 954, "Failure detector", ["heartbeat every 100 ms", "lease 2 s, dead after 3 s",
                                                           "promotes a follower,", "epoch + 1"], "red", title_size=20,
             line_size=17)
    op = box(c, 1570, 724, 1770, 954, "Operator", ["/admin/nodes", "decommission", "kill, throttle", "", "/metrics, /stats",
                                                   "/rebalance"], "gray", title_size=20, line_size=17)
    c.arrow([(cl.x0, 205), (60, 205), (60, 839), (rt.x0, 839)], color=purple)
    c.text(72, 610, "GET /routing", 17, color=purple)
    c.arrow([(300, 680), (300, 560)], color=purple, dash=True)
    c.text(312, 610, "new epochs", 17, color=purple)
    c.arrow([(rb.cx, rb.y0), (rb.cx, 560)], color=amber)
    c.text(rb.cx + 12, 610, "copy, catch up, freeze, flip", 17, color=amber)
    c.arrow([(fd.cx, 560), (fd.cx, fd.y0)], dash=True)
    c.text(fd.cx + 12, 610, "heartbeats", 17, color=QUIET)
    c.arrow([(rb.x0, 839), (rt.x1, 839)], color=purple, dash=True)
    c.text_c(487, 821, "flip", 17, color=purple)
    c.arrow([(tr.x0, 839), (rb.x1, 839)], dash=True)
    c.text_c(840, 821, "plan", 17, color=QUIET)
    c.arrow([(fd.x0, 839), (tr.x1, 839)], dash=True)
    c.text_c(1180, 821, "dead", 17, color=QUIET)
    c.arrow([(op.x0, 839), (1500, 839)])

    # one move, step by step
    zone(c, 30, 1060, 1770, 1290, f"Moving partition {mv['partition']} online (online_move.json): writes keep flowing",
         "teal")
    c.arrow([(rb.cx, rb.y1), (rb.cx, 1060)], color=teal, dash=True)
    c.text(rb.cx + 12, 1000, "one move in detail", 17, color=teal)
    m = mv["migration"]
    steps = [("1 snapshot copy", [f"{m['keys_copied']} keys, {m['bytes_copied']} B,", "chunk by chunk"]),
             ("2 log catch-up", ["writes during the copy:", f"{m['log_entries_replayed']} replayed"]),
             ("3 short freeze", ["writes get TRY_AGAIN", f"for {m['write_freeze_ms']} ms"]),
             ("4 atomic flip", [f"epoch {mv['before']['epoch']} to {mv['after']['epoch']},", "old copy dropped"]),
             ("5 stale client", ["the old owner answers", "421 MOVED"])]
    sb = []
    for i, (title, lines) in enumerate(steps):
        x0 = 55 + i * 356
        sb.append(box(c, x0, 1106, x0 + 266, 1226, title, lines, "teal", title_size=19, line_size=17))
    for a, b in zip(sb, sb[1:]):
        c.arrow([(a.x1, a.cy), (b.x0, b.cy)])
    c.text(55, 1244, "Unfenced (the bug): the old owner is not told, still answers 200 OK to stale clients, and "
                     "those writes vanish when it learns.", 18, color=red)

    legend(c, [("gray", "caller, operator"), ("blue", "request path"), ("green", "new node"), ("purple", "routing and epochs"),
               ("amber", "rebalance"), ("red", "failure"), ("teal", "step of a move"), ("arrow", "call, next step"),
               ("dash", "control signal"), ("dash-red", "redirect"), ("arrow-amber", "data moves"),
               ("arrow-purple", "table read"), ("dash-purple", "table change"), ("dash-teal", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
SCHEME_SHORT = {
    "hash mod N": "hash mod N",
    "consistent hashing, 1 point per node": "ring, 1 point per node",
    "consistent hashing, 16 vnodes": "ring, 16 vnodes",
    "consistent hashing, 256 vnodes": "ring, 256 vnodes",
    "rendezvous (HRW)": "rendezvous (HRW)",
    "jump consistent hash": "jump hash",
    "fixed 256 partitions": "fixed 256 partitions",
    "range partitions, split at 2500 keys": "ranges of 2,500 keys",
}


def _schemes_panel(c: Canvas) -> None:
    s = _g("schemes")
    zone(c, 20, 140, 890, 760, f"1. Where keys live: {s['keys']:,} keys, a 5th node joins (schemes.json)", "blue")
    _para(c, 40, 178, "Bar: share of keys that change owner when node 4 joins nodes 0 to 3 (ideal 20%). "
                      "Right: busiest node over the mean, and work per lookup.", 830, 15, step=21)
    y = 238
    c.text(40, y, "scheme", 15, bold=True)
    c.text(250, y, "keys moved on join", 15, bold=True)
    c.text(700, y, "skew", 15, bold=True, anchor="r")
    c.text(860, y, "lookup ops", 15, bold=True, anchor="r")
    for r in s["rows"]:
        y += 52
        pct = r["moved_on_add_pct"]
        kind = "red" if pct > 50 else ("amber" if r["skew_max_over_mean"] > 1.2 else "green")
        c.text(40, y + 4, SCHEME_SHORT[r["scheme"]], 15)
        _bar(c, 250, y, 3.6 * pct, 24, kind)
        c.text(610, y + 4, f"{pct:.1f}%", 14, color=QUIET, anchor="r")
        c.text(700, y + 4, f"{r['skew_max_over_mean']:.2f}", 15, anchor="r",
               color=PAL["amber"][0] if r["skew_max_over_mean"] > 1.2 else QUIET)
        c.text(860, y + 4, f"{r['lookup_ops']:.1f}", 15, anchor="r", color=QUIET)
    x20 = 250 + 3.6 * 20
    c.line([(x20, 280), (x20, y + 34)], PAL["green"][0], 1.5, dash=True)
    c.text(x20 + 6, y + 36, "20% = the minimum", 13, color=PAL["green"][0])
    fp = s["fixed_partitions_add_node"]
    _para(c, 40, y + 62, f"Fixed partitions: n4 takes {fp['partitions_moved']} of {fp['partitions']} whole partitions "
                         f"({', '.join(str(v) for v in fp['per_node_before'])} -> "
                         f"{', '.join(str(v) for v in fp['per_node_after'])} per node); nothing else moves.",
          830, 15, step=21)


def _move_panel(c: Canvas) -> None:
    m = _g("online_move")
    f, u = m["fenced"], m["unfenced_bug"]
    zone(c, 910, 140, 1780, 760, f"2. Moving partition {f['partition']} from n3 to n1 online (online_move.json)",
         "teal")
    y = 182
    c.text(930, y, "Placement driver trace (virtual clock):", 15, bold=True)
    for line in f["trace"]:
        t, rest = line.split(" ms ", 1)
        rest = rest.replace("migration 1: ", "")
        y += 26
        c.text(930, y, t.replace("t=", "") + " ms", 14, mono=True, color=PAL["teal"][0])
        y = _para(c, 1015, y, rest, 750, 14, step=20) - 20
    y += 40
    c.text(930, y, "Requests around the move:", 15, bold=True)
    for r in f["requests"]:
        y += 30
        rep = r["reply"]
        kind = "green" if rep.startswith("200") else ("amber" if "TRY_AGAIN" in rep else "red")
        c.text(930, y + 4, f"{r['t_ms']} ms", 14, mono=True, color=QUIET)
        c.text(1010, y + 4, r["action"], 14)
        chip(c, 1290, y, rep.replace(" (version", " (v").replace("partition frozen for a move", "frozen"), kind,
             size=13, h=26, pad=7)
    y += 54
    c.text(930, y, "Same move, flip NOT fenced (the bug):", 15, bold=True, color=PAL["red"][0])
    last = u["requests"][-1]
    y += 30
    c.text(930, y + 4, f"{last['t_ms']} ms", 14, mono=True, color=QUIET)
    c.text(1010, y + 4, last["action"] + ", client with the old table", 14)
    y += 32
    chip(c, 1010, y, last["reply"].replace(" (version", " (v"), "green", size=13, h=26, pad=7)
    chip(c, 1170, y, f"after the refresh the store holds {u['value_after_every_node_refreshed']}: v4 is lost", "red",
         size=13, h=26, pad=7)


def _range_panel(c: Canvas) -> None:
    r = _g("range_splits")
    sz = r["size_splits"]
    zone(c, 20, 780, 890, 1290, "3. Range partitions: split, hot keys, merge (range_splits.json)", "amber")
    _para(c, 40, 818, f"{sz['keys']:,} keys, a range splits at its median past {sz['max_keys']:,} keys. Keys per "
                      "range, and the share of inserts that went to the last range:", 830, 15, step=21)
    y = 878
    for name, kind in (("sequential", "red"), ("random_order", "blue")):
        d = sz[name]
        label = "keys in order" if name == "sequential" else "random order"
        c.text(40, y + 6, label, 15)
        x = 180
        for k in d["keys_per_range"]:
            w = 0.042 * k
            c.rect(x, y, x + w, y + 30, 4, PAL[kind][1], PAL[kind][0], 1.5)
            x += w + 4
        c.text(x + 10, y + 6, f"{d['inserts_into_last_range_pct']:.0f}% to the last", 14, color=QUIET)
        y += 48
    ls = r["load_split"]
    ev = ls["events"][0]
    y = _para(c, 40, y + 8, f"Load split: {ls['requests']:,} requests in a window on 10 keys (limit "
                            f"{ls['max_load_per_window']:,}). Split at the load median {ev['at']}: "
                            f"{ev['load_below']} / {ev['load_above']}; the upper half moves to node "
                            f"{ev['upper_half_to_node']}.", 830, 15, step=21)
    y += 6
    for i, (lab, vals) in enumerate((("before", ls["node_loads_before"]), ("after", ls["node_loads_after"]))):
        c.text(40, y + 4, lab, 15)
        x = 120
        for n, v in enumerate(vals):
            _bar(c, x, y, 0.25 * v, 22, "amber" if v > ls["max_load_per_window"] else "green")
            c.text(x + max(0.25 * v, 3) + 6, y + 3, f"node {n}: {v}", 13, color=QUIET)
            x += 400
        y += 32
    hk = r["single_hot_key"]["events"][0]
    y = _para(c, 40, y + 10, f"One key with {hk['share_pct']}% of a range's load ({hk['key']}): reported as a hot key, "
                             "not split, since no split point divides one key. The fix is key splitting (panel 4).",
              830, 15, step=21)
    mg = r["merge"]
    nc = r["node_changes"]
    _para(c, 40, y + 8, f"Merge: after 95% of keys are deleted, {mg['ranges_before']} ranges become "
                        f"{mg['ranges_after']} ({mg['merges']} merges). A 5th node takes whole ranges: "
                        f"{nc['node_4_added_keys_moved']:,} of {nc['keys']:,} keys.", 830, 15, step=21)


def _hot_panel(c: Canvas) -> None:
    h = _g("hot_key")
    t = _g("triggers")["hot_spot"]
    sp = h["split"]
    zone(c, 910, 780, 1780, 1290, "4. A celebrity key and a jumpy policy (hot_key.json, triggers.json)", "purple")
    det = h["detection"]["hot"]
    _para(c, 930, 818, f"A Space-Saving counter of {h['detection']['counter_slots']} slots finds "
                       + " and ".join(f"{d['key']} (at least {d['share_pct']:.1f}%)" for d in det)
                       + f" in {h['detection']['requests']:,} requests.", 830, 15, step=21)
    _para(c, 930, 870, f"{int(sp['hot_share'] * 100)}% of traffic on one counter, {sp['nodes']} nodes. Busiest node "
                       "over the mean, by number of sub-keys:", 830, 15, step=21)
    rows = [r for r in sp["rows"] if not r["cached_reads"]]
    cached = {r["parts"]: r for r in sp["rows"] if r["cached_reads"]}
    y = 920
    for r in rows:
        p = r["parts"]
        c.text(930, y + 8, f"{p} part{'s' if p > 1 else ''}", 14)
        _bar(c, 1020, y, 130 * r["max_over_mean"], 16, "red" if r["max_over_mean"] > 2 else "amber",
             f"{r['max_over_mean']:.2f}x, {r['store_requests_per_request']:.2f} store calls per request", 13)
        cr = cached[p]
        _bar(c, 1020, y + 18, 130 * cr["max_over_mean"], 16, "blue",
             f"{cr['max_over_mean']:.2f}x with the sum cached 100 ms", 13)
        y += 44
    n = t["noise_only_30_windows"]
    wo, wi = n["without_hysteresis"], n["with_hysteresis"]
    y += 8
    y = _para(c, 930, y, "Hot-spot policy over 30 windows of pure noise (each partition 100 to 299 requests):",
              830, 15, step=21)
    y += 4
    _bar(c, 930, y, 30 * wo["actions"], 22, "red", f"no hysteresis: {wo['actions']} moves, "
                                                  f"{wo['same_partition_again_within_3_windows']} back within 3 windows", 14)
    _bar(c, 930, y + 30, 30 * wi["actions"], 22, "green",
         f"threshold {wi['threshold']}, gain {int(wi['min_gain'] * 100)}%, cooldown {wi['cooldown_windows']}: "
         f"{wi['actions']} moves", 14)


def algorithms() -> Canvas:
    c = Canvas(1380, "Partitioning and rebalancing: placement, online moves, ranges, hot keys",
               "Numbers from scalability/partitioning-rebalancing/tests/regression/golden/ (deterministic, seeded).")
    _schemes_panel(c)
    _move_panel(c)
    _range_panel(c)
    _hot_panel(c)
    legend(c, [("green", "close to ideal / accepted"), ("amber", "uneven / frozen / hot"), ("red", "costly or lost"),
               ("blue", "comparison"), ("teal", "move steps")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
CONFIG_KIND = {"mod-N placement, throttled": "amber", "minimal moves, unthrottled": "red",
               "minimal moves, throttled 32 MiB/s": "blue", "throttled, flip NOT fenced (bug)": "purple"}


def _timeline_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    w = lt["workload"]
    zone(c, 20, 140, 1780, 680, f"1. p99 latency in each second (successful requests only), {w['rate_per_s']:,} req/s "
                              "(loadtest.json, log scale)", "blue")
    x0, x1, y0, y1 = 120, 1740, 200, 600
    secs = w["duration_s"]

    def px(t, ms):
        lo, hi = math.log10(1), math.log10(1000)
        v = (math.log10(max(ms, 1)) - lo) / (hi - lo)
        return (x0 + (x1 - x0) * t / secs, y1 - (y1 - y0) * v)

    a, b = px(w["node_added_at_s"], 1)[0], px(w["node_added_at_s"] + 5, 1)[0]
    c.rect(a, y0, b, y1, 0, SHADE)
    c.text(a + 8, y0 + 8, f"n5 joins at {w['node_added_at_s']} s", 14, color=PAL["amber"][0])
    a, b = px(w["node_killed_at_s"], 1)[0], px(w["node_killed_at_s"] + 4, 1)[0]
    c.rect(a, y0, b, y1, 0, SHADE_RED)
    c.text(a + 8, y0 + 8, f"{w['node_killed']} dies at {w['node_killed_at_s']} s", 14, color=PAL["red"][0])
    for v in (1, 10, 100, 1000):
        _, y = px(0, v)
        c.line([(x0, y), (x1, y)], GRID, 1.2)
        c.text(x0 - 10, y - line_height(13) / 2, f"{v} ms", 13, color=QUIET, anchor="r")
    for t in range(0, secs + 1, 10):
        x, _ = px(t, 1)
        c.text(x, y1 + 10, f"{t} s", 13, color=QUIET, anchor="m")
    c.line([(x0, y0), (x0, y1), (x1, y1)], EDGE, 1.8)
    for r in lt["reports"]:
        if r["name"] not in CONFIG_KIND or "NOT fenced" in r["name"]:
            continue
        pts = [px(i + 0.5, v) for i, v in enumerate(r["p99_by_second_ms"])]
        c.line(pts, PAL[CONFIG_KIND[r["name"]]][0], 2.6)
    un = next(r for r in lt["reports"] if r["name"] == "minimal moves, unthrottled")
    th = next(r for r in lt["reports"] if r["name"] == "minimal moves, throttled 32 MiB/s")
    peak = un["p99_by_second_ms"][w["node_added_at_s"]]
    x, y = px(w["node_added_at_s"] + 0.5, peak)
    c.text(x + 40, y - 10, f"unthrottled: p99 {peak:.0f} ms while {un['add_moves']} moves copy at full speed", 14,
           color=PAL["red"][0])
    crash = th["p99_by_second_ms"][w["node_killed_at_s"] + 2]
    x, y = px(w["node_killed_at_s"] + 2.5, crash)
    c.text(x + 40, y + 2, f"{crash:.0f} ms: requests to {w['node_killed']}'s partitions wait for the 3 s "
                         "failure timeout", 14, color=PAL["red"][0])
    errs = sum(th["errors_by_second"])
    join_errs = sum(un["errors_by_second"][:w["node_killed_at_s"]])
    c.text(x0, y1 + 36, f"Every configuration fails about {th['error_pct']:.1f}% of requests ({errs:,} of "
                        f"{th['requests']:,} throttled) in seconds {w['node_killed_at_s']} to "
                        f"{w['node_killed_at_s'] + 3}: the crash, before detection. The join costs {join_errs} errors "
                        "unthrottled, none throttled.", 15, color=QUIET)


def _table_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    zone(c, 20, 700, 1180, 1090, "2. Four configurations, same requests (loadtest.json)", "amber")
    cols = [(40, "configuration", "l"), (520, "p99", "r"), (640, "p99 join", "r"), (780, "join moves", "r"),
            (900, "join s", "r"), (1030, "freeze ms", "r"), (1160, "lost writes", "r")]
    y = 745
    for x, h, an in cols:
        c.text(x, y, h, 15, bold=True, anchor=an)
    for r in lt["reports"]:
        y += 44
        kind = CONFIG_KIND[r["name"]]
        c.rect(40, y + 2, 58, y + 20, 4, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(68, y, r["name"], 15)
        vals = [f"{r['p99_ms']:.1f} ms", f"{r['p99_during_add_ms']:.1f} ms",
                f"{r['add_moves']} ({r['add_mib']:.0f} MiB)", f"{r['add_rebalance_s']:.1f}",
                f"{r['max_freeze_ms']:.1f}", str(r["lost_writes"])]
        for (x, _, an), v in zip(cols[1:], vals):
            bad = (v == str(r["lost_writes"]) and r["lost_writes"] > 0)
            c.text(x, y, v, 15, anchor=an, color=PAL["red"][0] if bad else QUIET, bold=bad)
    th = next(r for r in lt["reports"] if r["name"] == "minimal moves, throttled 32 MiB/s")
    y += 54
    y = _para(c, 40, y, f"Crash of {lt['workload']['node_killed']}: {th['promotions']} followers promoted, "
                        f"{th['failure_moves']} replicas re-made ({th['failure_mib']:.0f} MiB) in "
                        f"{th['failure_recovery_s']:.1f} s when throttled. The unfenced flip looks as good or "
                        f"better, and loses {lt['reports'][3]['lost_writes']} acknowledged writes, with "
                        f"{lt['reports'][3]['stale_reads']} stale reads.", 1120, 15, step=21)
    mn = next(r for r in lt["reports"] if r["name"] == "mod-N placement, throttled")
    _para(c, 40, y + 6, f"Mod N reassigns most partitions ({mn['add_moves']} moves instead of {th['add_moves']}), so its "
                        f"rebalance takes {mn['add_rebalance_s'] / th['add_rebalance_s']:.1f}x as long and copies "
                        f"{mn['add_mib'] / th['add_mib']:.1f}x the bytes.", 1120, 15, step=21)


def _fanout_panel(c: Canvas) -> None:
    ix = _g("indexes_and_cross_partition")
    zone(c, 1200, 700, 1780, 1090, "3. Fan-out cost (indexes_and_cross_partition.json)", "purple", size=17)
    _para(c, 1220, 740, "p99 of a query that asks N partitions and waits for all (1% of partition calls stall "
                        "50 ms):", 540, 15, step=21)
    y = 800
    for r in ix["scatter_gather"]["rows"]:
        c.text(1220, y + 3, f"{r['partitions_asked']} asked", 14)
        _bar(c, 1320, y, 4 * r["p99_ms"], 22, "red" if r["p99_ms"] > 20 else "green", f"{r['p99_ms']:.1f} ms", 13)
        y += 34
    tx = {(r["keys"], r["hash_tag"]): r for r in ix["transactions"]["rows"]}
    t4, t4t = tx[(4, False)], tx[(4, True)]
    y = _para(c, 1220, y + 14, f"A 4-key transaction over {ix['transactions']['partitions']} partitions touches "
                               f"{t4['mean_partitions']:.1f} of them: {t4['mean_messages']:.0f} messages and 2 round "
                               f"trips (two-phase commit). With a hash tag: 1 partition, "
                               f"{t4t['mean_messages']:.0f} messages.", 540, 15, step=21)
    sc = ix["scan_100_consecutive_keys"]
    _para(c, 1220, y + 8, f"Scanning 100 consecutive keys: {sc['hash_partitions_touched_of_64']} of 64 hash "
                          f"partitions, or {sc['range_partitions_touched']} range.", 540, 15, step=21)


def scaling() -> Canvas:
    c = Canvas(1180, "Partitioning and rebalancing at scale: a node joins at 20 s, a node dies at 40 s",
               "Virtual clock, seed 42, 60 s of traffic, 20,000 keys of 16 KiB on 4 nodes. Numbers from "
               "scalability/partitioning-rebalancing/tests/regression/golden/.")
    _timeline_panel(c)
    _table_panel(c)
    _fanout_panel(c)
    legend(c, [("blue", "fewest moves, throttled"), ("red", "unthrottled / slow"), ("amber", "mod N placement"),
               ("purple", "unfenced flip (bug)"), ("green", "fine")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

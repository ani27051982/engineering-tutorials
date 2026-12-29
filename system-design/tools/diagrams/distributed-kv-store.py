"""Diagrams for system-design/distributed-kv-store (Rust).

architecture: the HTTP front end, the coordinator, the ring, five simulated
nodes with their data and hints, and the two repairs that run on request
(hinted handoff and Merkle anti-entropy).

algorithms: the small ring and its preference lists (ring.json), the quorum
freshness and availability grids (quorum.json), node balance and keys moved by
adding a node (ring.json), the shopping-cart vector-clock trace
(vector_clocks.json), the Merkle depth trade-off (anti_entropy.json) and the
three failure stories (hinted_handoff.json, read_repair.json, quorum.json).
Every number is read from the golden files; ring positions are the u64 points
in ring.json divided by 2^64, the same space ring.rs uses.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, WHITE, Canvas, arc, box, chip, golden, legend, ring_label, \
    ring_point, wrap, zone

PATTERN = "distributed-kv-store"
COLORS = {"a": "blue", "b": "amber", "c": "purple", "d": "teal", "e": "gray"}


def architecture() -> Canvas:
    c = Canvas(920, "Distributed key-value store: a Dynamo-style cluster in one process",
               "distributed-kv-store/ (Rust, std only). Five simulated nodes; failures are injected, "
               "the HTTP front end is std::net::TcpListener.")
    client = box(c, 20, 200, 195, 320, "Client", ["curl / tests", "X-Context"], "gray")
    zone(c, 250, 150, 690, 800, "kvserver  (cmd/kvserver, server.rs)", "blue")
    http = box(c, 270, 205, 670, 315, "http::Server", ["a thread each, at most 256"], "blue")
    svc = box(c, 270, 390, 670, 630, "KvService", ["GET / PUT / DELETE /kv/<key>",
                                                    "GET /ring/<key>, GET /nodes",
                                                    "POST /admin/fail | recover | ...",
                                                    "POST /admin/handoff | anti-entropy",
                                                    "context = clock with dots"], "blue")
    c.text(272, 680, "503 when fewer than W replicas ack", 17, color=PAL["red"][0])
    c.text(272, 706, "or fewer than R replicas answer.", 17, color=PAL["red"][0])
    for i, s in enumerate(wrap("Siblings come back as a JSON list; the client merges them and writes back with the "
                               "context it was given.", 17, 205)):
        c.text(22, 350 + i * 26, s, 17, color=QUIET)

    zone(c, 770, 150, 1780, 800, "Cluster  (cluster.rs, one Mutex)", "teal")
    coord = box(c, 795, 187, 1115, 343, "Coordinator", ["preference list: first N", "distinct nodes on the ring",
                                                        "wait for W acks / R replies"], "teal")
    ring = box(c, 795, 420, 1115, 540, "Ring  (ring.rs)", ["64 virtual nodes each", "FNV-1a + SplitMix64"], "purple")
    ae = box(c, 795, 600, 1115, 785, "Repair, on request", ["handoff(): deliver hints", "anti_entropy(): Merkle",
                                                           "trees over shared keys;", "only between nodes that are up"],
             "green")
    zone(c, 1185, 165, 1765, 785, "5 storage nodes  (node.rs, engine.rs)", "amber")
    nodes = []
    for i, n in enumerate("abcde"):
        y0 = 215 + i * 112
        title = f"node {n}" + ("  (down)" if n == "c" else "")
        nodes.append(box(c, 1255, y0, 1745, y0 + 100, title,
                         ["versions + vector clocks, hints for others"], "amber" if n != "c" else "red",
                         title_size=20, line_size=17))
    c.arrow([(client.x1, http.cy), (http.x0, http.cy)])
    c.arrow([(http.cx, http.y1), (svc.cx, svc.y0)])
    c.arrow([(svc.x1, 450), (730, 450), (730, coord.cy), (coord.x0, coord.cy)], "get, put",
            at=(730, 358), label_size=16)
    c.arrow([(svc.x1, 560), (730, 560), (730, ae.cy), (ae.x0, ae.cy)], "admin", at=(730, 626), label_size=16)
    c.arrow([(coord.cx, coord.y1), (ring.cx, ring.y0)])
    c.text(coord.cx + 14, 370, "walk", 17, color=QUIET)
    for b in nodes:
        c.arrow([(coord.x1, coord.cy), (1220, coord.cy), (1220, b.cy), (b.x0, b.cy)])
    c.arrow([(ae.x1, ae.cy), (1185, ae.cy)], dash=True)
    legend(c, [("gray", "client"), ("blue", "HTTP layer"), ("teal", "coordinator"), ("purple", "ring"),
               ("green", "repair"), ("amber", "storage node"), ("red", "failed node"), ("arrow", "request / replication"),
               ("dash", "hints, anti-entropy")])
    return c


def algorithms() -> Canvas:
    c = Canvas(1634, "Distributed key-value store: placement, quorums, versions and repair",
               "Read from tests/regression/golden: ring.json, quorum.json, vector_clocks.json, anti_entropy.json, "
               "hinted_handoff.json and read_repair.json.")
    ring = golden(PATTERN, "ring.json")
    quorum = golden(PATTERN, "quorum.json")

    # 1. Small ring ----------------------------------------------------------------------
    small = ring["small_ring"]
    zone(c, 20, 140, 600, 780, f"1. Ring: {len(small['nodes'])} nodes x {small['vnodes']} virtual nodes, "
                               f"N = {small['n']}", "purple")
    cx, cy, r = 310, 420, 165
    c.circle(cx, cy, r, None, (203, 208, 216), 4)
    placed = []
    points = [(int(p["point"]) / 2**64, p["node"]) for p in small["points"]]
    for k in small["keys"]:
        f0 = int(k["point"]) / 2**64
        first = next((f for f, n in points if f >= f0), points[0][0] + 1)
        owner = k["preference_list"][0]
        # Highlight the clockwise walk on the ring itself; add an arrow inside it when the walk is long
        # enough for the head not to swamp it.
        c.line(arc(cx, cy, r, f0, first), PAL[COLORS[owner]][0], 7)
        if first - f0 > 0.06:
            c.arrow(arc(cx, cy, r - 24, f0, first), color=PAL[COLORS[owner]][0], sw=3)
        # The key's marker stands outside the ring, so a node at almost the same position cannot hide it.
        c.line([ring_point(cx, cy, r, f0), ring_point(cx, cy, r + 26, f0)], INK, 2)
        c.circle(*ring_point(cx, cy, r + 26, f0), 8, WHITE, INK, 3)
        ring_label(c, cx, cy, r + 38, f0, k["key"], 17, placed, bold=True)
    for f, n in points:
        c.circle(*ring_point(cx, cy, r, f), 11, PAL[COLORS[n]][0])
    c.text_c(cx, cy - 14, "2^64 points; a key", 17, color=QUIET)
    c.text_c(cx, cy + 12, "walks clockwise", 17, color=QUIET)
    y = 646
    for k in small["keys"]:
        c.text(44, y, k["key"], 17, mono=True)
        x = 150
        for i, n in enumerate(k["preference_list"]):
            ch = chip(c, x, y - 5, n, COLORS[n], size=16, h=30, bold=True)
            x = ch.x1 + 8
        c.text(x + 6, y, "first stop, then the next distinct node", 15, color=QUIET)
        y += 40
    lx = 44
    for n in small["nodes"]:
        c.circle(lx + 8, 190, 9, PAL[COLORS[n]][0])
        lx = c.text(lx + 24, 179, f"node {n}", 16, color=QUIET)[2] + 22
    c.circle(lx + 8, 190, 8, WHITE, INK, 3)
    c.text(lx + 24, 179, "key", 16, color=QUIET)

    # 2. Quorums ---------------------------------------------------------------------------
    fr = quorum["freshness_strict_quorum"]
    n = fr[0]["n"]
    zone(c, 620, 140, 1180, 780, f"2. Quorums with N = {n} (quorum.json)", "teal")
    c.text(640, 180, "Freshness: write v2 to W replicas, read R", 17, bold=True)
    gx, gy, cw, chh = 760, 240, 130, 52
    for j in range(3):
        c.text_c(gx + j * cw + cw / 2, gy - 18, f"W = {j + 1}", 16, bold=True)
    for i in range(3):
        c.text_c(gx - 50, gy + i * chh + chh / 2, f"R = {i + 1}", 16, bold=True)
        for j in range(3):
            row = next(x for x in fr if x["r"] == i + 1 and x["w"] == j + 1)
            kind = "green" if row["fresh"] else "red"
            stroke, fill = PAL[kind]
            x0, y0 = gx + j * cw + 4, gy + i * chh + 4
            c.rect(x0, y0, x0 + cw - 8, y0 + chh - 8, 8, fill, stroke, 2)
            c.text_c(x0 + (cw - 8) / 2, y0 + (chh - 8) / 2, ("fresh " if row["fresh"] else "stale ")
                     + row["read_returned"][0], 16, bold=not row["fresh"])
    c.text(640, 410, f"Fresh in exactly the cells where R + W > {n}.", 16, color=QUIET)

    av = quorum["availability_with_hinted_handoff"]
    c.text(640, 470, "Availability: replicas of the key down", 17, bold=True)
    gy2 = 530
    for j in range(3):
        c.text_c(gx + j * cw + cw / 2, gy2 - 18, f"{j} down", 16, bold=True)
    for i in range(3):
        c.text_c(gx - 50, gy2 + i * chh + chh / 2, f"R = {i + 1}", 16, bold=True)
        for j in range(3):
            row = next(x for x in av if x["r"] == i + 1 and x["replicas_down"] == j)
            kind = "green" if row["read_ok"] else "red"
            stroke, fill = PAL[kind]
            x0, y0 = gx + j * cw + 4, gy2 + i * chh + 4
            c.rect(x0, y0, x0 + cw - 8, y0 + chh - 8, 8, fill, stroke, 2)
            c.text_c(x0 + (cw - 8) / 2, y0 + (chh - 8) / 2, "read ok" if row["read_ok"] else "503", 16,
                     bold=not row["read_ok"])
    writes_ok = all(x["write_ok"] for x in av)
    c.text(640, 700, "Writes: " + ("every W succeeds, because stand-ins" if writes_ok else "some fail"), 16,
           color=QUIET)
    c.text(640, 724, "take hints for the nodes that are down.", 16, color=QUIET)

    # 3. Balance and growth ---------------------------------------------------------------------
    zone(c, 1200, 140, 1780, 780, "3. Balance and growth (ring.json, 10,000 keys)", "purple")
    c.text(1220, 180, "Busiest node as % of the mean, 5 nodes", 17, bold=True)
    bal = ring["balance_10000_keys"]
    mx = max(b["max_over_mean_pct"] for b in bal)
    for i, b in enumerate(bal):
        y = 226 + i * 56
        c.text(1220, y + 5, f"{b['vnodes']} vnode" + ("s" if b["vnodes"] > 1 else ""), 16, bold=True)
        w = 330 * b["max_over_mean_pct"] / mx
        kind = "green" if b["max_over_mean_pct"] <= 110 else "amber"
        stroke, fill = PAL[kind]
        c.rect(1350, y, 1350 + w, y + 32, 6, fill, stroke, 2)
        c.text(1360 + w, y + 5, f"{b['max_over_mean_pct']}%", 16, color=QUIET)
    c.text(1220, 456, "min / max keys per node:", 16, color=QUIET)
    c.text(1220, 480, ", ".join(f"{b['vnodes']}: {b['min']:,} / {b['max']:,}" for b in bal[:2]), 15,
           color=QUIET)
    c.text(1220, 502, ", ".join(f"{b['vnodes']}: {b['min']:,} / {b['max']:,}" for b in bal[2:]), 15,
           color=QUIET)
    add = ring["add_sixth_node"]
    c.text(1220, 556, f"Keys that move when a 6th node joins", 17, bold=True)
    rows = [("hash % N", add["moved_hash_mod_n"], "red"), ("ring", add["moved_consistent_hash"], "green")]
    for i, (label, v, kind) in enumerate(rows):
        y = 600 + i * 56
        c.text(1220, y + 5, label, 16, bold=True)
        w = 330 * v / add["keys"]
        stroke, fill = PAL[kind]
        c.rect(1350, y, 1350 + w, y + 32, 6, fill, stroke, 2)
        c.text(1360 + w, y + 5, f"{v:,}", 16, color=QUIET)
    c.text(1220, 720, f"On the ring all {add['moved_consistent_hash']:,} go to the new node;", 16, color=QUIET)
    c.text(1220, 744, f"{add['moved_to_other_nodes']} keys move between old nodes.", 16, color=QUIET)

    # 4. Vector clocks -----------------------------------------------------------------------------
    vc = golden(PATTERN, "vector_clocks.json")
    steps = vc["steps"]
    zone(c, 20, 800, 890, 1240, f"4. Vector clocks: two clients edit {vc['key']} (vector_clocks.json)", "amber")
    milk = steps[0]["write"]["clock"]
    eggs = steps[2]["write"]["clock"]
    bread = steps[3]["write"]["clock"]
    merged = steps[5]["write"]["clock"]
    sib = steps[4]["read"]["values"]
    final = steps[6]["read"]["values"][0]
    b0 = box(c, 40, 900, 230, 990, "milk", [milk], "gray", title_size=19, line_size=17, mono=True)
    b1 = box(c, 300, 850, 540, 940, "milk,eggs", [eggs + "  via c"], "amber", title_size=19, line_size=17, mono=True)
    b2 = box(c, 300, 960, 540, 1050, "milk,bread", [bread + "  via d"], "purple", title_size=19, line_size=17,
             mono=True)
    b3 = box(c, 630, 900, 870, 990, final, [merged], "green", title_size=19, line_size=17, mono=True)
    c.arrow([(b0.x1, b0.cy), (265, b0.cy), (265, b1.cy), (b1.x0, b1.cy)])
    c.arrow([(b0.x1, b0.cy), (265, b0.cy), (265, b2.cy), (b2.x0, b2.cy)])
    c.arrow([(b1.x1, b1.cy), (585, b1.cy), (585, b3.cy), (b3.x0, b3.cy)])
    c.arrow([(b2.x1, b2.cy), (585, b2.cy), (585, b3.cy), (b3.x0, b3.cy)])
    c.text_c(585, 1078, f"{vc['eggs_vs_bread']}: a read returns {len(sib)} siblings", 16, color=PAL["red"][0])
    y = 1110
    for line in wrap("Neither clock descends the other, so both versions are kept. The client merges the carts and "
                     f"writes with context {steps[4]['read']['context']}; coordinator c raises its own counter, giving "
                     f"{merged}, which descends both siblings and replaces them.", 16, 830):
        c.text(40, y, line, 16, color=QUIET)
        y += 23

    # 5. Merkle trees -----------------------------------------------------------------------------
    ae = golden(PATTERN, "anti_entropy.json")
    zone(c, 910, 800, 1780, 1240, f"5. Merkle anti-entropy: {ae['keys']:,} keys, {ae['updates']} updates, "
                                  f"{ae['updates_missed_by_c']} missed by c", "green")
    trade = ae["leaf_count_trade_off_a_vs_c"]
    shared = trade[0]["shared_keys"]
    c.text(930, 844, f"Nodes a and c share {shared} keys. Tree depth against work:", 17, bold=True)
    hx, kx = 1150, 1480
    c.text_c(hx + 120, 880, "hashes compared", 16, bold=True)
    c.text_c(kx + 120, 880, "keys in differing leaves", 16, bold=True)
    mh = max(t["hashes_compared"] for t in trade)
    for i, t in enumerate(trade):
        y = 910 + i * 46
        c.text(930, y + 4, f"depth {t['depth']} ({t['leaves']} leaves)", 16, bold=True)
        for x0, v, top, kind in [(hx, t["hashes_compared"], mh, "teal"),
                                 (kx, t["keys_in_differing_leaves"], shared, "amber")]:
            w = 210 * v / top
            stroke, fill = PAL[kind]
            c.rect(x0, y, x0 + w, y + 30, 6, fill, stroke, 2)
            c.text(x0 + w + 8, y + 4, f"{v:,}", 16, color=QUIET)
    fs, ss = ae["first_sweep"], ae["second_sweep"]
    wd = ae["wiped_node"]
    y = 1110
    for line in [f"Every pair at depth {ae['merkle_depth']}: {fs['hashes_compared']} hashes compared, "
                 f"{fs['keys_in_differing_leaves']} of {fs['shared_keys']:,} shared keys looked at,",
                 f"{fs['distinct_keys_repaired']} keys repaired. A second sweep: {ss['hashes_compared']} hashes "
                 f"for {ss['pairs']} pairs (roots equal).",
                 f"Node {wd['node']} wiped: the sweep sends back {wd['keys_sent']} keys "
                 f"({wd['keys_before']} before, {wd['keys_after_sweep']} after)."]:
        c.text(930, y, line, 16, color=QUIET)
        y += 25

    # 6. Failures -----------------------------------------------------------------------------------
    hh = golden(PATTERN, "hinted_handoff.json")
    rr = golden(PATTERN, "read_repair.json")
    sq = quorum["sloppy_quorum"]
    zone(c, 20, 1260, 1780, 1520, "6. Three failure stories (hinted_handoff.json, read_repair.json, quorum.json)",
         "red")
    hint = hh["write"]["hinted"][0]
    stories = [
        (f"Hinted handoff, {hh['key']}", [
            (f"{hh['failed']} down; write acked by " + ", ".join(hh["write"]["written"]), "red"),
            (f"{hint['holder']} keeps a hint for {hint['for']}", "amber"),
            (f"{hh['failed']} back: handoff {hint['holder']} -> {hint['for']}", "green"),
            (f"{hh['failed']} holds " + ", ".join(hh["replica_after_handoff"]), "green")]),
        (f"Read repair, {rr['key']}", [
            (f"write {rr['write_v2']['clock']} misses {rr['missed_the_write']}", "red"),
            (f"{rr['missed_the_write']} still holds " + ", ".join(rr["stale_replica_before"]), "amber"),
            ("read: " + ", ".join(rr["first_read"]["answered_by"]) + " answer "
             + ", ".join(rr["first_read"]["values"]), "teal"),
            ("repaired: " + ", ".join(rr["first_read"]["repaired"]) + "; 2nd read repairs none", "green")]),
        (f"Sloppy quorum, key {quorum['key']}, W = {sq['w']}", [
            (", ".join(sq["down_during_write"]) + " down; " + sq["write"]["coordinator"] + " writes "
             + sq["write"]["clock"], "red"),
            ("hints " + ", ".join(f"{h['holder']}->{h['for']}" for h in sq["write"]["hinted"]), "amber"),
            ("read before handoff: " + ", ".join(sq["read_before_handoff"]["values"]) + " (stale)", "red"),
            ("after handoff: " + ", ".join(sq["read_after_handoff"]["values"]), "green")])]
    for i, (title, chips) in enumerate(stories):
        y = 1306 + i * 70
        c.text(40, y + 6, title, 17, bold=True)
        x, prev = 390, None
        for s, kind in chips:
            ch = chip(c, x, y, s, kind, size=15, h=34)
            if prev:
                c.arrow([(prev.x1, prev.cy), (ch.x0, ch.cy)])
            prev, x = ch, ch.x1 + 34
        if x - 34 > 1760:
            c.problems.append(f"story {title!r} too wide ({round(x)})")
    legend(c, [("blue", "node a"), ("amber", "node b / hint, old copy or skew"),
               ("purple", "node c / concurrent sibling"), ("teal", "quorum read / hash work"),
               ("green", "fresh / repaired / merged"), ("red", "stale / failed / 503"), ("gray", "first version"),
               ("arrow", "next step"), ("arrow-blue", "a key's walk to node a")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

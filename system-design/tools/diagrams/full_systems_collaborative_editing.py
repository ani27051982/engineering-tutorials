"""Diagrams of system-design/full-systems/collaborative-editing (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
full-systems/collaborative-editing/tests/regression/golden/*.json, so the
images show what the lesson code produced (OT transform and the divergence
bug, the client state machine, the RGA CRDT and its garbage collection, the
op log with snapshots and compaction, the viral document under five designs,
partitioning with rebalancing, and OT against the CRDT on the same traces).

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "full-systems/collaborative-editing"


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
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _ms(x):
    return f"{x / 1000:.1f} s" if x >= 1000 else f"{x:.0f} ms"


def _count(x):
    if x >= 1_000_000:
        return f"{x / 1_000_000:.1f} M"
    if x >= 10_000:
        return f"{x / 1000:.0f} k"
    return f"{x:,.0f}"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1110, "Collaborative editing: one owner per document, an op log, a relay for viewers",
               "full-systems/collaborative-editing/ (Go, standard library). Editors send operations to the document's "
               "owner, which orders them; viewers read a cached view.")
    zone(c, 20, 130, 330, 820, "Clients", "gray")
    ed = box(c, 40, 180, 310, 400, "Editor (OT client)", ["applies own edit at once", "1 op in flight, rest buffered",
                                                          "transforms remote ops", "undo stack per user",
                                                          "cursor: 100 ms throttle"], "blue", title_size=19, line_size=15)
    cr = box(c, 40, 430, 310, 580, "Editor (CRDT mode)", ["RGA replica, unique IDs", "no central order needed",
                                                          "works peer to peer"], "teal", title_size=19, line_size=15)
    vw = box(c, 40, 610, 310, 790, "Viewer", ["read-only role", "long-polls the view", "one text per tick,",
                                              "never each op"], "gray", title_size=19, line_size=15)

    gw = box(c, 380, 180, 640, 580, "API / router", ["X-User, X-Request-Id", "route by document id:", "lease holder, else",
                                                     "rendezvous hash", "+ pins (rebalance)", "503 + Retry-After", "during failover",
                                                     "JSON log per request"], "amber", title_size=19, line_size=15)
    zone(c, 690, 130, 1240, 600, "Document servers (node.go, document.go)", "blue")
    n1 = box(c, 715, 180, 1215, 400, "n1: owner of 'welcome' (lease epoch 3)",
             ["role check on EVERY op (viewer, commenter, editor)", "dedupe (client, seq), transform past newer revisions",
              "append to the log, THEN acknowledge", "broadcast batch every 50 ms (ops + cursors)",
              "snapshot every N revs, compact the log"], "blue", title_size=18, line_size=15)
    box(c, 715, 430, 950, 580, "n2", ["owns other docs", "takes over 'welcome'", "when its lease expires"], "blue",
        title_size=18, line_size=15)
    box(c, 980, 430, 1215, 580, "n3", ["owns other docs", "hot doc: alone here", "after rebalancing"], "blue",
        title_size=18, line_size=15)

    zone(c, 1290, 130, 1780, 820, "Durable state (store.go, lease.go)", "purple")
    lg = box(c, 1310, 180, 1760, 340, "Op log + snapshots", ["append only if rev = last + 1", "and lease epoch >= newest seen",
                                                           "(fencing: a paused old owner is refused)",
                                                           "load = newest snapshot + tail"], "purple", title_size=19,
             line_size=15)
    ls = box(c, 1310, 370, 1760, 490, "Lease table", ["one owner per document, 2 s TTL", "renewed every tick; new owner",
                                                       "only after expiry, epoch + 1"], "purple", title_size=19,
             line_size=15)
    acl = box(c, 1310, 520, 1760, 620, "ACL store", ["roles per document; owner shares", "change invalidates role caches"],
              "purple", title_size=19, line_size=15)
    rl = box(c, 1310, 650, 1760, 790, "Relay tier (viewer cache)", ["owner publishes the text once per tick",
                                                                    "10,000 viewers read here, not the owner",
                                                                    "keeps serving during failover"], "green",
             title_size=19, line_size=15)

    c.arrow([(ed.x1, 250), (gw.x0, 250)], "POST ops", at=(345, 228), label_size=14)
    c.arrow([(gw.x0, 330), (ed.x1, 330)], "SSE / long-poll", at=(345, 352), label_size=14)
    c.arrow([(cr.x1, 505), (gw.x0, 505)], "/crdt relay", at=(345, 483), label_size=14)
    c.arrow([(gw.x1, 290), (n1.x0, 290)])
    c.arrow([(n1.x1, 250), (lg.x0, 250)], "append", at=(1252, 228), label_size=14)
    c.arrow([(n1.x1, 330), (1250, 330), (1250, 430), (ls.x0, 430)], "renew", at=(1250, 395), label_size=14)
    c.arrow([(n1.x1, 380), (1275, 380), (1275, 570), (acl.x0, 570)], dash=True)
    c.text(1150, 612, "owners", 14, color=QUIET)
    c.arrow([(1140, 600), (1140, 720), (rl.x0, 720)], "publish view", at=(1215, 700), label_size=14)
    c.arrow([(rl.x0, 760), (vw.x1, 760)], "GET /view (long-poll)", at=(800, 760), label_size=14)
    c.arrow([(832, n1.y1), (832, 430)], dash=True)
    c.text(845, 405, "takeover", 14, color=QUIET, bg=WHITE)

    zone(c, 20, 850, 900, 1030, "Observability", "green")
    box(c, 40, 895, 470, 1015, "GET /metrics", ["ops by outcome, op latency,", "failovers, presence coalesced,",
                                                "docs open per node, node up"], "green", title_size=18, line_size=15)
    box(c, 490, 895, 880, 1015, "JSON request log", ["request id, route, doc,", "user, node, status, ms"], "green",
        title_size=18, line_size=15)
    zone(c, 930, 850, 1780, 1030, "Admin (drives the failure drills)", "red")
    box(c, 950, 895, 1360, 1015, "POST /admin/crash, /restart", ["memory lost; lease left", "to expire, then failover"],
        "red", title_size=17, line_size=15)
    box(c, 1380, 895, 1760, 1015, "POST /admin/move", ["planned handover: flush,", "snapshot, release lease"], "red",
        title_size=17, line_size=15)
    legend(c, [("blue", "OT path"), ("teal", "CRDT path"), ("amber", "router"), ("purple", "durable state"),
               ("green", "viewers / observability"), ("red", "failure drills"), ("arrow", "request / data"),
               ("dash", "control")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _ot_panel(c: Canvas) -> None:
    g = _g("ot_transform")
    zone(c, 20, 130, 890, 640, "1. OT: transform the later op past the earlier (ot_transform.json)", "blue")
    y = 172
    for p in g["pairs"]:
        ok = p["converged"]
        c.text(40, y, p["case"], 16, bold=True)
        y += 26
        c.text(40, y, f"doc {p['doc']!r}", 15, mono=True)
        c.text(200, y, f"alice {p['alice_op']}", 15, mono=True)
        c.text(470, y, f"bob {p['bob_op']}", 15, mono=True)
        y += 24
        c.text(40, y, f"alice sees {p['alice_site']!r}", 15, mono=True)
        c.text(330, y, f"bob sees {p['bob_site']!r}", 15, mono=True)
        chip(c, 620, y - 6, "converged" if ok else "DIVERGED", "green" if ok else "red", 14, h=28)
        y += 38
    good, bad = g["tp1_correct_transform"], g["tp1_broken_transform"]
    y = _para(c, 40, y, f"TP1 property test on {good['random_pairs']:,} random pairs (docs up to "
                        f"{good['max_doc_chars']} chars): the correct transform never diverged; the broken one, which lets "
                        f"the other side win every tie, diverged {bad['diverged']:,} times. Smallest case: "
                        f"{bad['first_counterexample']['a']} vs {bad['first_counterexample']['b']} on an empty doc gives "
                        f"{bad['first_counterexample']['site_a_text']!r} and {bad['first_counterexample']['site_b_text']!r}.",
              830, 15, step=21)
    r = g["random_editing_4_clients"]
    _para(c, 40, y + 6, f"4 real clients and the server, random delivery: {r['converged_seeds']} of {r['seeds']} seeds "
                        f"converged ({r['server_revisions']:,} revisions).", 830, 15, step=21)


def _client_panel(c: Canvas) -> None:
    g = _g("ot_transform")
    zone(c, 910, 130, 1780, 640, "2. The client: one op in flight (client_state_machine)", "teal")
    s1 = chip(c, 940, 206, "synchronized", "green", 16)
    s2 = chip(c, 1230, 206, "awaiting-confirm", "blue", 16)
    s3 = chip(c, 1520, 206, "awaiting-with-buffer", "amber", 16)
    c.arrow([(s1.x1, 216), (s2.x0, 216)], "edit: send", at=(1150, 190), label_size=13)
    c.arrow([(s2.x1, 216), (s3.x0, 216)], "edit: buffer", at=(1445, 190), label_size=13)
    c.arrow([(s2.x0, 232), (s1.x1, 232)], "ack", at=(1150, 256), label_size=13)
    c.arrow([(1640, s3.y1), (1640, 280), (1330, 280), (1330, s2.y1)], "ack: send buffer", at=(1485, 280), label_size=13)
    y = 310
    for h, x in [("event", 930), ("state after", 1330), ("text", 1530)]:
        c.text(x, y, h, 15, bold=True)
    for st in g["client_state_machine"]:
        y += 30
        c.text(930, y, st["step"], 14)
        c.text(1330, y, st["state"], 14, mono=True)
        c.text(1530, y, repr(st["text"]), 14, mono=True)
        if st.get("sent"):
            y += 22
            c.text(950, y, "sends " + st["sent"], 13, mono=True, color=PAL["blue"][0])
    _para(c, 930, y + 36, "The ack is the client's own op coming back in the server's ordered stream. Remote ops "
                          "are transformed past the in-flight op and the buffer (and the undo stack), so the user's "
                          "text never waits for the network.", 830, 15, step=21)


def _crdt_panel(c: Canvas) -> None:
    g = _g("crdt_rga")
    zone(c, 20, 660, 890, 1130, "3. RGA CRDT: IDs instead of positions (crdt_rga.json)", "teal")
    # A small list with a tombstone.
    xs = 50
    for ch, ident, dead in [("x", "1A", False), ("t", "2A deleted", True), ("u", "8B", False), ("z", "3A", False)]:
        kind = "gray" if dead else "teal"
        b = box(c, xs, 700, xs + 110, 770, ch, [ident], kind, title_size=17, line_size=14)
        if xs > 50:
            c.arrow([(xs - 25, 735), (b.x0, 735)])
        xs += 135
    _para(c, 600, 700, "Each character has a unique ID (Lamport clock, site) and the ID of the character it was typed "
                       "after. Deletes leave a tombstone.", 270, 14, step=19)
    o = g["three_concurrent_inserts_into_ab"]["delivery_orders"]
    y = _para(c, 40, 790, f"x, y and z typed at once after 'a' in 'ab': all 6 delivery orders give "
                          f"{sorted(set(o.values()))[0]!r} (same origin: larger ID first).", 830, 15, step=21)
    r = g["random_editing_5_replicas"]
    w = g["concurrent_words"]
    y = _para(c, 40, y + 4, f"5 replicas, random delivery, {r['duplicate_deliveries']:,} duplicates: {r['converged_seeds']} "
                            f"of {r['seeds']} seeds converged. 4 words typed at one spot: {w['seeds_with_interleaving']} of "
                            f"{w['seeds']} seeds interleaved ({w['seed_1_text']!r}).", 830, 15, step=21)
    c.text(40, y + 10, "Tombstone GC (scripted: t < c < u)", 16, bold=True)
    y += 40
    for key, label in [("gc_safe_delivered", "safe GC"), ("gc_safe_in_flight", "safe GC, u in flight"),
                       ("gc_naive_delivered_diverges", "naive GC"), ("gc_naive_in_flight_gets_stuck", "naive GC, u in flight")]:
        s = g[key]
        t = s["final_texts"]
        c.text(40, y, label, 14)
        c.text(250, y, f"purged {s['tombstones_purged_at_alice']}", 14, mono=True)
        c.text(380, y, f"alice {t['alice']!r}  bob {t['bob']!r}", 14, mono=True)
        ok = s["converged"]
        chip(c, 760, y - 5, "ok" if ok else ("stuck" if s["ops_stuck_in_alices_buffer"] else "diverged"),
             "green" if ok else "red", 13, h=26)
        y += 32
    y = _para(c, 40, y + 2, "Naive: drop when every replica saw the delete. Safe: also wait until the tombstone's children "
                            "are stable and no buffered op names it.", 830, 14, step=19)
    md = g["metadata_2000_chars"]
    fp = md["footprint"]
    _para(c, 40, y + 12, f"Overhead for 2,000 chars ({fp['tombstones']} tombstones): {md['naive_bytes_per_visible_char']} B/char "
                       f"as plain IDs, {md['run_bytes_per_visible_char']} B/char run-length encoded, "
                       f"{md['in_memory_bytes_per_element']} B per element in memory.", 830, 14, step=19)


def _log_panel(c: Canvas) -> None:
    g = _g("persistence_history")
    s = g["storage"]
    zone(c, 910, 660, 1780, 1130, "4. Op log, snapshots, compaction (persistence_history.json)", "purple")
    x0, x1, yb = 940, 1740, 760
    ops = s["ops"]

    def X(rev):
        return x0 + (x1 - x0) * rev / ops

    c.rect(X(s["log_compacted_up_to"]), yb, X(ops), yb + 34, 6, PAL["purple"][1], PAL["purple"][0], 2)
    c.rect(x0, yb, X(s["log_compacted_up_to"]), yb + 34, 6, PAL["gray"][1], PAL["gray"][0], 1.5)
    c.text(x0, yb - 26, f"log compacted away (up to rev {s['log_compacted_up_to']})", 13, color=QUIET)
    c.text(X(ops), yb - 26, f"log kept: {s['log_entries_kept']} entries", 13, color=QUIET, anchor="r")
    for rev in s["snapshots"]:
        c.line([(X(rev), yb - 6), (X(rev), yb + 40)], PAL["blue"][0], 3)
    c.text(x0, yb + 48, "rev 0", 13, color=QUIET)
    c.text(X(ops), yb + 48, f"rev {ops}", 13, color=QUIET, anchor="r")
    c.text_c((x0 + x1) / 2, yb + 48, f"blue: snapshot every {s['snapshot_every']} revisions", 13, color=PAL["blue"][0])
    y = _para(c, 930, 840, f"{ops:,} ops, {s['avg_entry_bytes']:.0f} B per log entry. Load = {s['load_reads']}. Each "
                           f"snapshot keeps up to {s['keep_log']} revisions of log before it, for clients a little behind.",
              830, 15, step=21)
    y += 10
    c.text(930, y, "Version history: text at revision", 15, bold=True)
    y += 30
    x = 930
    for h in g["version_history"]:
        ok = h["result"] == "ok"
        lab = f"{h['rev']}: " + (f"{h['chars']:,} chars" if ok else h["result"])
        b = chip(c, x, y, lab, "green" if ok else "red", 13, h=28)
        x = b.x1 + 10
        if x > 1600:
            x, y = 930, y + 38
    y += 40
    r = g["restore"]
    y = _para(c, 930, y, f"Restore rev {r['restored_to']} is a new op (rev {r['restore_is_new_revision']}), so bob's "
                         f"concurrent edit from rev {r['bob_op_based_on']} still lands (rev {r['bob_op_landed_as']}). "
                         "History is never rewritten.", 830, 15, step=21)
    cm = g["comments"]
    _para(c, 930, y + 8, f"A comment on {cm['anchored_word']!r} at {cm['comment_pos']} is moved by every op: after two "
                         f"edits it is at {cm['pos_after_edits']}, still on {cm['anchored_word_after']!r}, also after "
                         "the document moved servers.", 830, 15, step=21)


def algorithms() -> Canvas:
    c = Canvas(1230, "How it works: OT, the client state machine, the RGA CRDT, the op log",
               "Numbers and texts read from full-systems/collaborative-editing/tests/regression/golden/.")
    _ot_panel(c)
    _client_panel(c)
    _crdt_panel(c)
    _log_panel(c)
    legend(c, [("green", "converged / ok"), ("red", "diverged / lost / 410"), ("blue", "OT / snapshot"),
               ("teal", "CRDT element"), ("gray", "tombstone / compacted"), ("purple", "kept log"), ("arrow", "transition")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _viral_panel(c: Canvas) -> None:
    g = _g("load_test_simulation")
    w = g["workload"]
    zone(c, 20, 130, 1780, 620, "1. The viral document (load_test_simulation.json, virtual clock)", "red")
    _para(c, 40, 170, f"{w['editors']} editors ({w['edits_per_s_per_editor']:.0f} edit/s and "
                      f"{w['cursor_moves_per_s_per_editor']:.0f} cursor moves/s each) and {w['viewers']:,} viewers on one "
                      f"document for {w['duration_s']:.0f} s; one-way latency {w['min_latency_ms']:.0f} to "
                      f"{w['max_latency_ms']:.0f} ms; the owner's CPU is a queue (rejects with 503 past "
                      f"{w['queue_limit_ms']:.0f} ms of work).", 1700, 15, step=21)
    heads = [("design", 40), ("op round trip p99", 520), ("owner CPU", 900), ("owner messages/s", 1170),
             ("errors, lost acked ops", 1460)]
    y = 214
    for h, x in heads:
        c.text(x, y, h, 15, bold=True)
    rows = g["results"]
    mx_rtt = max(r["op_round_trip"]["p99_ms"] for r in rows)
    mx_msg = max(r["owner_messages_per_s"] for r in rows)
    for r in rows:
        y += 58
        cfg = r["config"]
        bad = r["lost_acked_ops"] > 0 or r["error_rate_pct"] > 50
        kind = "red" if bad else ("amber" if cfg["crash_at_s"] else "green")
        c.text(40, y + 2, cfg["name"], 15)
        _bar(c, 520, y, 230 * math.log10(1 + r["op_round_trip"]["p99_ms"]) / math.log10(1 + mx_rtt), 22, kind,
             _ms(r["op_round_trip"]["p99_ms"]))
        _bar(c, 900, y, 150 * r["owner_cpu_pct"] / 100, 22, kind, f"{r['owner_cpu_pct']:.0f}%")
        _bar(c, 1170, y, 160 * math.log10(1 + r["owner_messages_per_s"]) / math.log10(1 + mx_msg), 22, kind,
             _count(r["owner_messages_per_s"]))
        lost = f", {r['lost_acked_ops']} lost" if r["lost_acked_ops"] else ", 0 lost"
        c.text(1460, y + 2, f"{r['error_rate_pct']:.1f}% 503{lost}", 15, color=PAL["red"][0] if bad else QUIET)
        if cfg["crash_at_s"]:
            c.text(40, y + 28, f"failover {r['failover_ms']:.0f} ms, {r['resends_deduplicated']} resends deduplicated",
                   13, color=QUIET)
    _para(c, 40, y + 62, "Bars for round trip and messages are on a log scale. Batching per 50 ms tick removes the "
                         "per-op fan-out; the relay takes the 10,000 viewers off the owner; acking before the log write "
                         "loses ops that users saw confirmed.", 1700, 14, step=20)


def _placement_panel(c: Canvas) -> None:
    g = _g("placement_simulation")
    w = g["workload"]
    zone(c, 20, 640, 890, 1110, "2. Partitioning docs over servers (placement_simulation.json)", "blue")
    _para(c, 40, 680, f"{w['docs']:,} documents (Zipf s={w['zipf_s']}) at {w['background_ops_per_s']:,.0f} ops/s plus one "
                      f"viral document at {w['viral_doc_ops_per_s']:.0f} ops/s; capacity {w['node_capacity_ops_per_s']:,.0f} "
                      "ops/s per server. Rebalancing moves the hot document's neighbours, never the hot document.",
          830, 15, step=21)
    y = 750
    for h, x in [("servers", 40), ("hottest server / average", 160), ("moves", 560), ("lose one server", 660)]:
        c.text(x, y, h, 15, bold=True)
    for r in g["results"]:
        y += 74
        c.text(40, y + 8, str(r["nodes"]), 16)
        _bar(c, 160, y, 120 * r["max_over_avg_before"] / 3, 18, "red", f"before {r['max_over_avg_before']:.2f}x", 13)
        _bar(c, 160, y + 26, 120 * r["max_over_avg_after"] / 3, 18, "green", f"after {r['max_over_avg_after']:.2f}x", 13)
        c.text(560, y + 8, str(r["docs_moved"]), 15)
        _bar(c, 660, y, 80 * r["docs_moved_on_node_loss_rendezvous_pct"] / 100, 18, "green",
             f"{r['docs_moved_on_node_loss_rendezvous_pct']:.0f}% HRW", 13)
        _bar(c, 660, y + 26, 80 * r["docs_moved_on_node_loss_mod_n_pct"] / 100, 18, "red",
             f"{r['docs_moved_on_node_loss_mod_n_pct']:.0f}% mod N", 13)
        if r["nodes_over_capacity_after"]:
            c.text(160, y + 48, f"{r['nodes_over_capacity_after']} servers still over capacity: add servers", 13,
                   color=PAL["red"][0])
    _para(c, 40, y + 70, "Rendezvous hashing moves only the lost server's documents; hash mod N moves almost all.",
          830, 14, step=20)


def _compare_panel(c: Canvas) -> None:
    g = _g("ot_vs_crdt_simulation")
    zone(c, 910, 640, 1780, 1110, "3. OT vs CRDT on the same keystrokes (ot_vs_crdt_simulation.json)", "teal")
    _para(c, 930, 680, "Time until every other user sees a keystroke (p99), upload bytes per keystroke, and the "
                       "CRDT's metadata per character with tombstones.", 830, 15, step=21)
    y = 750
    mx = max(max(r["ot_visible_to_everyone"]["p99_ms"], r["crdt_visible_to_everyone"]["p99_ms"]) for r in g["results"])
    for r in g["results"]:
        c.text(930, y, r["trace"]["name"], 15, bold=True)
        y += 28
        _bar(c, 930, y, 300 * r["ot_visible_to_everyone"]["p99_ms"] / mx, 18, "blue",
             f"OT {_ms(r['ot_visible_to_everyone']['p99_ms'])}, {r['ot_upload_bytes_per_keystroke']:.0f} B/key", 13)
        y += 26
        _bar(c, 930, y, 300 * r["crdt_visible_to_everyone"]["p99_ms"] / mx, 18, "teal",
             f"CRDT {_ms(r['crdt_visible_to_everyone']['p99_ms'])}, {r['crdt_upload_bytes_per_keystroke']:.0f} B/key, "
             f"{r['crdt_run_bytes_per_char']:.1f} B/char, {r['crdt_tombstone_pct']:.0f}% tombstones", 13)
        y += 40
    _para(c, 930, y + 4, "OT waits one round trip per batch of keystrokes; a CRDT sends each at once but carries IDs "
                         "and keeps tombstones until they are safe to collect.", 830, 14, step=20)


def _fanout_panel(c: Canvas) -> None:
    f = _g("scale_viral_doc")["fan_out"]
    zone(c, 20, 1130, 1780, 1330, "4. Fan-out arithmetic for 500 editors + 10,000 viewers (scale_viral_doc.json, log scale)", "amber")
    rows = [("every op and cursor to everyone", f["naive_messages_per_s"], "red"),
            ("one batch per 50 ms tick to everyone", f["batched_messages_per_s"], "amber"),
            ("batches to editors + relays only (owner)", f["relay_owner_messages_per_s"], "green"),
            ("each relay serves a quarter of the viewers", f["relay_messages_per_s_each"], "teal")]
    mx = max(r[1] for r in rows)
    y = 1172
    for name, v, kind in rows:
        c.text(40, y + 2, name, 15)
        _bar(c, 470, y, 700 * math.log10(1 + v) / math.log10(1 + mx), 24, kind, f"{_count(v)} messages/s", 15)
        y += 36


def scaling() -> Canvas:
    c = Canvas(1420, "Collaborative editing at scale: the viral document, partitioning, OT vs CRDT",
               "Virtual-clock simulations that drive the real cluster, op log, relay and placement code; numbers read "
               "from full-systems/collaborative-editing/tests/regression/golden/.")
    _viral_panel(c)
    _placement_panel(c)
    _compare_panel(c)
    _fanout_panel(c)
    legend(c, [("red", "collapse / bug / before"), ("amber", "crash drill"), ("green", "healthy / after"),
               ("blue", "OT"), ("teal", "CRDT / relay")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

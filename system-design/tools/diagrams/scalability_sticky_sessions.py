"""Diagrams of system-design/scalability/sticky-sessions (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
scalability/sticky-sessions/tests/regression/golden/*.json, so the images
show what the lesson code produced (load spread and cache warmth per
affinity method, the HMAC cookie script, bounded loads, who moves when a
node joins, what a crash does to session state, the virtual-clock load
test and a drain with long-lived connections).

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "scalability/sticky-sessions"

METHOD_LABEL = {
    "round-robin": "round robin",
    "source-ip": "source IP hash",
    "source-ip-/24": "source IP /24",
    "cookie": "HMAC cookie",
    "session-hash": "session id mod N",
    "consistent-hash": "consistent hash",
}
METHOD_KIND = {
    "round-robin": "gray",
    "source-ip": "red",
    "source-ip-/24": "red",
    "cookie": "blue",
    "session-hash": "amber",
    "consistent-hash": "teal",
}


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 2)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _nodes(m):
    return sorted(m)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1256, "Sticky sessions: a proxy that sends each user back to the backend holding their state",
               "scalability/sticky-sessions/ (Go, standard library). The proxy picks a backend per session; the "
               "backend keeps the session in memory and replicates it to a secondary.")
    blue, purple, amber, teal, green = (PAL[k][0] for k in ("blue", "purple", "amber", "teal", "green"))
    zone(c, 20, 130, 300, 876, "Clients", "gray")
    br = box(c, 36, 185, 284, 325, "Browser", ["cookies: sid (session id)", "and lb (signed pin:", "primary, secondary)"],
             "gray", title_size=20, line_size=16)
    nat = box(c, 36, 435, 284, 575, "Office behind NAT", ["30% of users share one", "source address: one",
                                                          "backend for all of them"], "red", title_size=20,
              line_size=16)
    tab = box(c, 36, 700, 284, 840, "Chat tab", ["long-lived connection", "(Upgrade), server", "pushes to it"], "purple",
              title_size=20, line_size=16)

    zone(c, 390, 130, 1080, 876, "Sticky proxy (proxy.go) on 127.0.0.1:18133", "blue")
    af = box(c, 410, 185, 1060, 325, "Affinity method (affinity.go)", [
        "round robin | source IP hash | HMAC cookie |", "session id mod N | consistent hash (ring),",
        "optionally with bounded loads (c x average)",
        "connection refused: mark down, route again once"], "blue", title_size=20, line_size=16)
    st = box(c, 410, 435, 602, 575, "Stick table", ["session -> owner,", "secondary, epoch;", "one move at a time"],
             "blue", title_size=20, line_size=16)
    pl = box(c, 624, 435, 830, 575, "Pool", ["up / down / draining /", "drained, requests in", "flight per backend"],
             "amber", title_size=20, line_size=16)
    ct = box(c, 852, 435, 1060, 575, "Connection table", ["user -> backend of", "each open", "connection"], "purple",
             title_size=19, line_size=16)
    dr = box(c, 410, 700, 700, 840, "Drain", ["no new sessions; existing stay", "until idle or max drain, then",
                                              "connections get bye"], "amber", title_size=20, line_size=16)
    hl = box(c, 760, 700, 990, 840, "Health loop", ["GET /health each 1 s:", "marks up or down;",
                                                    "ends a drain"], "amber", title_size=20, line_size=16)

    zone(c, 1230, 130, 1780, 876, "Backends (backend.go), own memory each", "teal")
    b1, b2, b3, b4 = [box(c, x, y, x + 210, y + 120, n, ["sessions:", "owned + replicas", "LRU user cache"], "teal",
                          title_size=20, line_size=16)
                      for n, x, y in (("b1", 1250, 185), ("b2", 1550, 185), ("b3", 1250, 420), ("b4", 1550, 420))]
    sp = box(c, 1250, 606, 1760, 706, "Spill (bounded loads)", [
        "a busy owner's request is served elsewhere; that", "node reads and writes at the owner (/internal/op)"], "blue",
             title_size=20, line_size=16)
    _para(c, 1250, 720, "A write is applied at the owner and copied to the secondary: sync (before the answer) or "
                        "async (after it, so a crash can lose the newest writes).", 515, 16, step=22)
    _para(c, 1250, 792, "Headers from the proxy: X-Request-Id, X-Session-Id, X-Sticky-Owner, X-Sticky-Secondary, "
                        "X-Sticky-From (previous owner), X-Sticky-Epoch and others.", 515, 16, step=22)

    zone(c, 20, 940, 1780, 1140, "Observability and operations", "green")
    mt = box(c, 40, 990, 450, 1120, "GET /metrics", ["requests by backend and code,", "routing reasons, p50/p95/p99 per",
                                                     "backend, load CV, drains"], "green", title_size=20, line_size=16)
    lg = box(c, 470, 990, 690, 1120, "JSON log line", ["request id, backend,", "owner, reason, status,",
                                                       "duration; sid hashed"], "green", title_size=20, line_size=16)
    ad = box(c, 710, 990, 1060, 1120, "Admin", ["GET /admin/nodes, POST /admin/drain,", "GET /admin/connections,",
                                                "POST /push/{user}; keep it private"], "green", title_size=20, line_size=16)
    bm = box(c, 1250, 990, 1760, 1120, "Backend GET /metrics", ["session lookups by source (local, pulled,",
                                                                "replica, new, lost, unavailable), cache hits"], "green",
             title_size=20, line_size=16)

    # every client request goes through the affinity method
    c.arrow([(br.x1, 210), (af.x0, 210)])
    c.arrow([(nat.x1, nat.cy), (326, nat.cy), (326, 255), (af.x0, 255)])
    c.arrow([(tab.x1, tab.cy), (358, tab.cy), (358, 300), (af.x0, 300)], color=purple, dash=True)
    c.arrow([(af.x1, 255), (1230, 255)])
    c.text_c(1155, 237, "forward", 17, color=QUIET)
    c.arrow([(450, af.y1), (450, st.y0)])
    c.text(462, 370, "look up, update", 17, color=QUIET)
    c.arrow([(670, af.y1), (670, pl.y0)])
    c.text(682, 370, "states, load", 17, color=QUIET)
    c.arrow([(900, af.y1), (900, ct.y0)], color=purple, dash=True)
    c.text(912, 370, "record upgrade", 17, color=purple)
    c.arrow([(ct.x1, 505), (1230, 505)], color=purple, dash=True)
    c.text_c(1155, 487, "push", 17, color=purple)
    c.arrow([(660, dr.y0), (660, pl.y1)], dash=True)
    c.text(648, 627, "the draining state", 17, color=QUIET, anchor="r")
    c.arrow([(800, hl.y0), (800, pl.y1)], color=amber)
    c.text(812, 627, "mark up or down", 17, color=amber)
    c.arrow([(hl.x1, 770), (1230, 770)], color=amber)
    c.text_c(1155, 752, "GET /health", 17, color=amber)
    # between backends
    c.arrow([(b1.x1, 245), (b2.x0, 245)], color=teal)
    c.text_c(1505, 227, "replicate", 17, color=teal)
    c.arrow([(1280, b3.y0), (1280, b1.y1)], color=blue)
    for i, s in enumerate(["spill: read and", "write at the owner", "POST /internal/op"]):
        c.text(1292, 326 + i * 24, s, 16, color=blue)
    c.arrow([(1730, b4.y0), (1730, b2.y1)], color=teal, dash=True)
    for i, s in enumerate(["pull on move: GET", "/internal/sessions/", "{sid}?take=1"]):
        c.text(1718, 326 + i * 24, s, 16, color=teal, anchor="r")
    c.arrow([(b3.cx, sp.y0), (b3.cx, b3.y1)], dash=True)
    c.text(b3.cx + 12, 563, "here b3 spills", 17, color=QUIET)
    # operations
    c.arrow([(430, 876), (430, mt.y0)], color=green)
    c.text(418, 898, "counts", 17, color=green, anchor="r")
    c.arrow([(560, 876), (560, lg.y0)], color=green)
    c.text(572, 898, "per request", 17, color=green)
    c.arrow([(730, ad.y0), (730, pl.y1)], color=amber)
    c.text(742, 898, "drain, list nodes", 17, color=amber)
    c.arrow([(1025, ad.y0), (1025, ct.y1)], color=amber)
    c.text(1037, 898, "push, list connections", 17, color=amber)
    c.arrow([(1505, 876), (1505, bm.y0)], color=green)
    c.text(1517, 898, "counts", 17, color=green)
    legend(c, [("gray", "client"), ("red", "hot address"), ("blue", "routing"), ("purple", "connections"),
               ("amber", "lifecycle"), ("teal", "backend state"), ("green", "observability, admin"),
               ("arrow", "request, lookup"), ("dash-purple", "long-lived connection"),
               ("arrow-amber", "health or admin action"), ("arrow-teal", "replicate"), ("dash-teal", "pull on move"),
               ("arrow-blue", "spill to the owner"), ("arrow-green", "metrics, logs"), ("dash", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _methods_panel(c: Canvas) -> None:
    g = _g("load_and_cache")
    zone(c, 20, 130, 890, 720, "1. Load per backend and cache warmth (load_and_cache.json)", "blue")
    _para(c, 40, 168, "12,000 users (Zipf), 120,000 requests, 4 backends with an LRU of 800 users each; 30% of users "
                      "share one NAT address, 10% another in the same /24.", 830, 15, step=21)
    y = 224
    for x, h in [(40, "method"), (225, "requests per backend (b1 to b4)"), (620, "max/avg"), (720, "CV"), (790, "hit")]:
        c.text(x, y, h, 15, bold=True)
    peak = max(max(m["requests_per_node"].values()) for m in g["methods"])
    for m in g["methods"]:
        y += 54
        c.text(40, y + 18, METHOD_LABEL[m["method"]], 15)
        reqs = m["requests_per_node"]
        for i, n in enumerate(_nodes(reqs)):
            h = 40 * reqs[n] / peak
            stroke, fill = PAL[METHOD_KIND[m["method"]]]
            c.rect(225 + i * 90, y + 40 - h, 225 + i * 90 + 70, y + 40, 3, fill, stroke, 1.6)
        c.text(620, y + 18, f"{m['spread']['max_over_avg']:.2f}", 15, mono=True)
        c.text(720, y + 18, f"{m['spread']['cv']:.2f}", 15, mono=True)
        c.text(790, y + 18, f"{m['cache_hit_pct']:.1f}%", 15, mono=True)
    sweep = {r["cache_users_per_node"]: r for r in g["cache_sweep"]}[800]
    _para(c, 40, y + 58, f"Round robin spreads perfectly but every backend sees every user: hit rate "
                         f"{sweep['round_robin_hit_pct']}% against {sweep['consistent_hash_hit_pct']}% with affinity, "
                         f"{sweep['database_reads_saved_pct']}% fewer database reads. Source IP hashing is the most "
                         f"uneven: the NAT address makes one backend carry "
                         f"{g['methods'][1]['spread']['max_over_avg']:.1f}x the average.", 830, 15, step=21)


def _cookie_panel(c: Canvas) -> None:
    g = _g("cookie_hmac")
    zone(c, 910, 130, 1780, 720, "2. The HMAC cookie (cookie_hmac.json)", "purple")
    chip(c, 930, 168, "v1 . key id . primary . secondary . expiry . MAC", "purple", 16, mono=True)
    _para(c, 930, 214, "MAC = HMAC-SHA256(key, everything before it), 22 base64url characters, checked in constant "
                       f"time before the expiry. TTL {g['ttl_h']} h, reissued past half of it.", 830, 15, step=21)
    y = 270
    for x, h in [(930, "t"), (1010, "what the client sends"), (1455, "goes to"), (1540, "reason")]:
        c.text(x, y, h, 15, bold=True)
    kind = {"new": "blue", "cookie": "green", "tampered": "red", "malformed": "red", "expired": "amber",
            "failover": "amber"}
    for s in g["steps"]:
        y += 29
        t = s["at_s"]
        c.text(930, y, f"{t / 3600:.1f} h" if t >= 3600 else f"{t:.0f} s", 14, mono=True)
        action = s["action"]
        if len(action) > 56:
            action = action[:55] + "."
        c.text(1010, y, action, 14)
        c.text(1455, y, s["node"], 14, mono=True)
        chip(c, 1540, y - 3, s["reason"], kind[s["reason"]], 13, h=24, pad=8)
    _para(c, 930, y + 38, "A forged or extended cookie cannot pick a backend: it is placed again like a new client, "
                          "and the backend pulls the session from where the stick table says it lives.", 830, 15,
          step=21)


def _bounded_panel(c: Canvas) -> None:
    g = _g("bounded_loads")
    zone(c, 20, 740, 890, 1320, "3. Consistent hashing with bounded loads (bounded_loads.json)", "teal")
    _para(c, 40, 778, f"10,000 requests from 2,000 users (Zipf s=1.1) on 5 nodes. The hottest user sends "
                      f"{g['hot_user_share']}% of them. Cap = ceil(c x (total + 1) / nodes); a request over the cap "
                      f"walks on to the next node of the ring.", 830, 15, step=21)
    rows = [r for r in g["rows"] if r["bound"] in (0, 1.1, 1.25, 1.5)]
    avg = g["average_per_node"]
    peak = max(max(r["requests_per_node"].values()) for r in rows)
    y = 870
    for r in rows:
        name = "plain ring" if r["bound"] == 0 else f"c = {r['bound']}"
        c.text(40, y + 22, name, 15, bold=True)
        reqs = r["requests_per_node"]
        for i, n in enumerate(_nodes(reqs)):
            w = 300 * reqs[n] / peak
            _bar(c, 160, y + i * 19, w, 15, "red" if reqs[n] > 1.25 * avg else "teal")
        c.line([(160 + 300 * avg / peak, y - 4), (160 + 300 * avg / peak, y + 5 * 19)], QUIET, 1.5, dash=True)
        c.text(500, y + 4, f"max/avg {r['max_over_avg']:.2f}, CV {r['cv']:.2f}", 15, mono=True)
        c.text(500, y + 30, f"on home node {r['on_home_node_pct']}%", 15)
        c.text(500, y + 56, f"users split over nodes: {r['users_on_more_than_one_node']}", 15)
        y += 108
    c.text(160 + 300 * avg / peak + 6, y - 12, "dashed: average", 13, color=QUIET)


def _moves_panel(c: Canvas) -> None:
    g = _g("rebalancing")
    f = _g("failover_and_replication")
    zone(c, 910, 740, 1780, 1320, "4. Who moves, and what a crash costs", "amber")
    c.text(930, 778, "Adding b5 to 4 backends with 10,000 users (rebalancing.json):", 15, bold=True)
    y = 810
    for r in g["rows"]:
        c.text(930, y, METHOD_LABEL[r["method"]], 15)
        _bar(c, 1110, y + 1, 4 * r["existing_users_moved_pct"], 18, METHOD_KIND[r["method"]],
             f"{r['existing_users_moved_pct']}% of users moved (theory {r['theory_pct']}%)", 14)
        y += 30
    rm = g["remove_b2"]
    y = _para(c, 930, y + 4, f"Removing b2 instead: the ring moves {rm['ring_moved_pct']}% (exactly b2's users), "
                             f"modulo moves {rm['mod_n_moved_pct']}%. The cookie moves no one: b5 gets only new users.",
              830, 15, step=21)
    c.text(930, y + 14, "b2 crashes with 247 carts of 3 items (failover_and_replication.json):", 15, bold=True)
    y += 46
    for x, h in [(930, "replication"), (1250, "after failover"), (1500, "after b2 returns")]:
        c.text(x, y, h, 15, bold=True)
    for r in f["rows"]:
        y += 30
        c.text(930, y, r["mode"], 14)
        a = f"{r['intact_after_failover']} ok, {r['stale_after_failover']} stale, {r['lost_after_failover']} lost"
        b = f"{r['intact_after_switch_back']} ok, {r['lost_after_switch_back']} lost"
        bad_a = r["lost_after_failover"] or r["stale_after_failover"]
        c.text(1250, y, a, 14, color=PAL["red"][0] if bad_a else PAL["green"][0])
        c.text(1500, y, b, 14, color=PAL["red"][0] if r["lost_after_switch_back"] else PAL["green"][0])
    _para(c, 930, y + 38, "After b2 returns, ok means the same cart as after the failover: the "
                          f"{f['rows'][1]['stale_after_failover']} stale carts stay at 2 items. A late or "
                          "duplicated copy is never applied over a newer one: copies carry an epoch and a version.", 830, 15, step=21)


def algorithms() -> Canvas:
    c = Canvas(1410, "Sticky sessions: how each method places users, and what it costs",
               "Worked examples run by the lesson code (go run ./cmd/demo); numbers read from "
               "scalability/sticky-sessions/tests/regression/golden/.")
    _methods_panel(c)
    _cookie_panel(c)
    _bounded_panel(c)
    _moves_panel(c)
    legend(c, [("gray", "round robin"), ("red", "source IP / over 1.25 x average"), ("blue", "cookie"), ("amber", "mod N"),
               ("teal", "ring"), ("purple", "cookie format"), ("green", "valid cookie")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
SIM_KIND = ["gray", "red", "blue", "amber", "teal", "green"]


def _sim_panel(c: Canvas) -> None:
    g = _g("load_test_simulation")
    w = g["workload"]
    zone(c, 20, 130, 1780, 560, "1. Virtual-clock load test (load_test_simulation.json)", "blue")
    _para(c, 40, 168, f"{w['users']:,} users, {w['rate_per_s']:,.0f} req/s for {w['duration_s']:.0f} s, "
                      f"{w['write_ratio'] * 100:.0f}% writes, {w['nat_shares'][0] * 100:.0f}% of users behind one NAT "
                      f"address; {w['initial_nodes']} backends x {w['slots_per_node']} slots, LRU of "
                      f"{w['cache_users_per_node']:,} users (hit {w['cache_hit_ms']:.0f} ms, miss "
                      f"{w['cache_miss_ms']:.0f} ms); {w['kill_node']} crashes at {w['kill_at_s']:.0f} s, "
                      f"{w['add_node']} joins at {w['add_at_s']:.0f} s. Sync replica and migration in every row but the first.",
          1700, 15, step=21)
    y = 230
    cols = [(40, "configuration"), (380, "p99 latency"), (760, "load CV (0-30 s)"), (1080, "cache hit"),
            (1330, "moved when b5 joined"), (1640, "lost")]
    for x, h in cols:
        c.text(x, y, h, 15, bold=True)
    for i, r in enumerate(g["results"]):
        y += 38
        k = SIM_KIND[i]
        c.text(40, y, r["name"], 15)
        _bar(c, 380, y, min(1.2 * r["p99_ms"], 290), 20, k, f"{r['p99_ms']} ms", 14)
        cv = r["phases"][0]["spread"]["cv"]
        _bar(c, 760, y, 260 * cv, 20, k, f"{cv:.3f}", 14)
        _bar(c, 1080, y, 2 * r["cache_hit_pct"], 20, k, f"{r['cache_hit_pct']}%", 14)
        _bar(c, 1330, y, 2.2 * r["moved_at_add_pct"], 20, k, f"{r['moved_at_add_pct']}%", 14)
        c.text(1640, y, f"{r['sessions_lost']}", 15, mono=True)
    _para(c, 40, y + 44, "Source IP hashing queues on the backend the NAT address lands on. "
                         "The cookie keeps everyone where they are when b5 joins, so b5 fills only with new users; the "
                         "ring moves about a fifth; modulo moves most users and pays for it in transfers and misses.",
          1700, 15, step=21)


def _state_panel(c: Canvas) -> None:
    g = _g("state_simulation")
    zone(c, 20, 580, 890, 970, "2. Session state across the crash and the new node (state_simulation.json)", "red")
    y = 620
    for x, h in [(40, "configuration"), (380, "carts lost"), (640, "stale reads"), (790, "moved")]:
        c.text(x, y, h, 15, bold=True)
    peak = max(r["sessions_lost"] for r in g["results"]) or 1
    for r in g["results"]:
        y += 40
        c.text(40, y, r["name"], 14)
        _bar(c, 380, y, 170 * r["sessions_lost"] / peak, 20, "red" if r["sessions_lost"] else "green",
             f"{r['sessions_lost']:,}", 14)
        c.text(640, y, f"{r['stale_reads']}", 14, mono=True)
        c.text(790, y, f"{r['moved_at_add_pct']}%", 14, mono=True)
    _para(c, 40, y + 44, "Only a synchronous replica plus migration (pull the session from its previous owner, or "
                         "from that owner's replica holder) loses nothing in this run. Async loses the writes "
                         "still in flight.",
          830, 15, step=21)


def _drain_panel(c: Canvas) -> None:
    g = _g("drain_and_connections")
    zone(c, 910, 580, 1780, 970, "3. Draining b3 at 30 s (drain_and_connections.json)", "amber")
    x0, y0, x1, y1 = 990, 655, 1740, 865
    c.line([(x0, y1), (x1, y1)], QUIET, 1.5)
    c.line([(x0, y0), (x0, y1)], QUIET, 1.5)
    tmax, vmax = 660, 100
    for t in (0, 120, 240, 360, 480, 600):
        c.text(x0 + (x1 - x0) * t / tmax, y1 + 10, f"{t} s", 13, anchor="m", color=QUIET)
    for v in (50, 100):
        c.text(x0 - 8, y1 - (y1 - y0) * v / vmax - 9, str(v), 13, anchor="r", color=QUIET)
    kinds = ["amber", "purple"]
    for run, k in zip(g["runs"], kinds):
        pts = [(x0 + (x1 - x0) * p["at_s"] / tmax, y1 - (y1 - y0) * p["active_sessions_on_b3"] / vmax)
               for p in run["timeline"]]
        c.line(pts, PAL[k][0], 3)
    r90, r600 = g["runs"]
    e90, e600 = r90["ended"], r600["ended"]
    c.text(x0 + (x1 - x0) * 130 / tmax, y0 + 10, f"max drain {r90['max_drain_s']:.0f} s: cut at 120 s with "
                                                 f"{e90['sessions_remaining']} sessions left", 13,
           color=PAL["amber"][0], bg=WHITE)
    c.text(x0 + (x1 - x0) * 250 / tmax, y0 + 110, f"max drain {r600['max_drain_s']:.0f} s: "
                                                  f"{e600['sessions_remaining']} left at 630 s, held by connections", 13,
           color=PAL["purple"][0], bg=WHITE)
    c.text(x0 + 8, 625, "active sessions on b3 (time from the start; the drain begins at 30 s)", 14, color=QUIET)
    _para(c, 930, 904, f"Sessions left at the deadline move on their next request ({r90['sessions_migrated_after']} "
                       f"pulled, {r90['sessions_lost']} lost); long-lived connections never go idle, so they decide "
                       "the drain time: they are closed with a goodbye and reconnect elsewhere.", 830, 15, step=21)


def _sweep_panel(c: Canvas) -> None:
    g = _g("load_and_cache")
    zone(c, 20, 990, 1780, 1280, "4. Capacity: what affinity buys in cache hits (load_and_cache.json, cache sweep)",
         "teal")
    y = 1030
    for x, h in [(40, "LRU per backend"), (260, "round robin hit"), (760, "with affinity"),
                 (1260, "database reads saved")]:
        c.text(x, y, h, 15, bold=True)
    for r in g["cache_sweep"]:
        y += 36
        c.text(40, y, f"{r['cache_users_per_node']:,} users", 15)
        _bar(c, 260, y, 4.4 * r["round_robin_hit_pct"], 20, "gray", f"{r['round_robin_hit_pct']}%", 14)
        _bar(c, 760, y, 4.4 * r["consistent_hash_hit_pct"], 20, "teal", f"{r['consistent_hash_hit_pct']}%", 14)
        c.text(1260, y, f"{r['database_reads_saved_pct']}%", 15, mono=True)
    _para(c, 1480, 1066, "With affinity each backend caches only its own quarter of the users, so the same memory "
                         "holds four times the share. Round robin needs about 4x the cache (or a shared cache tier) "
                         "for the same hit rate.", 280, 15, step=21)


def scaling() -> Canvas:
    c = Canvas(1370, "Sticky sessions at scale: latency, state, drains and cache capacity",
               "Virtual-clock simulations of the real methods, stick table, cookie codec, stores and caches; numbers "
               "from tests/regression/golden/.")
    _sim_panel(c)
    _state_panel(c)
    _drain_panel(c)
    _sweep_panel(c)
    legend(c, [("gray", "round robin"), ("red", "source IP / loss"), ("blue", "cookie"), ("amber", "mod N / 90 s drain"),
               ("teal", "ring"), ("green", "bounded / none lost"), ("purple", "600 s drain")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

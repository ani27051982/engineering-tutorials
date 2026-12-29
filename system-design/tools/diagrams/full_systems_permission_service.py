"""Diagrams of system-design/full-systems/permission-service (Go): architecture, algorithms, scaling.

Every measured number in the algorithms and scaling images is read from
full-systems/permission-service/tests/regression/golden/*.json, so the images
show what the lesson code produced: who gets in after a removal, the reads
that the lock table saves, the walk against the index, the outage, and the
load simulation.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, text_width, wrap, zone

PATTERN = "full-systems/permission-service"
GRID = (226, 232, 240)


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=15):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 2)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _num(v):
    return f"{v:,.2f}".rstrip("0").rstrip(".")


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1190, "Permission service: can this user open this?",
               "full-systems/permission-service/ (Go, standard library). One gateway, three regions, one main store; "
               "an answer is never older than the content.")
    zone(c, 20, 140, 260, 1060, "Apps", "gray")
    docs = box(c, 40, 200, 240, 350, "docs", ["check, content-", "check, write", "doc, folder"], "gray", line_size=16)
    direc = box(c, 40, 390, 240, 520, "directory", ["write, watch", "group"], "gray", line_size=16)
    sear = box(c, 40, 560, 240, 690, "search", ["no write, no reasons", "doc"], "gray", line_size=16)
    _para(c, 40, 730, "An app keeps the freshness token of each piece of content next to it, and sends it with every "
                      "check for that content.", 200, 15, step=21)

    zone(c, 300, 140, 616, 1060, "API gateway (gateway.go)", "blue")
    gate = box(c, 336, 200, 598, 470, "Every request", ["size limit", "login token (HMAC, expiry)", "rate limit per app",
                                                        "types and rights of the app", "request id, time budget",
                                                        "signs the call it sends on"], "blue", line_size=17)
    ring = box(c, 336, 540, 598, 670, "Hash ring", ["same object, same server;", "if it is down, the next one"], "blue",
               line_size=17)
    log = box(c, 336, 860, 598, 1010, "Decision log, /metrics", ["who asked what, answer,", "version and why;",
                                                                 "never a token or a key"], "green", title_size=19,
              line_size=17)

    zone(c, 690, 140, 1780, 700, "One of three regions: check servers (check_server.go), index and copies of the store",
         "purple")
    pick = box(c, 712, 200, 1000, 330, "Pick the version", ["rounded, so checks share it,", "but never below the token"],
               "purple", line_size=17)
    cache = box(c, 712, 400, 1000, 530, "Answer cache", ["question + version -> answer", "nothing to delete"], "teal",
                line_size=17)
    ev = box(c, 1060, 200, 1360, 330, "Evaluator", ["follows the rules,", "all at one version"], "purple", line_size=17)
    lock = box(c, 1060, 400, 1360, 530, "Lock table", ["one read, many waiters;", "hot groups read whole"], "purple",
               line_size=17)
    brk = box(c, 1060, 580, 1360, 680, "Circuit breaker", ["timeout, open: cached or 503"], "red", line_size=17)
    idx = box(c, 1450, 200, 1750, 330, "Group index", ["nested groups, flattened;", "knows its version"], "teal",
              line_size=17)
    rep = box(c, 1450, 560, 1750, 680, "2 replicas", ["any version, with a lag;", "second request if slow"], "amber",
              line_size=17)

    zone(c, 690, 760, 1780, 1060, "Main region (us-east): takes all writes", "amber")
    wr = box(c, 712, 830, 1000, 980, "Write server", ["preconditions, watch;", "returns the token of", "the new version"],
             "blue", line_size=17)
    ms = box(c, 1060, 830, 1360, 980, "Main store", ["tuples in all versions", "since the horizon;", "one commit, one version"],
             "amber", line_size=17)
    cl = box(c, 1450, 830, 1750, 980, "Change log", ["every commit in order;", "its position is", "the version"], "amber",
             line_size=17)

    for b, y in ((docs, 275), (direc, 440), (sear, 625)):
        if b is docs:
            c.arrow([(b.x1, y), (gate.x0, y)])
        else:
            x, to = (270, 330) if b is direc else (285, 385)
            c.arrow([(b.x1, y), (x, y), (x, to), (gate.x0, to)])
    c.arrow([(gate.cx, gate.y1), (gate.cx, ring.y0)])
    c.text_c(gate.cx, 505, "check, read, expand", 15, color=QUIET, bg=WHITE)
    c.arrow([(ring.x1, 580), (653, 580), (653, 265), (pick.x0, 265)])
    c.text_c(653, 470, "signed", 15, color=QUIET, bg=WHITE)
    c.text_c(653, 490, "HTTP", 15, color=QUIET, bg=WHITE)
    c.arrow([(gate.x0 + 22, gate.y1), (gate.x0 + 22, 505), (318, 505), (318, 1036), (653, 1036), (653, 905),
             (wr.x0, 905)])
    c.text_c(482, 1036, "write, watch (signed HTTP)", 15, color=QUIET, bg=WHITE)
    c.arrow([(pick.cx, pick.y1), (pick.cx, cache.y0)], both=True)
    c.text_c(pick.cx, 366, "answer there?", 15, color=QUIET, bg=WHITE)
    c.arrow([(cache.x1, 440), (1030, 440), (1030, 290), (ev.x0, 290)], both=True)
    c.text_c(1030, 366, "no", 15, color=QUIET, bg=WHITE)
    c.arrow([(ev.x1, 265), (idx.x0, 265)], both=True)
    c.text_c(1405, 240, "groups", 15, color=QUIET, bg=WHITE)
    c.arrow([(ev.cx, ev.y1), (ev.cx, lock.y0)], both=True)
    c.text_c(ev.cx, 366, "tuples; groups too, if the index is behind", 15, color=QUIET, bg=WHITE)
    c.arrow([(lock.cx, lock.y1), (lock.cx, brk.y0)], both=True)
    c.arrow([(brk.x1, 630), (rep.x0, 630)], both=True)
    c.arrow([(wr.x1, 905), (ms.x0, 905)])
    c.arrow([(ms.x1, 905), (cl.x0, 905)])
    c.arrow([(1530, cl.y0), (1530, rep.y1)])
    c.text_c(1530, 730, "replication lag", 15, color=QUIET, bg=WHITE)
    c.arrow([(cl.x1, 905), (1768, 905), (1768, 265), (idx.x1, 265)])
    c.arrow([(brk.cx, brk.y1), (brk.cx, ms.y0)], dash=True, both=True)
    c.text_c(brk.cx, 730, "main region only, if no replica can answer", 15, color=QUIET, bg=WHITE)
    c.arrow([(cache.x0 + 60, cache.y1), (cache.x0 + 60, 730), (570, 730), (570, log.y0)], dash=True)
    c.text_c(cache.x0 + 60, 620, "every decision", 15, color=QUIET, bg=WHITE)
    c.text(712, 1010, "A content check always runs here. So does a check whose version has not reached its region yet: the "
                      "gateway hands it over.", 16, color=QUIET)
    legend(c, [("gray", "apps"), ("blue", "edge and writes"), ("purple", "check server"), ("teal", "remembered answers"),
               ("amber", "stored tuples"), ("red", "protection"), ("green", "audit"), ("arrow", "call or data"), ("dash", "sometimes / log")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _enemy_panel(c: Canvas) -> None:
    d = _g("new_enemy")
    zone(c, 20, 140, 890, 660, "1. The new enemy: Bob is removed, new content arrives (new_enemy.json)", "red")
    y = 184
    for key, title in (("a_removed_from_the_document", "a) removed from the document, then new text is saved"),
                       ("b_removed_from_the_folder", "b) removed from the folder, then a document is moved in")):
        e = d[key]
        c.text(40, y, title, 17, bold=True)
        y += 32
        moments = sorted({t["seconds_after_removal"] for t in e["tries"]})
        x0, step = 470, 135
        for i, m in enumerate(moments):
            c.text(x0 + i * step + 55, y, f"after {_num(m)} s", 14, color=QUIET, anchor="m")
        y += 26
        names = list(dict.fromkeys(t["variant"] for t in e["tries"]))
        for n in names:
            c.text(40, y + 4, n, 16)
            for i, m in enumerate(moments):
                hits = [t["let_in"] for t in e["tries"] if t["variant"] == n and t["seconds_after_removal"] == m]
                k = sum(hits)
                kind = "red" if k else "green"
                label = f"in: {k} of {len(hits)}" if k else "kept out"
                w = text_width(label, 15) + 16
                chip(c, x0 + i * step + 55 - w / 2, y, label, kind, size=15, h=28, pad=8)
            y += 40
        y += 16
    _para(c, 40, y + 4, "Regions that let Bob in, out of three. Form b needs one version for the whole check. Form a needs the "
                    "token as well: it says how new that version must be.", 830, 16)


def _version_panel(c: Canvas) -> None:
    zone(c, 910, 140, 1780, 660, "2. Which version does a check use? (CheckServer.snapshot)", "purple")
    x0, x1, y = 960, 1730, 312
    c.line([(x0, y), (x1, y)], QUIET, 2)
    c.text(940, y - 122, "versions of the main store, one per commit", 15, color=QUIET)
    xs = [x0 + 40 + i * 78 for i in range(10)]
    for i, x in enumerate(xs):
        c.circle(x, y, 7, PAL["amber"][0])
        c.text(x, y + 14, f"v{i + 11}", 15, color=QUIET, anchor="m")
    c.arrow([(xs[4], y - 56), (xs[4], y - 7)])
    c.text(xs[4], y - 80, "rounded: v15", 16, bold=True, anchor="m", color=PAL["purple"][0])
    c.arrow([(xs[7], y - 56), (xs[7], y - 7)])
    c.text(xs[7], y - 80, "in the region: v18", 16, bold=True, anchor="m", color=PAL["teal"][0])
    rows = [("no token", "v15", "the rounded version, shared by all checks of these 5 s", "green"),
            ("token v13", "v15", "the rounded version is new enough", "green"),
            ("token v17", "v17", "the token's own version: all who open this content share it", "green"),
            ("token v20", "v20", "not in this region yet: the main region answers", "amber"),
            ("token v20, link cut", "503", "refused: nothing here is new enough", "red")]
    yy = 376
    for t, v, why, kind in rows:
        c.text(940, yy + 4, t, 16, mono=False)
        chip(c, 1120, yy, v, kind, size=16, h=30, pad=10, bold=True)
        c.text(1200, yy + 4, why, 16, color=QUIET)
        yy += 42
    _para(c, 940, 596, "Rounding only chooses among versions that are new enough. That is why it can never break the rule of the "
                       "token.", 820, 16)


def _groups_panel(c: Canvas) -> None:
    d = _g("groups")
    zone(c, 20, 680, 890, 1230, "3. Nested groups: walk or index (groups.json)", "teal")
    c.text(40, 718, "Is a stranger in the top group? Time to be sure that the answer is no:", 16, color=QUIET)
    y = 760
    top = max(r["walk_ms"] for r in d["rows"])
    for r in d["rows"]:
        c.text(40, y, r["shape"], 16)
        _bar(c, 330, y - 2, 330 * r["walk_ms"] / top, 15, "amber", f"walk {_num(r['walk_ms'])} ms, {r['walk_reads']:,} queries", 14)
        _bar(c, 330, y + 19, 330 * r["index_ms"] / top, 15, "teal", f"index {_num(r['index_ms'])} ms", 14)
        y += 54
    tree = d["rows"][-1]
    _para(c, 40, y + 12, f"The price is paid by writes. One person more in the tree touches "
                        f"{tree['entries_touched_by_adding_a_person']} entry, but putting the whole tree into another group "
                        f"touches {tree['entries_touched_by_attaching_the_top_group']:,}. The index says which version it has; "
                        f"if it does not have the version of the check, the groups are walked.", 830, 16)


def _hot_panel(c: Canvas) -> None:
    d = _g("hot_group")
    zone(c, 910, 680, 1780, 1230, "4. 1,000 checks for one group at the same moment (hot_group.json)", "purple")
    y = 736
    for r in d["rows"]:
        c.text(930, y, f"{r['users']}: {r['mode']}", 16)
        kind = "red" if r["store_reads"] > 1500 else ("amber" if r["store_reads"] > 100 else "green")
        _bar(c, 930, y + 26, 560 * r["store_reads"] / 2000, 24, kind, f"{r['store_reads']:,} store reads", 16)
        y += 78
    last = d["rows"][-1]
    _para(c, 930, y + 10, f"Only the first request reads; the others wait for its result, even if the first caller gives up. When "
                         f"many people are looked up in one group at once, the group is read whole: "
                         f"{last['store_reads']} reads instead of 2,000, and the same {last['allowed']} yes answers.", 830, 16)


def algorithms() -> Canvas:
    c = Canvas(1310, "Permission service: versions, groups and busy moments",
               "Every measured number is read from full-systems/permission-service/tests/regression/golden/ (virtual clock, "
               "fixed seeds). The versions in panel 2 are an example.")
    _enemy_panel(c)
    _version_panel(c)
    _groups_panel(c)
    _hot_panel(c)
    legend(c, [("green", "right / cheap"), ("red", "wrong / refused / expensive"), ("amber", "store reads, far away"),
               ("teal", "index"), ("purple", "check server"), ("arrow", "points at a version")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
KINDS = ["gray", "amber", "green", "red"]


def _load_panel(c: Canvas) -> None:
    d = _g("load")
    w = d["workload"]
    zone(c, 20, 140, 1780, 540, "1. The same traffic against four versions of the service (load.json)", "blue")
    _para(c, 40, 176, f"{w['checks_per_second']:,} checks/s for {w['seconds']} s in three regions, {w['docs']:,} documents, "
                      f"{w['groups']} nested groups, {w['writes_per_second']} other changes or saves/s. {w['leavers']} people are removed just "
                      f"before new content is saved and come back {w['visits_each']} times each.", 1720, 16)
    heads = [(40, "service"), (430, "store reads per check"), (850, "cache hits"), (990, "p50"), (1110, "p95"),
             (1230, "p99"), (1360, "wrongly allowed"), (1550, "wrongly denied")]
    for x, h in heads:
        c.text(x, 244, h, 16, bold=True)
    top = max(r["store_reads_per_check"] for r in d["results"])
    y = 286
    for r, kind in zip(d["results"], KINDS):
        c.text(40, y, r["name"], 17)
        _bar(c, 430, y - 2, 330 * r["store_reads_per_check"] / top, 24, kind, _num(round(r["store_reads_per_check"], 1)))
        c.text(850, y, f"{_num(r['hit_pct'])}%", 17)
        for x, k in ((990, "p50_ms"), (1110, "p95_ms"), (1230, "p99_ms")):
            c.text(x, y, f"{_num(r[k])} ms", 17)
        for x, k in ((1360, "wrong_allowed"), (1550, "wrong_denied")):
            chip(c, x, y - 4, f"{r[k]:,}", "red" if r[k] else "green", size=17, h=30, pad=12, bold=True)
        y += 48
    a, b = d["results"][2], d["results"][3]
    _para(c, 40, 486, f"The p99 is the price of being right: {a['handed_to_main_region']} checks needed a version that their region "
                      f"did not have yet and travelled to the main region. Without tokens they are fast, and "
                      f"{b['leaver_let_in']} of {b['leaver_visits']} visits by removed people succeed.", 1720, 16)


def _rounding_panel(c: Canvas) -> None:
    d = _g("rounding")
    zone(c, 20, 560, 890, 1010, "2. Rounding the version (rounding.json)", "purple")
    c.text(40, 602, "rounding", 16, bold=True)
    c.text(150, 602, "store reads per check", 16, bold=True)
    c.text(560, 602, "removal seen, no token, after", 16, bold=True)
    top = max(r["store_reads_per_check"] for r in d["rows"])
    late = max(r["max_delay_s"] for r in d["rows"])
    y = 642
    for r in d["rows"]:
        c.text(40, y + 2, f"{_num(r['rounding_s'])} s" if r["rounding_s"] else "exact", 17)
        _bar(c, 150, y, 230 * r["store_reads_per_check"] / top, 24, "amber",
             f"{_num(r['store_reads_per_check'])} ({_num(r['hit_pct'])}% hits)")
        _bar(c, 560, y, 190 * r["max_delay_s"] / late, 24, "red", f"up to {_num(r['max_delay_s'])} s")
        y += 54
    r = d["rows"][-1]
    _para(c, 40, 872, f"Longer steps save reads and make removals visible later, but only to checks without a token or with one from "
                      f"before the removal. With the token of content saved right after it, {r['let_in_right_after_with_token']} of "
                      f"{r['people_removed']} removed people got in with every step; without a token, all "
                      f"{r['let_in_right_after_without_token']} did.", 830, 16)


def _outage_panel(c: Canvas) -> None:
    d = _g("outage")
    zone(c, 910, 560, 1780, 1010, "3. The store stops answering for 8 s (outage.json)", "red")
    x0, x1, base, top = 970, 1750, 830, 630
    for v in (0, 20, 40):
        yy = base - (base - top) * v / 40
        c.line([(x0, yy), (x1, yy)], GRID, 1)
        c.text(x0 - 8, yy - 10, str(v), 14, color=QUIET, anchor="r")
    step = (x1 - x0) / len(d["rows"])
    for i, r in enumerate(d["rows"]):
        yy = base
        for key, kind in (("answered_with_the_store", "green"), ("answered_from_cache", "teal"), ("refused", "red")):
            h = (base - top) * r[key] / 40
            if h:
                stroke, fill = PAL[kind]
                c.rect(x0 + i * step + 5, yy - h, x0 + (i + 1) * step - 5, yy, 2, fill, stroke, 1.5)
            yy -= h
        c.text(x0 + (i + 0.5) * step, base + 8, str(r["second"]), 14, color=QUIET, anchor="m")
        if r["breaker"] != "closed":
            c.rect(x0 + i * step, base + 32, x0 + (i + 1) * step, base + 44, 0, PAL["red"][0])
    c.text(x0, base + 50, "red line: breaker open. Bars: checks per second.", 14, color=QUIET)
    wrong = sum(r["wrong"] for r in d["rows"])
    calls = sum(r["store_calls"] for r in d["rows"] if r["breaker"] != "closed")
    _para(c, 930, 910, f"Answers that are cached and new enough still work, everything else is refused, and {wrong} answers are "
                       f"wrong. In this run, one check after the other, the breaker sent {calls} calls to the dead store in 8 s; "
                       f"checks that overlap send about 20 more before it opens. After the outage the next probe closes it.", 830, 16)


def _hedge_panel(c: Canvas) -> None:
    d = _g("hedging")
    zone(c, 20, 1030, 890, 1330, "4. A second request for slow reads (hedging.json)", "amber")
    y = 1082
    top = max(r["p99_ms"] for r in d["rows"])
    for r, kind in zip(d["rows"], ("red", "green", "amber")):
        c.text(40, y, r["policy"], 16)
        _bar(c, 300, y - 2, 270 * r["p99_ms"] / top, 24, kind, f"p99 {_num(r['p99_ms'])} ms, {_num(r['extra_reads_pct'])}% more reads")
        y += 48
    _para(c, 40, 1240, "One replica read in 100 is slow for no good reason. Asking the other replica after the 95th percentile of "
                       "recent reads removes most of that.", 830, 16)


def _plan_panel(c: Canvas) -> None:
    d = _g("capacity")
    zone(c, 910, 1030, 1780, 1330, "5. Capacity plan (capacity.json)", "green")
    cols = [1250, 1430, 1620]
    for x, r in zip(cols, d["rows"]):
        c.text(x, 1076, r["name"], 17, bold=True)
    rows = [("peak checks/s", lambda r: f"{r['peak_checks_per_second']:,}"),
            ("stored tuples", lambda r: f"{r['tuples'] // 1_000_000:,} M"),
            ("tuple queries/s", lambda r: f"{r['tuple_queries_per_second']:,}"),
            ("check servers", lambda r: f"{r['check_servers']:,}"),
            ("replicas per region", lambda r: f"{r['replicas_per_region']:,}"),
            ("one copy of the store", lambda r: f"{r['gb_per_copy']:,.0f} GB" if r["gb_per_copy"] >= 100 else f"{r['gb_per_copy']} GB")]
    y = 1110
    for name, f in rows:
        c.text(930, y, name, 16)
        for x, r in zip(cols, d["rows"]):
            c.text(x, y, f(r), 16)
        y += 33


def scaling() -> Canvas:
    c = Canvas(1410, "Permission service at scale: load, rounding, an outage and a plan",
               "The simulations drive the real servers, caches, index and breakers on a virtual clock; numbers from "
               "tests/regression/golden/.")
    _load_panel(c)
    _rounding_panel(c)
    _outage_panel(c)
    _hedge_panel(c)
    _plan_panel(c)
    legend(c, [("green", "right / with the store"), ("teal", "from the cache"), ("red", "wrong / refused / late"), ("amber", "store reads"),
               ("gray", "no cache"), ("purple", "rounding")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

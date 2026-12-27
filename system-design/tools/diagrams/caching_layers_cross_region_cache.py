"""Diagrams of system-design/caching-layers/cross-region-cache (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
caching-layers/cross-region-cache/tests/regression/golden/*.json, so the
images show what the lesson code produced (the traces of the five worked
examples, the sweep over replication lags, the loss of the marker node, a
region that is cut off, and the capacity plan).

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, golden, legend, line_height, text_width, wrap, zone

PATTERN = "caching-layers/cross-region-cache"
GRID = (229, 231, 235)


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


def _cap(s):
    return s if s.startswith("item-") else s[:1].upper() + s[1:]


def _secs(ms):
    return f"{ms / 1000:.2f} s"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1080, "Cross-region cache: one main region, regional caches, one ordered stream",
               "caching-layers/cross-region-cache/ (Go, standard library). Every write commits in us-east; "
               "one log carries rows and cache deletes to the regions.")
    u1 = box(c, 30, 200, 240, 320, "User in Europe", ["GET, PUT", "X-Freshness-Token"], "gray", title_size=19, line_size=15)
    u2 = box(c, 30, 740, 240, 860, "Same user, later", ["carries the token", "to ap-south"], "gray", title_size=19, line_size=15)

    zone(c, 280, 140, 1190, 630, "eu-west (80 ms from us-east)", "blue")
    app = box(c, 300, 190, 640, 330, "Region app (region.go)",
              ["1 cache, 2 on a miss the marker,", "3 replica if it is new enough,", "otherwise the main region"], "blue", title_size=20, line_size=16)
    link = box(c, 300, 420, 640, 520, "Link to us-east (link.go)", ["timeout and circuit breaker"], "purple", title_size=20, line_size=16)
    ca = box(c, 780, 185, 1120, 275, "Regional cache (cache.go)", ["value, version, as-of position"], "teal", title_size=19, line_size=15)
    mk = box(c, 780, 300, 1120, 390, "Remote markers (marker.go)", ["key: position to wait for"], "amber", title_size=19, line_size=15)
    rp = box(c, 780, 405, 1120, 485, "Database replica", ["the log applied up to a position"], "green", title_size=19, line_size=15)
    st = box(c, 780, 520, 1120, 615, "Stream (stream.go)", ["after the replication lag:", "1. row   2. delete   3. marker"], "red", title_size=19, line_size=15)

    zone(c, 280, 690, 1190, 890, "ap-south (190 ms from us-east)", "blue")
    app2 = box(c, 300, 740, 640, 860, "Region app", ["the same code"], "blue", title_size=20, line_size=16)
    all2 = box(c, 780, 740, 1120, 860, "Cache, markers, replica", ["its own copies and stream;", "eu-west's markers are not here"], "teal",
               title_size=18, line_size=15)

    zone(c, 1330, 140, 1780, 890, "us-east (main region)", "green")
    ma = box(c, 1350, 190, 1760, 310, "Region app and cache", ["reads the main database;", "its entry goes with the commit"], "blue",
             title_size=20, line_size=16)
    db = box(c, 1350, 370, 1760, 480, "Main database (primary.go)", ["every write commits here;", "version = log position"], "green",
             title_size=20, line_size=16)
    lg = box(c, 1350, 540, 1760, 650, "Commit log", ["each record: the row change", "and the cache key to delete"], "red",
             title_size=20, line_size=16)
    mt = box(c, 1350, 750, 1760, 860, "GET /metrics", ["age and backlog per region, markers,", "reads by source, far reads by reason"], "gray",
             title_size=20, line_size=16)

    c.arrow([(u1.x1, 260), (app.x0, 260)])
    c.arrow([(u2.x1, 800), (app2.x0, 800)])
    c.arrow([(u1.cx, u1.y1), (u2.cx, u2.y0)], "travels", dash=True, label_size=15)
    c.arrow([(app.x1, 230), (ca.x0, 230)], "1", both=True, label_size=15)
    c.arrow([(app.x1, 290), (690, 290), (690, 345), (mk.x0, 345)], "2", at=(735, 345), label_size=15)
    c.arrow([(app.x1, 315), (665, 315), (665, 445), (rp.x0, 445)], "3", at=(735, 445), label_size=15)
    c.arrow([(app.cx, app.y1), (app.cx, link.y0)], "otherwise", label_size=15)
    c.arrow([(link.cx, link.y1), (link.cx, 660), (1240, 660), (1240, 225), (ma.x0, 225)], "far reads and all writes", at=(850, 660), label_size=15)
    c.arrow([(app2.x1, 800), (all2.x0, 800)], both=True)
    c.arrow([(app2.cx, app2.y1), (app2.cx, 940), (1270, 940), (1270, 275), (ma.x0, 275)], "far reads and all writes", at=(850, 940), label_size=15)
    c.arrow([(ma.cx, ma.y1), (ma.cx, db.y0)], both=True)
    c.arrow([(db.cx, db.y1), (db.cx, lg.y0)])
    c.arrow([(lg.x0, 585), (st.x1, 585)], color=PAL["red"][0])
    c.arrow([(lg.x0, 625), (1305, 625), (1305, 800), (all2.x1, 800)], color=PAL["red"][0])
    c.arrow([(950, st.y0), (950, rp.y1)], color=PAL["red"][0])
    c.arrow([(st.x1, 550), (1155, 550), (1155, 230), (ca.x1, 230)], color=PAL["red"][0])
    c.arrow([(1155, 345), (mk.x1, 345)], color=PAL["red"][0])
    c.arrow([(all2.cx, 630), (all2.cx, all2.y0)], "warm-up copies", at=(all2.cx + 80, 712), dash=True, label_size=15)
    c.arrow([(lg.cx, lg.y1), (lg.cx, mt.y0)], "positions", dash=True, label_size=15)
    legend(c, [("blue", "request path"), ("teal", "cache"), ("amber", "markers"), ("green", "database"), ("red", "ordered stream"),
               ("purple", "long distance"), ("gray", "user, metrics"), ("arrow", "call"), ("arrow-red", "ordered stream, after the lag"),
               ("dash", "background or travel")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _steps(c: Canvas, x, y, steps, width, size=14, step=19, where=True):
    """One line per step; answers with the old value in red, the rest quiet."""
    for s in steps:
        head = f"{s['at_ms']:,.0f} ms"
        c.text(x, y, head, size, mono=True, color=QUIET)
        color = PAL["red"][0] if s["stale"] else QUIET
        body = (f"{s['where']}: " if where else "") + f"{s['action']}: {s['result']}"
        for i, line in enumerate(wrap(body, size, width - 100)):
            c.text(x + 100 + (16 if i else 0), y, line, size, color=color)
            y += step
    return y


def _refill_panel(c: Canvas) -> None:
    g = _g("stale_refill")
    zone(c, 20, 140, 890, 560, "1. The stale refill (stale_refill.json)", "red")
    y = _para(c, 40, 176, _cap(g["setup"]) + ".", 830, 15, step=20) + 6
    y = _steps(c, 40, y, g["runs"][0]["steps"], 830) + 8
    c.text(40, y, "Last old answer in eu-west:", 15, bold=True)
    y += 24
    top = max(r["stale_until_ms"] for r in g["runs"])
    for r, kind in zip(g["runs"], ("red", "amber", "green")):
        c.text(40, y, r["name"], 14)
        _bar(c, 40, y + 21, 600 * r["stale_until_ms"] / top, 18, kind, _secs(r["stale_until_ms"]), 14)
        y += 45


def _order_panel(c: Canvas) -> None:
    g = _g("invalidation_order")
    zone(c, 910, 140, 1780, 560, "2. The delete must travel with the row (invalidation_order.json)", "amber")
    y = _para(c, 930, 176, _cap(g["setup"]) + ".", 830, 15, step=20) + 4
    for r in g["runs"]:
        stuck = r["stale_until_ms"] > 10000
        c.text(930, y, _cap(r["name"]), 14, bold=True)
        c.text(1762, y, f"old until {_secs(r['stale_until_ms'])}", 14, bold=True, anchor="r", color=PAL["red" if stuck else "green"][0])
        y += 20
        x = 930
        for s in r["steps"]:
            short = {"the delete arrives": "delete", "the row change arrives": "row"}.get(s["action"])
            if short is None:
                short = "read v" + s["result"].split()[1] + (" (refused by the cache)" if "too_old" in s["result"] else "")
            label = f"{s['at_ms']:,.0f} ms {short}"
            kind = "red" if s["stale"] else ("gray" if "read" not in short else "green")
            w = text_width(label, 13) + 16
            if x + w > 1765:
                x, y = 930, y + 32
            stroke, fill = PAL[kind]
            c.rect(x, y, x + w, y + 26, 8, fill, stroke, 1.6)
            c.text(x + 8, y + 5, label, 13)
            x += w + 8
        y += 38
    _para(c, 930, y, "A plain delete helps only when it comes after the row. In the replication stream, applied after the row, "
                     "it always does. With the write's version it may come early: the cache refuses what is older.",
          830, 15, step=20)


def _marker_panel(c: Canvas) -> None:
    g = _g("remote_marker")
    zone(c, 20, 580, 890, 1090, "3. Remote markers (remote_marker.json)", "purple")
    y = _para(c, 40, 616, _cap(g["setup"]) + ".", 830, 15, step=20) + 4
    y = _steps(c, 40, y, g["steps"], 830) + 10
    y = _para(c, 40, y, g["two_writers_setup"] + ".", 830, 15, step=20) + 4
    for r in g["two_writers"]:
        bad = r["stale_until_ms"] > 0
        c.text(40, y, _cap(r["name"]) + ":", 14, bold=True, color=PAL["red" if bad else "green"][0])
        y = _steps(c, 40, y + 20, [s for s in r["steps"] if "reads" in s["action"]], 830, where=False) + 6


def _token_panel(c: Canvas) -> None:
    g = _g("freshness_token")
    zone(c, 910, 580, 1780, 1090, "4. Freshness tokens (freshness_token.json)", "blue")
    y = _para(c, 930, 616, _cap(g["setup"]) + ".", 830, 15, step=20) + 4
    y = _steps(c, 930, y, g["steps"], 830) + 10
    y = _para(c, 930, y, _cap(g["short_lag"]["setup"]) + ":", 830, 15, step=20) + 2
    y = _steps(c, 930, y, g["short_lag"]["steps"], 830) + 10
    b = g["bogus_token"]
    y = _para(c, 930, y, f"A token that cannot be right ({b['token_sent']}) comes back as {b['token_returned']}, the main region's "
                         "last commit, so the next read is local again.", 830, 15, step=20) + 10
    _para(c, 930, y, "One number covers every key, so a read of item-1, which did not change, also goes far until the "
                     "region has applied position 3. After that the cache can prove its old entry: every delete up to "
                     "position 3 has passed and the entry is still there.", 830, 15, step=20)


def _warm_panel(c: Canvas) -> None:
    g = _g("cold_region_warmup")
    zone(c, 20, 1110, 1780, 1390, "5. Warming a cold region from a warm one (cold_region_warmup.json)", "teal")
    y = _para(c, 40, 1146, _cap(g["setup"]) + ".", 820, 14, step=19) + 8
    for r in g["runs"]:
        bad = r["wrong_for_s"] > 0
        c.text(40, y, r["name"], 14, bold=True)
        end = f"v{r['cached_version']} cached, " + (f"wrong for {r['wrong_for_s']:g} s" if bad else "right")
        c.text(270, y, f"delete in eu-west {r['eu_west_delete_after_ms']:,.0f} ms, read {r['read_at_ms']:,.0f} ms: "
                       f"copy {r['copy_from_eu_west'].replace('_', ' ')};", 14, color=QUIET)
        c.text(870, y, end, 14, anchor="r", color=PAL["red" if bad else "green"][0])
        y += 28
    y = _para(c, 930, 1146, _cap(g["sweep_setup"]) + ".", 830, 14, step=19) + 8
    c.text(1080, y, "old values cached", 14, bold=True)
    c.text(1430, y, "good copies refused", 14, bold=True)
    y += 24
    top_w = max(r["wrong_entries"] for r in g["sweep"])
    top_r = max(r["refused_good"] for r in g["sweep"])
    for r in g["sweep"]:
        c.text(930, y + 2, r["guard"], 14)
        _bar(c, 1080, y, 250 * r["wrong_entries"] / top_w, 20, "red" if r["wrong_entries"] else "green", _n(r["wrong_entries"]), 14)
        _bar(c, 1430, y, 250 * r["refused_good"] / top_r, 20, "amber" if r["refused_good"] else "green", _n(r["refused_good"]), 14)
        y += 28


def algorithms() -> Canvas:
    c = Canvas(1470, "Cross-region cache: stale refills, ordering, markers, tokens, warm-up",
               "Every line is read from caching-layers/cross-region-cache/tests/regression/golden/ (manual clock). "
               "Red: an answer older than the main database.")
    _refill_panel(c)
    _order_panel(c)
    _marker_panel(c)
    _token_panel(c)
    _warm_panel(c)
    legend(c, [("red", "old value / stuck for a TTL"), ("amber", "costs extra"), ("green", "right"), ("gray", "stream arrival"),
               ("purple", "markers"), ("blue", "tokens"), ("teal", "warm-up")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
MODE_KIND = {"none": "red", "marker": "amber", "token": "blue", "both": "green", "main": "gray"}


def _lag_panel(c: Canvas) -> None:
    d = _g("lag_simulation")
    rows, w = d["results"], d["workload"]
    zone(c, 20, 140, 1780, 800, "1. Every protection as the replication lag grows (lag_simulation.json)", "blue")
    _para(c, 40, 176, f"{' and '.join(w['remote_regions'])}, {_n(w['reads_per_s_per_region'])} reads/s each, {_n(w['writes_per_s'])} "
                      f"writes/s in all regions together, {_n(w['keys'])} keys ({w['key_popularity']}), TTL {w['ttl_s']:g} s, "
                      f"{w['duration_s']:g} s. Far reads are answered by us-east.", 1700, 16)
    cols = [(230, "stale reads", "stale_pct", 30, "%"), (620, "writer sees an old value", "own_stale_pct", 100, "%"),
            (1010, "far reads", "far_pct", 100, "%"), (1400, "p99 latency", "p99_ms", 200, " ms")]
    for x, head, *_ in cols:
        c.text(x, 212, head, 16, bold=True)
    y = 246
    for lag in sorted({r["lag_ms"] for r in rows}):
        group = [r for r in rows if r["lag_ms"] == lag]
        c.text(40, y + 46, "lag " + (f"{lag / 1000:g} s" if lag >= 1000 else f"{lag:g} ms"), 16, bold=True)
        for r in group:
            c.text(160, y + 1, r["mode"], 14)
            for x, _, field, top, unit in cols:
                v = r[field]
                _bar(c, x, y, 240 * min(v, top * 1.12) / top, 17, MODE_KIND[r["mode"]], f"{v:.3g}{unit}", 13)
            y += 24
        y += 14


def _axes(c, x0, y0, x1, y1, seconds, top, ticks):
    c.line([(x0, y1), (x1, y1)], QUIET, 1.5)
    c.line([(x0, y0), (x0, y1)], QUIET, 1.5)
    for v in ticks:
        yy = y1 - (y1 - y0) * v / top
        if v:
            c.line([(x0, yy), (x1, yy)], GRID, 1)
        c.text(x0 - 8, yy - (14 if v == 0 else 8), _n(v), 13, anchor="r", color=QUIET)
    for t in range(0, seconds + 1, 10):
        c.text_c(x0 + (x1 - x0) * t / seconds, y1 + 14, f"{t} s", 13, color=QUIET)


def _series(c, rows, field, x0, y0, x1, y1, top, kinds):
    for r, kind in zip(rows, kinds):
        s = r["series"]
        pts = [(x0 + (x1 - x0) * (i + 0.5) / len(s), y1 - (y1 - y0) * min(v[field], top) / top) for i, v in enumerate(s)]
        c.line(pts, PAL[kind][0], 3)


def _event(c, x, y0, y1, label, ly):
    c.line([(x, y0), (x, y1)], QUIET, 1.5, dash=True)
    c.text(x + 5, ly, label, 13, color=QUIET, bg=WHITE)


def _loss_panel(c: Canvas) -> None:
    g = _g("marker_loss_simulation")
    t, rows = g["timeline_s"], g["results"]
    zone(c, 20, 820, 1780, 1290, "2. The marker node dies during a replication stall (marker_loss_simulation.json)", "red")
    c.text(40, 856, "Stale reads per second in eu-west", 15, bold=True)
    shown = [rows[0], rows[1], rows[2], rows[3]]
    kinds = ("purple", "amber", "red", "green")
    x0, y0, x1, y1, seconds, top = 100, 890, 1130, 1245, len(rows[0]["series"]), 350
    _axes(c, x0, y0, x1, y1, seconds, top, (0, 100, 200, 300))

    def px(s):
        return x0 + (x1 - x0) * s / seconds

    _event(c, px(t["replication_stalls"]), y0, y1, "replication stalls", y0 + 2)
    _event(c, px(t["markers_lost"]), y0, y1, "markers lost", y0 + 24)
    _event(c, px(t["replication_resumes"]), y0, y1, "replication resumes", y0 + 2)
    _event(c, px(t["deletes_arrive_again"] + t["ttl"]), y0, y1, f"TTL ({t['ttl']:g} s) has passed", y0 + 24)
    _series(c, shown, "stale", x0, y0, x1, y1, top, kinds)
    y = 860
    for r, kind in zip(rows, kinds + ("gray",)):
        c.line([(1170, y + 11), (1210, y + 11)], PAL[kind][0], 5)
        c.text(1220, y, _cap(r["name"]), 15, bold=True)
        stuck = f"; {_n(r['stuck_reads'])} behind the own replica, until {r['last_stuck_read_s']:g} s" if r["stuck_reads"] else ""
        c.text(1220, y + 21, f"{_n(r['stale_reads'])} stale, {_n(r['own_stale_reads'])} to the writer{stuck}", 13, color=QUIET)
        y += 50
    _para(c, 1170, y + 8, f"{rows[1]['markers_lost']} markers were lost. Without them every miss asks the stuck replica. When the "
                          "deletes of the catch-up are lost too, only the TTL removes what was cached. A token still sends "
                          "its writer to us-east: no old value for them. (Until 25 s the second line lies under the third; the fifth run is not drawn.)", 590, 14, step=19)


def _cut_panel(c: Canvas) -> None:
    g = _g("region_cut_simulation")
    t, rows = g["timeline_s"], g["results"]
    zone(c, 20, 1310, 1050, 1720, "3. eu-west cut off from us-east (region_cut_simulation.json)", "amber")
    x0, y0, x1, y1, seconds, top = 100, 1385, 1030, 1620, len(rows[0]["series"]), 1300
    c.text(40, 1348, "Per second: stale answers without a limit (red), with the limit (blue), reads refused by the limit (gray)", 14, bold=True)
    _axes(c, x0, y0, x1, y1, seconds, top, (0, 500, 1000))

    def px(s):
        return x0 + (x1 - x0) * s / seconds

    _event(c, px(t["cut_off"]), y0, y1, "cut off", y0 + 2)
    _event(c, px(t["cut_off"] + t["staleness_limit"]), y0, y1, f"{t['staleness_limit']:g} s limit", y0 + 2)
    _event(c, px(t["connected"]), y0, y1, "connected", y0 + 2)
    _series(c, [rows[1]], "refused_reads", x0, y0, x1, y1, top, ("gray",))
    _series(c, rows, "stale", x0, y0, x1, y1, top, ("red", "blue"))
    a, b = rows
    _para(c, 40, 1648, f"No limit: {_n(a['stale_reads'])} stale reads, none refused. Limit: {_n(b['stale_reads'])} stale, "
                       f"{_n(b['refused_reads'])} refused. Writes are refused either way ({_n(a['refused_writes'])} and {_n(b['refused_writes'])}). All caught up at "
                       f"{a['caught_up_s']:g} s, {a['wrong_entries_at_end'] + b['wrong_entries_at_end']} wrong entries left.", 990, 14, step=19)


def _capacity_panel(c: Canvas) -> None:
    g = _g("capacity")
    zone(c, 1070, 1310, 1780, 1720, "4. Capacity of one remote region (capacity.json)", "teal")
    y = _para(c, 1090, 1346, _cap(g["setup"]) + ".", 670, 14, step=19) + 12
    xs = [1090, 1430, 1550, 1680]
    for x, r in zip(xs[1:], g["rows"]):
        c.text(x, y, f"{r['scale']:g}x", 16, bold=True)
    lines = [("reads/s, writes/s", lambda r: f"{r['reads_per_s'] / 1000:g}k, {r['writes_per_s']:,.0f}"),
             ("markers alive", lambda r: _n(r["plan"]["markers_live"])),
             ("marker memory", lambda r: f"{r['plan']['marker_kb']:g} kB"),
             ("stream", lambda r: f"{r['plan']['stream_mbit_s']:g} Mbit/s"),
             ("parallel streams", lambda r: _n(r["plan"]["streams"])),
             ("backlog after the cut", lambda r: _n(r["plan"]["backlog_records"])),
             ("catch-up", lambda r: f"{r['plan']['catch_up_s']:g} s"),
             ("in flight if always main", lambda r: _n(r["plan"]["always_main_in_flight"]))]
    y += 30
    for name, f in lines:
        c.text(xs[0], y, name, 15)
        for x, r in zip(xs[1:], g["rows"]):
            c.text(x, y, f(r), 14, color=QUIET)
        y += 29


def scaling() -> Canvas:
    c = Canvas(1810, "Cross-region cache at scale: lag, a lost marker node, a region cut off",
               "Virtual-clock simulations that drive the real region code; numbers read from "
               "caching-layers/cross-region-cache/tests/regression/golden/.")
    _lag_panel(c)
    _loss_panel(c)
    _cut_panel(c)
    _capacity_panel(c)
    legend(c, [("red", "none / markers and deletes lost"), ("amber", "marker / markers lost"), ("blue", "token"), ("green", "both"),
               ("gray", "always main / refused"), ("purple", "markers kept")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

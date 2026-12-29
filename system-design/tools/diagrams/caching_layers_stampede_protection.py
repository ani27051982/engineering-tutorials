"""Diagrams of system-design/caching-layers/stampede-protection (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
caching-layers/stampede-protection/tests/regression/golden/*.json, so the
images show what the lesson code produced (the reproduced stampede, the
lease and fencing trace, stale-while-revalidate, XFetch and jitter, and the
virtual-clock simulations of 100 instances, a fleet-wide flush and a
warm-up after a deploy).

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "caching-layers/stampede-protection"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=17, color=QUIET, step=24):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=15):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _n(v):
    return f"{v:,.0f}"


def _cap(s):
    return s[:1].upper() + s[1:]


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(950, "Cache stampede protection: one app instance, the shared cache, the lease service",
               "caching-layers/stampede-protection/ (Go, standard library). 100 app instances share one sharded "
               "cache, one lease service and one database.")
    cl = box(c, 30, 165, 230, 275, "Clients", ["20,000 req/s,", "1,000 hot keys"], "gray")
    mt = box(c, 30, 370, 230, 520, "GET /metrics", ["recomputes,", "waiters,", "lease calls,", "DB in flight"], "green",
             title_size=20, line_size=17)
    zone(c, 290, 140, 1010, 850, "App instance (service.go), one of 100", "blue")
    hd = box(c, 310, 180, 990, 275, "HTTP handler",
             ["GET /items/{key}?mode=none|singleflight|lease|xfetch|stale|all", "request id, one JSON log line"],
             "blue", title_size=20, line_size=16)
    en = box(c, 310, 335, 990, 580, "Engine (engine.go): one state machine per instance",
             ["1. fresh: hit; XFetch may recompute early (beta, delta)",
              "2. past soft TTL, inside stale window: answer stale, refresh in background",
              "3. miss: join this instance's flight for the key (singleflight)",
              "4. the flight's leader asks for the lease; busy: poll the cache",
              "5. store with a jittered TTL and the lease's fencing token"],
             "blue", title_size=20, line_size=17)
    nc = box(c, 310, 660, 522, 812, "Near cache (L1)", ["hottest keys only,", "kept for 1 s; spares", "their one shard"],
             "teal", title_size=19, line_size=17)
    hk = box(c, 544, 660, 756, 812, "Hot keys", ["hotkeys.go: a top-K", "tracker feeds the", "refresh-ahead job"],
             "amber", title_size=19, line_size=17)
    wm = box(c, 778, 660, 990, 812, "Warmer + ramp", ["after a deploy or flush:", "load hottest first,",
                                                        "then shift traffic"],
             "amber", title_size=19, line_size=16)
    c.text_c(650, 830, "hotkeys.go: these three run in the simulation and the examples, not in make run", 16, color=QUIET)
    ls = box(c, 1150, 140, 1710, 260, "Lease service (lease.go)",
             ["one holder per key, lease TTL 1 s,", "token grows on every grant (fencing)"], "purple",
             title_size=20, line_size=17)
    zone(c, 1150, 310, 1710, 560, "Shared cache (store.go): 8 shards on a hash ring", "teal", size=18)
    c.text(1168, 348, "consistent hashing, 64 vnodes each (ring.go)", 17, color=QUIET)
    for x0, name in ((1168, "shard-0"), (1346, "shard-1"), (1540, "shard-7")):
        box(c, x0, 390, x0 + 152, 535, name, ["soft TTL,", "hard TTL,", "fence, version"], "teal", title_size=18,
            line_size=16)
    c.text_c(1519, 460, "...", 22, color=QUIET)
    dbb = box(c, 1150, 620, 1710, 710, "Database (db.go fake)",
              ["500 connections x 200 ms = 2,500 recomputes/s at most"], "red", title_size=20, line_size=17)
    wr = box(c, 1150, 755, 1710, 850, "Writer",
             ["1 updates the row, 2 drops the lease,", "3 deletes the entry and raises the fence"], "gray",
             title_size=20, line_size=17)

    c.arrow([(cl.x1, 220), (hd.x0, 220)])
    c.text_c(260, 202, "HTTP", 16, color=QUIET)
    c.arrow([(hd.x0, 255), (262, 255), (262, 445), (mt.x1, 445)])
    c.text(252, 312, "exposes", 17, color=QUIET, anchor="r")
    c.arrow([(en.cx, hd.y1), (en.cx, en.y0)])
    c.arrow([(en.x1, 375), (1080, 375), (1080, 200), (ls.x0, 200)], "lease", at=(1080, 288), label_size=17)
    c.arrow([(en.x1, 450), (1150, 450)], both=True)
    c.text_c(1080, 432, "get / put", 17, color=QUIET)
    c.arrow([(en.x1, 540), (1080, 540), (1080, 665), (dbb.x0, 665)], "recompute", at=(1080, 602), label_size=17)
    c.arrow([(nc.cx, en.y1), (nc.cx, nc.y0)], both=True)
    c.text(nc.cx + 12, 610, "get / put", 17, color=QUIET)
    c.arrow([(hk.cx, hk.y0), (hk.cx, en.y1)], dash=True)
    c.text(hk.cx + 12, 610, "refresh ahead", 17, color=QUIET)
    c.arrow([(wm.cx, wm.y0), (wm.cx, en.y1)], dash=True)
    c.text(wm.cx + 12, 610, "warm-up", 17, color=QUIET)
    c.arrow([(1430, wr.y0), (1430, dbb.y1)])
    c.text(1442, 725, "1", 17, color=QUIET, bold=True)
    c.arrow([(wr.x1, 820), (1768, 820), (1768, 200), (ls.x1, 200)])
    c.text(1777, 660, "2", 17, color=QUIET, bold=True)
    c.arrow([(wr.x1, 785), (1738, 785), (1738, 460), (1710, 460)])
    c.text(1747, 660, "3", 17, color=QUIET, bold=True)
    legend(c, [("blue", "request path"), ("purple", "lease"), ("teal", "cache"), ("red", "database"),
               ("amber", "hot keys / warm-up"), ("green", "metrics"), ("gray", "outside"), ("arrow", "call"),
               ("dash", "background")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
MODE_KIND = {"none": "red", "singleflight": "amber", "lease": "purple", "stale": "teal", "all": "green"}


def _stampede_panel(c: Canvas) -> None:
    s = _g("stampede_reproduced")
    zone(c, 20, 140, 890, 700, "1. The stampede, reproduced (stampede_reproduced.json)", "red")
    y = _para(c, 40, 176, _cap(s["setup"]) + ".", 830, 16, step=22)
    y += 10
    for m in s["modes"]:
        ans = ", ".join(f"{k} {v}" for k, v in sorted(m["answers"].items(), key=lambda kv: -kv[1]))
        c.text(40, y, m["mode"], 16, bold=True)
        c.text(200, y + 1, ans, 15, color=QUIET)
        _bar(c, 40, y + 26, 7 * m["db_queries"], 24, MODE_KIND[m["mode"]],
             f"{m['db_queries']} DB read{'s' if m['db_queries'] != 1 else ''}, p50 {m['p50_ms']:.0f} ms, max {m['max_ms']:.0f} ms", 14)
        y += 72
    _para(c, 40, y + 4, "Singleflight is per instance: 5 instances, 5 reads. The lease makes it one read for the "
                        "fleet. Serving stale stops the waiting: every answer in 1 ms.", 830, 15, step=21)


def _lease_panel(c: Canvas) -> None:
    f = _g("lease_fencing")
    zone(c, 910, 140, 1780, 700, "2. Lease expiry, a crash, a pause, fencing (lease_fencing.json)", "purple")
    y = _para(c, 930, 176, _cap(f["setup"]) + ".", 830, 15, step=21)
    y += 6
    for st in f["steps"]:
        s = f"{st['at_s']:.1f} s  {st['who']}: {st['action']} -> {st['result']}"
        color = PAL["red"][0] if ("fenced" in st["result"] or "ignored" in st["result"]) else QUIET
        if "stored" in st["result"]:
            color = PAL["green"][0]
        lines = wrap(s, 14, 830)
        for i, line in enumerate(lines):
            c.text(930 + (24 if i else 0), y, line, 14, color=color)
            y += 19
    y += 8
    g = f["cache_at_end"]
    ng = f["cache_at_end_without_guards"]
    y = _para(c, 930, y, f"With fencing and version checks: {g['note']}. Without them: the cache keeps "
                         f"{ng['value']} after v3 was written, until the TTL ends.", 830, 15, step=20)
    cnt = f["lease_service_counts"]
    c.text(930, y + 4, "lease calls: " + ", ".join(f"{k} {v}" for k, v in sorted(cnt.items())), 14, color=QUIET)


def _swr_panel(c: Canvas) -> None:
    s = _g("stale_while_revalidate")
    zone(c, 20, 720, 890, 1230, "3. Stale-while-revalidate and stale-if-error", "teal")
    _para(c, 40, 756, _cap(s["setup"]) + f" ({s['queries']} successful database reads).", 830, 15, step=21)
    kinds = {"recomputed": "blue", "hit": "green", "stale": "amber", "error": "red"}
    y = 810
    for r in s["rows"]:
        c.text(40, y + 6, f"{r['at_s']:g} s", 15, mono=True)
        chip(c, 120, y, r["answer"], kinds[r["answer"]], size=14, h=28, pad=8)
        val = r["value"] if r["answer"] == "error" else f"{r['value']}, age {r['age_s']:g} s"
        c.text(250, y + 5, val, 15)
        note = r["note"] + (f"; {r['refresh']}" if r.get("refresh") else "")
        line = wrap(note, 13, 600)[0]
        if line != note:
            line = line.rstrip(" ,;:") + " ..."
        c.text(250, y + 27, line, 13, color=QUIET)
        y += 52


def _xfetch_panel(c: Canvas) -> None:
    x = _g("xfetch_beta")
    j = _g("jitter_and_hot_keys")
    zone(c, 910, 720, 1780, 1230, "4. XFetch (xfetch_beta.json) and TTL jitter", "amber")
    _para(c, 930, 756, "Chance one request recomputes early: exp(-time left / (delta x beta)), delta 200 ms.",
          830, 15, step=21)
    lefts = sorted({p["time_left_ms"] for p in x["probability"]}, reverse=True)
    betas = sorted({p["beta"] for p in x["probability"]})
    y = 790
    c.text(930, y, "time left", 15, bold=True)
    for i, t in enumerate(lefts):
        c.text(1080 + i * 130, y, f"{t} ms", 15, bold=True)
    for b in betas:
        y += 30
        c.text(930, y, f"beta {b:g}", 15)
        for i, t in enumerate(lefts):
            p = [q for q in x["probability"] if q["beta"] == b and q["time_left_ms"] == t][0]["chance_pct"]
            _bar(c, 1080 + i * 130, y + 2, 0.5 * p, 18, "amber", f"{p:g}%", 13)
    y += 44
    c.text(930, y, "Per expiry, no lock:", 15, bold=True)
    y += 26
    for rate in (10, 1000):
        rows = [r for r in x["cycles"] if r["rate_per_s"] == rate]
        parts = ", ".join(f"beta {r['beta']:g}: {r['recomputes_per_cycle']:g} recomputes, "
                          f"{r['requests_that_found_it_expired']} saw it expired" for r in rows)
        y = _para(c, 930, y, f"{rate} req/s: {parts}.", 830, 14, color=QUIET, step=19)
        y += 4
    y += 8
    c.text(930, y, j["jitter_setup"] + ": keys expiring in the busiest second", 15, bold=True)
    y += 28
    for r in j["jitter"]:
        c.text(930, y + 2, f"jitter {r['jitter_pct']}%", 15)
        _bar(c, 1060, y, 0.45 * r["keys_expiring_in_busiest_second"], 22, "amber",
             f"{_n(r['keys_expiring_in_busiest_second'])} keys (first at {r['first_expiry_s']:g} s)", 14)
        y += 32


def algorithms() -> Canvas:
    c = Canvas(1320, "Stampede protection: singleflight, lease and fencing, serving stale, XFetch, jitter",
               "Every number is read from caching-layers/stampede-protection/tests/regression/golden/ (manual or "
               "virtual clock, fixed seeds).")
    _stampede_panel(c)
    _lease_panel(c)
    _swr_panel(c)
    _xfetch_panel(c)
    legend(c, [("red", "no protection / fenced"), ("amber", "singleflight / stale / early"), ("purple", "lease"),
               ("teal", "stale per instance"), ("green", "all / stored / hit"), ("blue", "recomputed")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
ROW_KIND = {"none": "red", "singleflight": "amber", "lease": "purple", "xfetch (beta 1)": "blue",
            "stale-while-revalidate": "teal", "lease + refresh-ahead (top 100)": "gray", "all + jitter": "green"}


def _modes_panel(c: Canvas) -> None:
    d = _g("load_test_simulation")
    rows, w = d["results"], d["workload"]
    zone(c, 20, 140, 1780, 600, "1. Every protection on the same fleet (load_test_simulation.json)", "blue")
    _para(c, 40, 176, f"{w['instances']} instances, {_n(w['requests_per_s'])} req/s, {_n(w['hot_keys'])} hot keys "
                      f"(Zipf), all written at t = 0 with TTL {w['ttl_s']:g} s, recompute {w['recompute_ms']} ms, "
                      f"{w['db_connections']} DB connections ({_n(w['db_max_qps'])} recomputes/s at most), "
                      f"{w['duration_s']:g} s: two expiry waves (with jitter a third begins).", 1700, 16)
    heads = [(40, "configuration"), (380, "peak DB queries/s (busiest 100 ms)"), (900, "p99 latency"),
             (1290, "stale answers"), (1470, "recomputes per expiry")]
    for x, h in heads:
        c.text(x, 236, h, 16, bold=True)
    mx_q = max(r["peak_db_qps"] for r in rows)
    mx_p = max(r["p99_ms"] for r in rows)
    y = 270
    for r in rows:
        kind = ROW_KIND[r["name"]]
        c.text(40, y + 2, r["name"], 15)
        _bar(c, 380, y, 400 * r["peak_db_qps"] / mx_q, 22, kind, _n(r["peak_db_qps"]), 14)
        _bar(c, 900, y, 290 * r["p99_ms"] / mx_p, 22, kind, f"{r['p99_ms']:g} ms", 14)
        c.text(1290, y + 2, _n(r["stale_responses"]), 15, mono=True)
        c.text(1470, y + 2, f"{r['recomputes_per_expiry']:.2f} (max {r['max_recomputes_one_expiry']})", 15, mono=True)
        y += 38
    _para(c, 40, y + 12, "The lease makes it one recompute per expiry for the whole fleet; serving stale takes the "
                         "wait off the request path; refresh-ahead and jitter take the synchronized expiry away. "
                         "All together: the lowest peak and a flat tail.", 1700, 15)


SERIES = [("none", "red"), ("singleflight", "amber"), ("lease", "purple"), ("xfetch (beta 1)", "blue"),
          ("all + jitter", "green")]


def _series_panel(c: Canvas) -> None:
    d = _g("load_test_simulation")
    by = {r["name"]: r for r in d["results"]}
    step = by["none"]["series_step_s"]
    cap = d["workload"]["db_max_qps"]
    zone(c, 20, 620, 1780, 1080, "2. Database queries sent per second over time (0.5 s buckets, log scale)", "red")
    x0, x1, y0, y1 = 140, 1460, 680, 1030
    lo, hi = 0.0, math.log10(30000)

    def py(v):
        return y1 - (y1 - y0) * (math.log10(max(v, 1)) - lo) / (hi - lo)

    n = len(by["none"]["db_qps_series"])

    def px(i):
        return x0 + (x1 - x0) * i / (n - 1)

    c.line([(x0, y1), (x1, y1)], QUIET, 1.5)
    c.line([(x0, y0), (x0, y1)], QUIET, 1.5)
    for v in (10, 100, 1000, 10000):
        c.line([(x0, py(v)), (x1, py(v))], (229, 231, 235), 1)
        c.text(x0 - 12, py(v) - 9, _n(v), 14, anchor="r", color=QUIET)
    for t in range(0, int(n * step) + 1, 5):
        i = t / step
        if i <= n - 1:
            c.text_c(px(i), y1 + 16, f"{t} s", 14, color=QUIET)
    c.line([(x0, py(cap)), (x1, py(cap))], PAL["red"][0], 2, dash=True)
    c.text(x0 + 10, py(cap) - 24, f"database capacity {_n(cap)}/s: above it, queries queue", 14, color=PAL["red"][0],
           bg=WHITE)
    for name, kind in SERIES:
        pts = [(px(i), py(v)) for i, v in enumerate(by[name]["db_qps_series"])]
        c.line(pts, PAL[kind][0], 3)
    y = 690
    for name, kind in SERIES:
        c.line([(1500, y + 10), (1545, y + 10)], PAL[kind][0], 4)
        c.text(1555, y, name, 15)
        y += 30
    _para(c, 1500, y + 10, "Without jitter every key expires at 10 s, and again 10 s after its refill; with it "
                           "(and XFetch) the recomputes spread over seconds.", 260, 14, step=19)


def _fleet_panel(c: Canvas) -> None:
    rows = _g("instances_simulation")["results"]
    zone(c, 20, 1100, 890, 1580, "3. Fleet size and a slow lock service (instances_simulation.json)", "purple")
    _para(c, 40, 1136, "First expiry wave only. Bars: the most recomputes of one key in one expiry.", 830, 15)
    mx = max(r["max_recomputes_one_expiry"] for r in rows)
    y = 1174
    for r in rows:
        kind = "purple" if r["mode"] == "lease" and r["fail_open_recomputes"] == 0 else "amber"
        if r["fail_open_recomputes"]:
            kind = "red"
        c.text(40, y, r["name"], 15, bold=True)
        extra = f", fail-open {_n(r['fail_open_recomputes'])}" if r["fail_open_recomputes"] else ""
        _bar(c, 40, y + 24, 300 * r["max_recomputes_one_expiry"] / mx, 22, kind,
             f"max {r['max_recomputes_one_expiry']}, mean {r['recomputes_per_expiry']:.2f}, p99 {r['p99_ms']:g} ms{extra}",
             14)
        y += 64


def _flush_panel(c: Canvas) -> None:
    d = _g("flush_simulation")
    rows = d["results"]
    zone(c, 910, 1100, 1780, 1580, "4. Flush, deploy, warm-up (flush_simulation.json)", "amber")
    _para(c, 930, 1136, "The whole cache is emptied at 3 s, or traffic moves to a new empty cluster.", 830, 15)
    mx = max(r["peak_db_qps"] for r in rows)
    y = 1174
    for r in rows:
        kind = "red" if r["mode"] == "none" else ("amber" if r["mode"] == "singleflight" else "purple")
        if r["max_db_queue"] == 0:
            kind = "green"
        name = r["name"].replace("new cluster: ", "deploy: ")
        c.text(930, y, name, 15, bold=True)
        _bar(c, 930, y + 24, 300 * r["peak_db_qps"] / mx, 22, kind,
             f"peak {_n(r['peak_db_qps'])}/s, p99 {r['p99_ms']:g} ms, recovered in {r.get('recover_s', 0):g} s", 14)
        y += 64


def scaling() -> Canvas:
    c = Canvas(1660, "Stampede protection at scale: 100 instances, 20,000 req/s, 1,000 hot keys",
               "Virtual-clock simulations that drive the real engine, store and lease service; numbers read from "
               "caching-layers/stampede-protection/tests/regression/golden/.")
    _modes_panel(c)
    _series_panel(c)
    _fleet_panel(c)
    _flush_panel(c)
    legend(c, [("red", "none / fail open"), ("amber", "singleflight"), ("purple", "lease"), ("blue", "XFetch"),
               ("teal", "stale"), ("gray", "refresh-ahead"), ("green", "all + jitter / warm-up")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

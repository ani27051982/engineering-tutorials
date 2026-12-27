"""Scaling diagram of system-design/video-streaming (Node.js): docs/scaling.{svg,png}.

Shows the YouTube style deployment (resumable upload, the transcode DAG on a
leased worker pool, the publishing state machine, the multi-tier CDN with
request collapsing, sharded view counters and the feed), the load-test
results and the capacity plan. Every number is read from the lesson's golden
files (load_test.json, transcode_dag.json, views.json, cdn_tiers.json,
capacity_at_scale.json), so the image always matches what the code produced.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, ZONE_FILL, Canvas, box, chip, golden, legend, zone

PATTERN = "video-streaming"

RUNGS = ["240p", "480p", "720p"]


def _fmt(n: float) -> str:
    return f"{n:,.0f}" if n >= 100 else f"{n:g}"


def _bars(c: Canvas, x0, x1, top, bottom, title, rows, kinds):
    """A small bar chart: rows are (label, value); labels are listed under it."""
    c.text(x0, top - 48, title, 19, bold=True)
    peak = max(v for _, v in rows) or 1
    slot = (x1 - x0) / len(rows)
    c.line([(x0, bottom), (x1 - 10, bottom)], QUIET, 2)
    for i, (_, v) in enumerate(rows):
        stroke, fill = PAL[kinds[i]]
        bx0 = x0 + i * slot + 14
        bx1 = bx0 + slot - 34
        h = max(3, (bottom - top - 30) * v / peak)
        c.rect(bx0, bottom - h, bx1, bottom, 6, fill, stroke, 2.2)
        c.text_c((bx0 + bx1) / 2, bottom - h - 16, _fmt(v), 17, bold=True)
        c.text_c((bx0 + bx1) / 2, bottom + 18, str(i + 1), 17, color=QUIET)
    for i, (label, _) in enumerate(rows):
        c.text(x0, bottom + 40 + i * 24, f"{i + 1}. {label}", 16, color=QUIET)


def scaling() -> Canvas:
    load = golden(PATTERN, "load_test.json")
    dag = golden(PATTERN, "transcode_dag.json")
    views = golden(PATTERN, "views.json")
    tiers = golden(PATTERN, "cdn_tiers.json")
    cap = golden(PATTERN, "capacity_at_scale.json")[0]
    tw, dw, vw = (load[k]["workload"] for k in ("transcode", "delivery", "views"))
    tr, dr, vr = (load[k]["results"] for k in ("transcode", "delivery", "views"))
    storm = {s["collapse"]: s for s in tiers["storm"]}

    c = Canvas(1750, "Video streaming at scale: a YouTube style system",
               "Scaled parts of video-streaming/ (Node.js). Numbers come from tests/regression/golden/*.json.")

    # 1. Upload, transcode, publish ------------------------------------------------
    zone(c, 20, 130, 1780, 612, "1. Upload, transcode and publish", "amber")
    cr = box(c, 40, 200, 210, 300, "Creator", ["one big file"], "gray")
    up = box(c, 250, 180, 560, 330, "Resumable upload", ["PATCH at Upload-Offset", "409 gives the real offset",
                                                         "a retried chunk is a no-op"], "blue", title_size=20, line_size=16)
    fp = box(c, 250, 390, 560, 510, "Fingerprint check", ["SHA-256 of the file;", "content on the block list: refused;",
                                                          "every takedown adds its file"],
             "red", title_size=20, line_size=16)

    c.rect(600, 170, 1430, 592, 16, WHITE, PAL["amber"][0], 1.6)
    c.text(617, 180, "Transcode DAG on a leased worker pool (dag.js)", 18, bold=True, color=PAL["amber"][0])
    c.rect(612, 208, 1420, 440, 12, ZONE_FILL, PAL["amber"][0], 1.4)
    sp = box(c, 624, 246, 732, 332, "split", [f"{dag['plan']['chunks']} chunks,", "30 s max"], "amber", title_size=19, line_size=16)
    md = box(c, 1276, 246, 1408, 332, "metadata", ["then ready"], "green", title_size=19, line_size=16)
    th = box(c, 820, 380, 1050, 428, "thumbnail", [], "amber", title_size=18)
    rows_y = [237, 289, 341]
    c.line([(754, rows_y[0]), (754, rows_y[-1])])
    c.line([(1240, rows_y[0]), (1240, rows_y[-1])])
    c.line([(sp.x1, 289), (754, 289)])
    for r, y in zip(RUNGS, rows_y):
        c.rect(786, y - 22, 1062, y + 22, 10, WHITE, PAL["amber"][0], 1.6)
        c.text(796, y - 9, r, 16, bold=True, color=QUIET)
        for i in range(4):
            chip(c, 848 + i * 52, y - 15, f"c{i}", "amber", size=15, h=30, pad=13)
        stitch = chip(c, 1112, y - 15, f"stitch {r}", "purple", size=15, h=30, pad=10)
        c.arrow([(754, y), (786, y)])
        c.arrow([(1062, y), (stitch.x0, y)])
        c.line([(stitch.x1, y), (1240, y)])
    c.arrow([(1240, 289), (md.x0, 289)])
    c.arrow([(sp.cx, sp.y1), (sp.cx, th.cy), (th.x0, th.cy)])
    c.arrow([(th.x1, th.cy), (md.cx, th.cy), (md.cx, md.y1)])

    prio = tr[2]
    wk = box(c, 620, 482, 1410, 580, f"{tw['workers']} workers, lease {tw['leaseMs'] // 1000} s, heartbeat "
                                     f"{tw['heartbeatMs'] // 1000} s, {tw['maxAttempts']} attempts",
             [f"crash: lease expires, task re-queued ({prio['leaseExpiries']} times); late replies fenced "
              f"({prio['staleRejected']})",
              "priority classes: popular 4 : short 2 : normal 1 (weighted round robin)"],
             "amber", title_size=18, line_size=16)

    ps = box(c, 1470, 180, 1760, 330, "Publish states", ["uploaded, processing,", "ready, failed, blocked;",
                                                          "idempotent step ids"], "purple", title_size=20, line_size=16)
    st = box(c, 1470, 380, 1760, 580, "Object storage", ["every rung + source, x1.5;",
                                                         f"{cap['storedGbPerHourWithSourceAndCoding']:g} GB per hour",
                                                         f"{cap['storagePBPerDay']:g} PB a day at scale"],
             "green", title_size=20, line_size=16)

    c.arrow([(cr.x1, 250), (up.x0, 250)])
    c.arrow([(up.cx, up.y1), (up.cx, fp.y0)])
    c.text(up.cx + 14, 356, "last chunk", 17, color=QUIET)
    c.arrow([(fp.x1, 450), (580, 450), (580, 289), (sp.x0, 289)])
    c.arrow([(md.x1, 289), (ps.x0, 289)])
    c.arrow([(wk.cx, wk.y0), (wk.cx, 440)])
    c.text(wk.cx + 14, 451, "claim a task with a lease", 16, color=QUIET)
    c.arrow([(wk.x1, wk.cy), (st.x0, wk.cy)])

    # 2. Watching ---------------------------------------------------------------------
    regions, pops = dw["regions"], dw["regions"] * dw["popsPerRegion"]
    zone(c, 20, 637, 1780, 1072, "2. Watching: multi-tier CDN, view counting, the feed", "purple")
    vw_box = box(c, 40, 717, 210, 817, "Viewers", ["Zipf + a viral", "burst"], "gray", title_size=20, line_size=16)
    ed = box(c, 250, 687, 515, 827, f"{pops} edge PoPs", [f"{dw['edgeMiB']} MiB each,", "store after the",
                                                           "2nd request"], "purple", title_size=20, line_size=16)
    rg = box(c, 585, 687, 855, 827, f"{regions} regional caches", [f"{dw['regionalMiB'] // 1024} GiB each,",
                                                                    "the long tail"], "purple", title_size=20, line_size=16)
    sh = box(c, 925, 687, 1230, 827, "Origin shield", ["request collapsing:", "one fetch per object",
                                                      "however many wait"], "purple", title_size=20, line_size=16)
    og = box(c, 1470, 687, 1760, 827, "Origin", [f"{dw['originConcurrency']} concurrent fetches,", "then 503 and",
                                                 "the player retries"], "green", title_size=20, line_size=16)
    c.arrow([(vw_box.x1, 757), (ed.x0, 757)])
    c.arrow([(ed.x1, 757), (rg.x0, 757)])
    c.text_c(550, 739, "miss", 17, color=QUIET)
    c.arrow([(rg.x1, 757), (sh.x0, 757)])
    c.text_c(890, 739, "miss", 17, color=QUIET)
    c.arrow([(sh.x1, 757), (og.x0, 757)], f"storm: {storm['none']['originFetches']} -> "
                                          f"{storm['shield']['originFetches']} fetch", at=(1350, 737))
    c.arrow([(1615, st.y1), (1615, og.y0)])

    one, hot = vr
    de = box(c, 250, 867, 530, 1052, "Dedupe", ["event id: redelivery", "user + video: 1 h", "too short: not a view"],
             "teal", title_size=20, line_size=16)
    sc = box(c, 580, 867, 1040, 1052, f"Sharded counters, {vw['nodes']} nodes", ["hash ring, 64 vnodes each",
                                                                                f"hot video: {hot['viralFanout']} sub-counters",
                                                                                f"busiest node {one['busiestNodeWritesPerSec']:,}"
                                                                                f" -> {hot['busiestNodeWritesPerSec']:,} writes/s"],
             "teal", title_size=20, line_size=16)
    ag = box(c, 1090, 867, 1400, 1052, "Aggregator", [f"every {vw['aggregateEveryMs'] // 1000} s",
                                                      f"page count lag p99 {hot['lagS']['p99']:g} s",
                                                      "exact read: all sub-counters"], "teal", title_size=20, line_size=16)
    fd = box(c, 1470, 867, 1760, 1052, "Home feed, up next", ["subscriptions + popular,", "80 ms budget,",
                                                              "fallback: never empty"], "blue", title_size=20, line_size=16)
    c.arrow([(125, vw_box.y1), (125, 959), (de.x0, 959)], "view report", at=(125, 907))
    c.arrow([(de.x1, 959), (sc.x0, 959)])
    c.arrow([(sc.x1, 959), (ag.x0, 959)])
    c.arrow([(ag.x1, 959), (fd.x0, 959)])
    c.text_c(1435, 941, "views", 17, color=QUIET)

    # 3. Load test ----------------------------------------------------------------------
    zone(c, 20, 1097, 1780, 1526, f"3. make load-test on a virtual clock: {tw['uploadsPerSec']} upload/s for "
                                  f"{tw['durationSec']} s, {dw['sessionsPerSec']} sessions/s + a viral burst, "
                                  f"{vw['eventsPerSec']:,} view reports/s", "green")
    top, bottom = 1217, 1377
    _bars(c, 60, 600, top, bottom, "Transcode: ready p99 (s)", [(r["config"], r["readyS"]["p99"]) for r in tr],
          ["red", "amber", "green"])
    _bars(c, 660, 1260, top, bottom, "CDN: origin fetches of the viral video",
          [(r["config"], r["viralOriginFetches"]) for r in dr], ["red", "amber", "blue", "green"])
    _bars(c, 1320, 1760, top, bottom, "Views: busiest counter node (writes/s)",
          [(r["config"], r["busiestNodeWritesPerSec"]) for r in vr], ["red", "green"])

    # 4. Capacity --------------------------------------------------------------------------
    zone(c, 20, 1551, 1780, 1666, "4. Capacity at YouTube scale (capacity_at_scale.json)", "blue")
    x = 40
    for s in [f"{cap['uploadHoursPerMinute']} h uploaded per minute", f"{cap['storagePBPerDay']:g} PB stored a day",
              f"{cap['egressTbpsPeak']:g} Tbps peak egress", f"{cap['originEgressTbpsPeak']:g} Tbps from origin",
              f"{cap['transcodeWorkers']:,} transcode workers", f"{cap['viewEventsPerSecondPeak']:,} view reports/s"]:
        x = chip(c, x, 1601, s, "blue", size=16, h=32).x1 + 14

    legend(c, [("gray", "people"), ("amber", "transcode"), ("purple", "CDN tiers / publish"), ("teal", "view counting"),
               ("green", "storage / origin"), ("blue", "upload / feed"), ("red", "blocked / worst config"),
               ("arrow", "flow")])
    return c


DIAGRAMS = {"scaling": scaling}

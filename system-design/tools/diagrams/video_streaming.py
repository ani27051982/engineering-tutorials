"""Diagrams of system-design/video-streaming (Node.js): architecture and worked examples.

Every number in the algorithms image is read from
video-streaming/tests/regression/golden/*.json (ladder, playlists, the ABR
session, the CDN hit ratios and the Range cases).

Author: Animesh Kumar Dubey
"""

from render_diagrams import EDGE, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, zone

PATTERN = "video-streaming"

RUNG_KIND = {"240p": "gray", "360p": "teal", "480p": "blue", "720p": "purple", "1080p": "amber"}


def architecture() -> Canvas:
    c = Canvas(900, "Video streaming: upload, transcode, deliver",
               "video-streaming/ (Node.js, zero dependencies). Top row: one upload becomes a ladder of HLS renditions. "
               "Bottom row: viewers pull segments through a CDN.")
    cr = box(c, 30, 210, 215, 330, "Creator", ["uploads one file"], "gray")
    pl = box(c, 30, 590, 215, 710, "Player", ["abr.js: picks a", "rung per segment"], "gray", line_size=17)
    zone(c, 300, 150, 1780, 780, "Video service (service.js); the CDN tiers are simulated in-process (cdn.js)", "blue")
    api = box(c, 330, 210, 610, 330, "node:http handler", ["POST /videos -> 202", "GET playlists, segments"], "blue")
    q = box(c, 710, 210, 1010, 330, "TranscodePipeline", ["pipeline.js: job per rung,", "lowest rung first, retries"],
            "amber")
    enc = box(c, 1110, 210, 1410, 330, "Encode + segment", ["segmenter.js: 4 s segments", "on 2 s keyframes"], "amber")
    hls = box(c, 710, 410, 1010, 520, "HLS playlists", ["hls.js: master + media", "#EXTM3U text"], "amber")
    org = box(c, 1500, 400, 1750, 530, "Origin storage", ["the segments of", "every rendition"], "green")
    sh = box(c, 1110, 590, 1410, 710, "Origin shield", ["one LRU in front of", "the origin"], "purple")
    ed = box(c, 710, 590, 1010, 710, "Edge PoPs", ["pop-1, pop-2: LRU by", "bytes, near viewers"], "purple")
    rg = box(c, 330, 590, 610, 710, "Range requests", ["range.js: 206 Partial", "Content, 416"], "teal")

    c.arrow([(cr.x1, 270), (api.x0, 270)])
    c.arrow([(api.x1, 270), (q.x0, 270)])
    c.arrow([(q.x1, 270), (enc.x0, 270)])
    c.arrow([(enc.x1, 270), (org.cx, 270), (org.cx, org.y0)])
    c.arrow([(q.cx, q.y1), (q.cx, hls.y0)])
    c.arrow([(org.cx, org.y1), (org.cx, 650), (sh.x1, 650)])
    c.arrow([(sh.x0, 650), (ed.x1, 650)])
    c.arrow([(ed.x0, 650), (rg.x1, 650)])
    c.arrow([(rg.x0, 650), (pl.x1, 650)])
    c.arrow([(pl.cx, pl.y0), (pl.cx, 465), (hls.x0, 465)], "GET master / index.m3u8", at=(480, 465))
    for x, y, s in ((257, 250, "POST"), (660, 250, "enqueue"), (1060, 250, "runNext"), (1515, 250, "segments + bytes"),
                    (1060, 630, "miss fill"), (660, 630, "segment"), (257, 630, "bytes")):
        c.text_c(x, y, s, 17, color=QUIET)
    c.text(q.cx + 14, 360, "renditions done", 17, color=QUIET)
    c.text(org.cx + 14, 580, "miss fill", 17, color=QUIET)
    c.text(330, 735, "Players ask an edge first; an edge miss goes to the shield, a shield miss to the origin. "
                     "Every hop keeps a copy (LRU).", 17, color=QUIET)
    legend(c, [("blue", "API"), ("amber", "transcoding / packaging"), ("green", "source of truth"),
               ("purple", "CDN cache tier"), ("teal", "HTTP byte ranges"), ("gray", "outside the service"),
               ("arrow", "request / data flow")])
    return c


def algorithms() -> Canvas:
    c = Canvas(1460, "Video streaming: ladder, playlists, adaptive bitrate, CDN",
               "Read from video-streaming/tests/regression/golden/ (seeded segment sizes, scripted network "
               "trace, seeded request mix).")

    # 1. Ladder + playlist -------------------------------------------------------------
    ladder = golden(PATTERN, "ladder.json")
    zone(c, 20, 140, 960, 520, "1. Renditions ladder: never upscale (ladder.json)", "amber")
    y = 186
    all_rungs = [r.split()[0] for r in ladder[0]["renditions"]]
    for row in ladder[:4]:
        c.text(40, y + 6, f"source {row['source']}", 17, bold=True)
        have = {r.split()[0]: r for r in row["renditions"]}
        x = 270
        for rung in all_rungs:
            if rung in have:
                _, size, kbps = have[rung].split()
                b = chip(c, x, y, f"{rung} {kbps}", RUNG_KIND[rung], size=16)
            else:
                b = chip(c, x, y, f"{rung}: skipped", "gray", size=16)
            x = b.x1 + 10
        y += 56
    c.text(40, y + 4, "Bitrates include 128 kbps of audio. A 720p source gets no 1080p rung (it would", 16, color=QUIET)
    c.text(40, y + 26, "only be blurrier and bigger); widths stay even for H.264 4:2:0 chroma.", 16, color=QUIET)

    pls = golden(PATTERN, "playlists.json")
    zone(c, 980, 140, 1780, 520, "2. HLS media playlist, 240p of a 10 s video (playlists.json)", "blue")
    seg = golden(PATTERN, "segments.json")["timelines"][0]
    y = 186
    for line in [ln for ln in pls["media240p"] if ln]:
        c.text(1000, y, line, 16, mono=True)
        y += 24
    X = lambda ms: 1440 + ms * 320 / seg["durationMs"]  # noqa: E731
    t = 0
    c.text(1440, 186, f"{seg['durationMs'] // 1000} s cut every {seg['segmentMs'] // 1000} s,", 16, color=QUIET)
    c.text(1440, 208, f"on {seg['gopMs'] // 1000} s keyframes:", 16, color=QUIET)
    for i, ms in enumerate(seg["segments"]):
        stroke, fill = PAL["blue"]
        c.rect(X(t), 244, X(t + ms), 290, 6, fill, stroke, 2)
        c.text_c((X(t) + X(t + ms)) / 2, 267, f"{i}: {ms / 1000:g} s", 15)
        t += ms
    c.text(1440, 306, "TARGETDURATION is the", 16, color=QUIET)
    c.text(1440, 328, "longest segment, rounded up.", 16, color=QUIET)
    bw = pls["bandwidths"]
    c.text(1440, 372, "Master BANDWIDTH = peak:", 16, bold=True)
    y = 398
    for name, v in bw.items():
        c.text(1440, y, f"{name}: {v['peak'] / 1000:,.0f} kbps", 16, mono=True)
        y += 24

    # 3. ABR ---------------------------------------------------------------------------------
    abr = golden(PATTERN, "abr.json")
    steps = abr["adaptive"]["steps"]
    zone(c, 20, 550, 1780, 1060, "3. Adaptive bitrate over a scripted network trace (abr.json)", "purple")
    n = len(steps)
    X = lambda i: 200 + i * 1460 / n  # noqa: E731 - segment index -> x
    top, bottom, kmax = 600, 820, 7500
    Y = lambda k: bottom - k * (bottom - top) / kmax  # noqa: E731
    for k in range(0, kmax + 1, 1500):
        c.line([(X(0), Y(k)), (X(n), Y(k))], (229, 231, 235), 1.5)
        c.text(185, Y(k) - 10, f"{k:,}", 15, color=QUIET, anchor="r")
    c.text(40, 600, "kbps", 17, color=QUIET)
    for s in steps:
        r = s["rendition"]
        stroke, fill = PAL[RUNG_KIND[r]]
        c.rect(X(s["segment"]) + 4, Y(abr["bandwidths"][r] / 1000), X(s["segment"] + 1) - 4, Y(0), 4, fill, stroke, 2)
    pts = []
    for i, kbps in enumerate(abr["trace"]):
        pts += [(X(i), Y(kbps)), (X(i + 1), Y(kbps))]
    c.line(pts, PAL["red"][0], 3.5)
    # The player's throughput estimate before each segment, one dashed tick per segment.
    # (Separate short lines: a long dashed polyline would also work, but ticks read better per segment.)
    for s in steps:
        if s["estimateKbps"] is not None:
            c.line([(X(s["segment"]) + 2, Y(s["estimateKbps"])), (X(s["segment"] + 1) - 2, Y(s["estimateKbps"]))],
                   EDGE, 3, dash=True)
    c.text(X(9), 618, "network drops to 1,200 kbps, then 300, then recovers to 4,000", 16, color=PAL["red"][0], bg=WHITE)
    # Buffer level below.
    btop, bbot, bmax = 870, 990, 30_000
    YB = lambda ms: bbot - ms * (bbot - btop) / bmax  # noqa: E731
    for ms in (0, 10_000, 20_000, 30_000):
        c.line([(X(0), YB(ms)), (X(n), YB(ms))], (229, 231, 235), 1.5)
        c.text(185, YB(ms) - 10, f"{ms // 1000} s", 15, color=QUIET, anchor="r")
    c.text(40, 870, "buffer", 17, color=QUIET)
    c.line([(X(s["segment"] + 1), YB(s["bufferAfterMs"])) for s in steps], PAL["teal"][0], 3.5)
    for i in range(0, n + 1, 5):
        c.text_c(X(i), 1000 + 10, f"seg {i}", 15, color=QUIET)
    tot = {"adaptive": abr["adaptive"]["totals"], "fixedLowest": abr["fixedLowest"], "fixedHighest": abr["fixedHighest"]}
    y = 1034
    for label, key in [("adaptive", "adaptive"), ("always 240p", "fixedLowest"), ("always 1080p", "fixedHighest")]:
        t = tot[key]
        c.text({"adaptive": 40, "fixedLowest": 640, "fixedHighest": 1180}[key], y - 4,
               f"{label}: {t['averageKbps']:,} kbps avg, stalled {t['stallMs'] / 1000:,.1f} s", 16,
               bold=key == "adaptive", color=PAL["red"][0] if t["stallMs"] else QUIET)

    # 4. CDN ----------------------------------------------------------------------------------
    cdn = golden(PATTERN, "cdn.json")
    zone(c, 20, 1090, 1100, 1380, f"4. CDN: {cdn['requests']:,} segment requests, {cdn['pops']} PoPs (cdn.json)", "green")
    y = 1150
    total = cdn["requests"]
    for label, key in [("edges only", "withoutShield"), ("edges + shield", "withShield")]:
        v = cdn[key]
        c.text(40, y + 6, label, 17, bold=True)
        x = 220
        for tier, kind in [("edge", "purple"), ("shield", "blue"), ("origin", "red")]:
            count = v["servedBy"][tier]
            if not count:
                continue
            w = count * 740 / total
            stroke, fill = PAL[kind]
            c.rect(x, y, x + w, y + 34, 4, fill, stroke, 2)
            if w > 110:
                c.text_c(x + w / 2, y + 17, f"{tier} {count:,}", 16)
            else:
                c.text(x + w + 8, y + 7, f"{tier} {count:,}", 16)
            x += w
        c.text(40, y + 46, f"origin requests {v['originRequests']:,} ({v['originGB']} GB); edge hit ratio "
                           f"{v['edgeHitRatioPct']}%" + (f", shield hit ratio {v['shieldHitRatioPct']}%"
                                                         if v["shieldHitRatioPct"] is not None else ""), 16,
               color=QUIET)
        y += 100

    # 5. Range ---------------------------------------------------------------------------------
    rng = golden(PATTERN, "range.json")
    zone(c, 1120, 1090, 1780, 1380, "5. Range on a 1,000-byte segment (range.json)", "teal")
    y = 1132
    for case in rng[:7]:
        kind = "teal" if case["status"] == 206 else "red" if case["status"] == 416 else "gray"
        b = chip(c, 1140, y, f"Range: {case['header']}", "gray", size=15, h=28, mono=True)
        r = chip(c, 1440, y, str(case["status"]), kind, size=15, h=28, bold=True)
        c.arrow([(b.x1, b.cy), (r.x0, r.cy)])
        c.text(r.x1 + 10, y + 4, case["contentRange"] or "", 14, mono=True, color=QUIET)
        y += 34
    legend(c, [("gray", "240p"), ("teal", "360p / 206"), ("blue", "480p / shield"), ("purple", "720p / edge"),
               ("amber", "1080p"), ("red", "throughput / origin / 416"), ("dash", "estimate")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

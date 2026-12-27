"""Scaling diagram of system-design/url-shortener (Node.js): docs/scaling.{svg,png}.

Shows the scaled deployment (rate limits, TTL and negative caches, KGS ranges,
sharded and replicated storage with hot-link copies, the async click pipeline)
and the load-test results. Every measured number is read from the lesson's golden files
(load_test.json, sharding.json, hot_link.json, id_strategies.json), so the
results always match what the code produced. Settings (TTLs, batch size, vnodes)
are the defaults of buildScaledApp and are typed in here.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, zone

PATTERN = "url-shortener"

CONFIG_KIND = ["red", "amber", "blue", "green"]


def _fmt(n: float) -> str:
    return f"{n:,.0f}" if n >= 100 else f"{n:g}"


def scaling() -> Canvas:
    load = golden(PATTERN, "load_test.json")
    shard = golden(PATTERN, "sharding.json")
    hot = golden(PATTERN, "hot_link.json")
    ids = {row["strategy"]: row for row in golden(PATTERN, "id_strategies.json")}
    w = load["workload"]

    c = Canvas(1504, "URL shortener at scale: paths, partitions and the load test",
               "Scaled wiring of url-shortener/ (buildScaledApp). Measured numbers come from tests/regression/golden/*.json.")

    # 1. Deployment ---------------------------------------------------------------
    zone(c, 20, 130, 1780, 840, "1. Request paths: N app servers, 8 shards x (primary + 2 followers)", "blue")
    us = box(c, 45, 325, 200, 435, "Users", ["Zipf traffic"], "gray", line_size=16)
    bots = box(c, 45, 560, 200, 670, "Scanners", ["unknown codes"], "red", line_size=16)
    lb = box(c, 250, 435, 385, 560, "LB", ["trusted proxy"], "gray", line_size=16)

    c.rect(435, 185, 1288, 640, 16, WHITE, PAL["gray"][0], 1.6)
    c.text(452, 195, "App server (one of N, same code)", 18, bold=True, color=QUIET)
    rl = box(c, 450, 240, 670, 360, "Per-IP rate limit", ["token buckets in an LRU"], "amber", title_size=19, line_size=16)
    pc = box(c, 739, 240, 954, 360, "Cache, TTL 5 min", ["L1 in process, hot links", "end up on every server"], "blue",
             title_size=19, line_size=16)
    nc = box(c, 1024, 240, 1273, 360, "Negative cache, 10 s", ["own LRU: scans cannot", "evict hot links"], "blue",
             title_size=19, line_size=16)
    cp = box(c, 450, 490, 670, 610, "Click producer", ["batch 100 or 1 s"], "teal", title_size=19, line_size=16)
    bl = box(c, 739, 490, 954, 610, "Blocked domains", ["on create and redirect"], "amber", title_size=19, line_size=16)
    kg = box(c, 1024, 490, 1273, 610, "Range ids + Feistel", ["7-char, non-sequential"], "purple", title_size=19, line_size=16)

    # Click pipeline and id ranges, below the app server.
    br = box(c, 450, 705, 670, 815, "Broker log", ["at-least-once", "delivery"], "teal", title_size=19, line_size=16)
    co = box(c, 240, 705, 420, 815, "Consumer", ["dedupes by", "event id"], "teal", title_size=19, line_size=16)
    an = box(c, 45, 705, 205, 815, "Click counts", ["read by", "GET /stats/:code"], "teal", title_size=19, line_size=16)
    kgs = ids["kgs-ranges"]
    ks = box(c, 933, 705, 1206, 815, "Key generation service",
             [f"{kgs['rangesIssued']} ranges, {kgs['coordinationCalls']} durable writes",
              f"{kgs['idsLostToCrashes']:,} ids lost, {kgs['duplicates']} duplicates"], "purple", title_size=19, line_size=16)

    # Sharded storage.
    c.rect(1390, 185, 1760, 640, 16, WHITE, PAL["green"][0], 1.6)
    c.text(1407, 195, "Sharded store: consistent hash", 17, bold=True, color=PAL["green"][0])
    c.text(1407, 217, "ring, 64 vnodes per shard", 17, bold=True, color=PAL["green"][0])
    for i in range(8):
        col, row = i % 2, i // 2
        x0, y0 = 1407 + col * 173, 250 + row * 71
        box(c, x0, y0, x0 + 163, y0 + 62, f"s{i}", ["p  r1  r2"], "green", title_size=18, line_size=16)
    for i, line in enumerate(("Read a follower; on 'not found' ask the", "primary (only it may say 404). Writes:",
                              "conditional insert on the primary,", "async replication.")):
        c.text(1407, 539 + i * 23, line, 16, color=QUIET)

    hw, hr = hot["withoutReplication"], hot["withReplication"]
    hb = box(c, 1231, 705, 1491, 815, "Hot-link replication",
             [f"viral link: {hw['nodesServing']} node -> {hr['nodesServing']} nodes",
              f"busiest {hw['maxNodeReads']:,} -> {hr['maxNodeReads']:,} reads"], "amber", title_size=19, line_size=16)
    a = shard["addShard"]
    rb = box(c, 1501, 705, 1760, 815, "Add shard s8",
             [f"ring moves {a['movedPct']:g}% of keys", f"hash % N would move {shard['moduloMovedPct']:g}%"],
             "green", title_size=19, line_size=16)

    create = PAL["purple"][0]
    c.arrow([(us.x1, us.cy), (225, us.cy), (225, 470), (lb.x0, 470)])
    c.arrow([(bots.x1, bots.cy), (225, bots.cy), (225, 525), (lb.x0, 525)])
    c.arrow([(lb.x1, lb.cy), (411, lb.cy), (411, rl.cy), (rl.x0, rl.cy)])
    c.arrow([(rl.x1, rl.cy), (pc.x0, pc.cy)])
    c.arrow([(pc.x1, pc.cy), (nc.x0, nc.cy)])
    c.text_c(990, pc.cy - 17, "miss", 17, color=QUIET)
    c.arrow([(nc.x1, nc.cy), (1390, nc.cy)])
    c.text_c(1339, nc.cy - 17, "miss", 17, color=QUIET)
    c.arrow([(847, pc.y1), (847, bl.y0)])
    c.text(859, 380, "found", 17, color=QUIET)
    c.arrow([(1390, 425), (900, 425), (900, bl.y0)], "found in the store", at=(1130, 425), label_size=17)
    c.arrow([(bl.x0, bl.cy), (cp.x1, cp.cy)])
    c.text_c(703, bl.cy - 17, "click", 17, color=QUIET)
    c.arrow([(rl.cx, rl.y1), (rl.cx, 425), (795, 425), (795, bl.y0)], "create", at=(680, 425), color=create, label_size=17)
    c.arrow([(bl.x1, bl.cy), (kg.x0, kg.cy)], color=create)
    c.arrow([(kg.x1, kg.cy), (1390, kg.cy)], color=create)
    c.text_c(1339, kg.cy - 17, "insert", 17, color=QUIET)
    c.arrow([(1120, ks.y0), (1120, kg.y1)], color=create)
    c.text(1132, 662, "range of ids", 17, color=QUIET)
    c.arrow([(cp.cx, cp.y1), (cp.cx, br.y0)])
    c.text(cp.cx + 12, 662, "batches", 17, color=QUIET)
    c.arrow([(br.x0, br.cy), (co.x1, co.cy)])
    c.arrow([(co.x0, co.cy), (an.x1, an.cy)])
    c.arrow([(1440, hb.y0), (1440, 640)], dash=True)
    c.arrow([(rb.cx, rb.y0), (rb.cx, 640)], dash=True)

    # 2. Load test -------------------------------------------------------------------
    zone(c, 20, 870, 1780, 1390,
         f"2. make load-test: {w['legitQps']:,} redirects/s (Zipf s={w['zipfS']:g}, {w['links']:,} links) + "
         f"{w['scanQps']:,}/s scan from {w['botIps']} IPs, {w['durationSec']} s on a virtual clock, one app server", "green")
    rows = load["results"]
    panels = [("Database reads per second", "dbReadsPerSec", 60, 640),
              ("p99 redirect latency (ms), legit users", "p99Ms", 660, 1240),
              ("Errors (503) %", "errorRatePct", 1260, 1760)]
    top, bottom = 970, 1290
    for title, key, x0, x1 in panels:
        c.text(x0, 918, title, 19, bold=True)
        peak = max(r[key] for r in rows) or 1
        slot = (x1 - x0) / len(rows)
        c.line([(x0, bottom), (x1 - 10, bottom)], QUIET, 2)
        for i, r in enumerate(rows):
            stroke, fill = PAL[CONFIG_KIND[i]]
            bx0 = x0 + i * slot + 14
            bx1 = bx0 + slot - 34
            h = (bottom - top - 40) * r[key] / peak
            c.rect(bx0, bottom - h, bx1, bottom, 6, fill, stroke, 2.2)
            c.text_c((bx0 + bx1) / 2, bottom - h - 18, _fmt(r[key]), 17, bold=True)
            c.text_c((bx0 + bx1) / 2, bottom + 20, str(i + 1), 17, color=QUIET)
    y = 1326
    x = 60
    for i, r in enumerate(rows):
        b = chip(c, x, y, f"{i + 1}. {r['config']}  (hit {r['hitRatioPct']:g}%)", CONFIG_KIND[i], size=16, h=30)
        x = b.x1 + 18

    legend(c, [("gray", "users, LB, app server"), ("blue", "read path / cache"), ("amber", "abuse and hot-key protection"), ("purple", "id generation"),
               ("green", "storage"), ("teal", "click pipeline"), ("red", "attack / errors"), ("arrow", "redirect path and its click"),
               ("arrow-purple", "create path"), ("dash", "result measured on")])
    return c


DIAGRAMS = {"scaling": scaling}

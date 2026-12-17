"""Scaling diagram of system-design/url-shortener (Node.js): docs/scaling.{svg,png}.

Shows the scaled deployment (rate limits, TTL and negative caches, KGS ranges,
sharded and replicated storage with hot-link copies, the async click pipeline)
and the load-test results. Every number is read from the lesson's golden files
(load_test.json, sharding.json, hot_link.json, id_strategies.json), so the
image always matches what the code produced.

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

    c = Canvas(1330, "URL shortener at scale: paths, partitions and the load test",
               "Scaled wiring of url-shortener/ (buildScaledApp). Numbers come from tests/regression/golden/*.json.")

    # 1. Deployment ---------------------------------------------------------------
    zone(c, 20, 130, 1780, 700, "1. Request paths: N stateless app servers, 8 shards x (primary + 2 followers)", "blue")
    us = box(c, 45, 200, 225, 300, "Users", ["Zipf traffic"], "gray")
    bots = box(c, 45, 330, 225, 430, "Scanners", ["unknown codes"], "red")
    lb = box(c, 285, 260, 435, 370, "LB", ["trusted proxy"], "gray")

    c.rect(495, 185, 1105, 545, 16, WHITE, PAL["gray"][0], 1.6)
    c.text(512, 195, "App server (one of N, same code)", 18, bold=True, color=QUIET)
    rl = box(c, 515, 230, 795, 320, "Per-IP rate limit", ["token buckets in an LRU"], "amber", title_size=19, line_size=16)
    bl = box(c, 815, 230, 1085, 320, "Blocked domains", ["on create and redirect"], "amber", title_size=19, line_size=16)
    pc = box(c, 515, 340, 795, 440, "Cache, TTL 5 min", ["L1 in process, hot links", "end up on every server"], "blue",
             title_size=19, line_size=16)
    nc = box(c, 815, 340, 1085, 440, "Negative cache, 10 s", ["own LRU: scans cannot", "evict hot links"], "blue",
             title_size=19, line_size=16)
    kg = box(c, 515, 460, 795, 530, "Range ids + Feistel", ["7-char, non-sequential"], "purple", title_size=19, line_size=16)
    cp = box(c, 815, 460, 1085, 530, "Click producer", ["batch 100 or 1 s"], "teal", title_size=19, line_size=16)

    kgs = ids["kgs-ranges"]
    ks = box(c, 515, 575, 795, 685, "Key generation service",
             [f"{kgs['rangesIssued']} ranges, {kgs['coordinationCalls']} durable writes",
              f"{kgs['idsLostToCrashes']:,} ids lost, {kgs['duplicates']} duplicates"], "purple", title_size=19, line_size=16)

    # Sharded storage.
    c.rect(1160, 185, 1760, 545, 16, WHITE, PAL["green"][0], 1.6)
    c.text(1177, 195, "Sharded store: consistent hash ring, 64 vnodes per shard", 17, bold=True, color=PAL["green"][0])
    for i in range(8):
        col, row = i % 4, i // 4
        x0, y0 = 1180 + col * 143, 232 + row * 122
        box(c, x0, y0, x0 + 130, y0 + 106, f"s{i}", ["p  r1  r2"], "green", title_size=19, line_size=16)
    c.text(1180, 482, "Read a follower; on 'not found' ask the primary (only it may say 404).", 16, color=QUIET)
    c.text(1180, 506, "Writes: conditional insert on the primary, async replication.", 16, color=QUIET)

    hw, hr = hot["withoutReplication"], hot["withReplication"]
    hb = box(c, 1160, 575, 1460, 685, "Hot-link replication",
             [f"viral link: {hw['nodesServing']} node -> {hr['nodesServing']} nodes",
              f"busiest {hw['maxNodeReads']:,} -> {hr['maxNodeReads']:,} reads"], "amber", title_size=19, line_size=16)
    a = shard["addShard"]
    rb = box(c, 1480, 575, 1760, 685, "Add shard s8",
             [f"ring moves {a['movedPct']:g}% of keys", f"hash % N would move {shard['moduloMovedPct']:g}%"],
             "green", title_size=19, line_size=16)

    # Click pipeline (right of the KGS box).
    br = box(c, 830, 575, 1090, 685, "Broker + consumer", ["at-least-once delivery,", "dedupe by event id"], "teal",
             title_size=19, line_size=16)

    c.arrow([(us.x1, 250), (255, 250), (255, 295), (lb.x0, 295)])
    c.arrow([(bots.x1, 380), (255, 380), (255, 335), (lb.x0, 335)])
    c.arrow([(lb.x1, 315), (465, 315), (465, 275), (rl.x0, 275)])
    c.arrow([(rl.x1, 275), (bl.x0, 275)])
    c.arrow([(655, rl.y1), (655, pc.y0)])
    c.arrow([(pc.x1, 390), (nc.x0, 390)])
    c.arrow([(nc.x1, 390), (1160, 390)], "miss", at=(1122, 372))
    c.arrow([(655, ks.y0), (655, kg.y1)], "range", at=(700, 553))
    c.arrow([(950, cp.y1), (950, br.y0)], "batches", at=(950, 553))

    # 2. Load test -------------------------------------------------------------------
    zone(c, 20, 730, 1780, 1250,
         f"2. make load-test: {w['legitQps']:,} redirects/s (Zipf s={w['zipfS']:g}, {w['links']:,} links) + "
         f"{w['scanQps']:,}/s scan from {w['botIps']} IPs, {w['durationSec']} s on a virtual clock", "green")
    rows = load["results"]
    panels = [("Database reads per second", "dbReadsPerSec", 60, 640),
              ("p99 redirect latency (ms), legit users", "p99Ms", 660, 1240),
              ("Errors (503) %", "errorRatePct", 1260, 1760)]
    top, bottom = 830, 1150
    for title, key, x0, x1 in panels:
        c.text(x0, 778, title, 19, bold=True)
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
    y = 1186
    x = 60
    for i, r in enumerate(rows):
        b = chip(c, x, y, f"{i + 1}. {r['config']}  (hit {r['hitRatioPct']:g}%)", CONFIG_KIND[i], size=16, h=30)
        x = b.x1 + 18

    legend(c, [("blue", "read path / cache"), ("amber", "abuse and hot-key protection"), ("purple", "id generation"),
               ("green", "storage"), ("teal", "click pipeline"), ("red", "attack / errors"), ("arrow", "request")])
    return c


DIAGRAMS = {"scaling": scaling}

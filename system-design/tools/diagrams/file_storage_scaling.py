"""Scaling diagram of system-design/file-storage (Node.js): docs/scaling.{svg,png}.

Shows the Drive-scale layer (API servers with open upload sessions,
permission checks and the long-poll notifier; metadata sharded by namespace
with a journal each; blocks erasure-coded 6+3 over 12 racks; garbage
collection and quotas) and the load-test results. Every number is read from
the lesson's golden files (load_test.json, metadata_sharding.json,
durability.json, drive_resumable_upload.json, capacity_at_scale.json), so the
image always matches what the code produced.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, zone

PATTERN = "file-storage"

CONFIG_KIND = ["gray", "red", "blue", "green"]


def _fmt(n: float) -> str:
    return f"{n:,.0f}" if n >= 100 else f"{n:g}"


def scaling() -> Canvas:
    load = golden(PATTERN, "load_test.json")
    shard = golden(PATTERN, "metadata_sharding.json")
    dur = golden(PATTERN, "durability.json")
    up = golden(PATTERN, "drive_resumable_upload.json")
    cap = golden(PATTERN, "capacity_at_scale.json")["rows"][-1]
    w = load["workload"]
    ec = next(s for s in dur["schemes"] if s["scheme"].startswith("erasure"))
    rep = next(s for s in dur["schemes"] if s["scheme"].startswith("replication"))

    c = Canvas(1596, "File storage at Drive scale: namespaces, blocks, sync and the load test",
               "Drive layer of file-storage/ (buildDrive). Numbers come from tests/regression/golden/*.json.")

    # 1. Request paths -------------------------------------------------------------
    zone(c, 20, 130, 1780, 872, "1. Request paths: API servers, metadata sharded by namespace, "
         "blocks erasure-coded across racks", "gray")
    dev = box(c, 45, 200, 245, 310, "Devices", ["laptop, phone:", "chunk + SHA-256"], "gray", title_size=20,
              line_size=17)
    lb = box(c, 45, 380, 245, 470, "Load balancer", ["spreads requests"], "gray", title_size=20, line_size=17)
    web = box(c, 45, 540, 245, 630, "Link viewers", ["no account: open", "a folder, comment"], "gray", title_size=20, line_size=17)

    c.rect(330, 180, 1060, 742, 16, WHITE, PAL["gray"][0], 1.6)
    c.text(347, 190, "API server (one of N, only open upload sessions in memory)", 18, bold=True, color=QUIET)
    pm = box(c, 350, 225, 560, 520, "Permission check",
             ["each read or change,", "each block read,", "and again at commit", "", "roles come from the",
              "metadata primary"], "purple", title_size=18, line_size=17)
    nt = box(c, 670, 280, 1030, 350, "Long-poll notifier", ["grouping (option): 1 s in load test"], "teal",
             title_size=19, line_size=17)
    us = box(c, 670, 415, 1030, 520, "Upload sessions", ["parts by offset, resume,", "commit when complete"],
             "amber", title_size=19, line_size=17)
    qt = box(c, 400, 590, 590, 690, "Quota", ["reserve at start,", "commit or release"], "amber",
             title_size=19, line_size=17)
    gc = up["garbageCollection"]
    gb = box(c, 740, 590, 1030, 690, "Expiry + GC",
             [f"abandoned upload: its {gc[0]['blocks'] - gc[-1]['blocks']}", "blocks freed after a grace period"],
             "amber", title_size=19, line_size=16)

    # Metadata shards.
    c.rect(1150, 180, 1760, 480, 16, WHITE, PAL["blue"][0], 1.6)
    c.text(1167, 190, "Metadata: namespace -> shard (ring + directory of moves)", 17, bold=True,
           color=PAL["blue"][0])
    for i in range(4):
        x0 = 1170 + i * 146
        box(c, x0, 226, x0 + 132, 320, f"m{i}", ["p  f1  f2", "journals"], "blue", title_size=19, line_size=16)
    c.text(1170, 336, "Writes and permission checks on the primary; journal reads", 17, color=QUIET)
    c.text(1170, 361, "on a follower that has the client's own last write (minSeq).", 17, color=QUIET)
    a, rb = shard["addShard"], shard["rebalance"]
    c.text(1170, 392, f"Add a shard: {a['movedPct']:g}% move. Rebalance: max/mean {rb['maxOverMeanBefore']:g} -> "
           f"{rb['maxOverMeanAfter']:g}", 17, color=QUIET)
    c.text(1170, 417, "(a hot shared drive is moved whole, never split).", 17, color=QUIET)
    c.text(1170, 442, "Hourly retention: 100 versions, 30 days, trash 30 days.", 17, color=QUIET)

    # Block store.
    c.rect(1150, 505, 1760, 742, 16, WHITE, PAL["green"][0], 1.6)
    c.text(1167, 515, f"Blocks: content-addressed, {ec['scheme']} over {dur['racks']} racks", 17, bold=True,
           color=PAL["green"][0])
    for i in range(9):
        x0 = 1170 + i * 64
        box(c, x0, 550, x0 + 54, 604, f"d{i}" if i < 6 else f"p{i - 6}", [], "green", title_size=17)
    one = ec["oneRackLost"]
    c.text(1170, 620, f"Raw bytes: {ec['overhead']:g}x the data ({rep['overhead']:g}x with 3 copies), "
           f"survives {dur['atScale']['erasure']['toleratesFailures']} lost racks.", 17, color=QUIET)
    c.text(1170, 646, f"One rack lost: every block readable, {one['fragmentsRepaired']} fragments rebuilt;", 17,
           color=QUIET)
    c.text(1170, 672, f"repair read {one['repairBytesRead'] / one['repairBytesWritten']:g}x what it wrote "
           f"(the price of erasure coding).", 17, color=QUIET)
    c.text(1170, 698, "Every fragment has a checksum; the scrub rebuilds rotten ones.", 17, color=QUIET)

    c.arrow([(145, dev.y1), (145, lb.y0)])
    c.arrow([(145, web.y0), (145, lb.y1)])
    c.arrow([(lb.x1, 425), (pm.x0, 425)])
    c.arrow([(pm.x1, 252), (1150, 252)], dash=True)
    c.text_c(800, 234, "roles, journal", 17, color=QUIET)
    c.arrow([(pm.x1, 315), (nt.x0, 315)])
    c.text_c(615, 297, "long poll", 17, color=QUIET)
    c.arrow([(pm.x1, 467), (us.x0, 467)])
    c.text_c(615, 449, "upload", 17, color=QUIET)
    c.arrow([(370, pm.y1), (370, 716), (1150, 716)], dash=True)
    c.text_c(665, 700, "block reads", 17, color=QUIET)
    c.arrow([(nt.x1, 325), (1150, 325)], dash=True)
    c.text_c(1105, 307, "head", 17, color=QUIET)
    c.arrow([(850, us.y0), (850, nt.y1)])
    c.text(864, 372, "publish the change", 17, color=QUIET)
    c.arrow([(us.x1, 440), (1150, 440)])
    c.text_c(1105, 422, "commit", 17, color=QUIET)
    c.arrow([(us.x1, 495), (1090, 495), (1090, 575), (1150, 575)])
    c.text_c(1120, 557, "parts", 17, color=QUIET)
    c.arrow([(700, us.y1), (700, 640), (qt.x1, 640)])
    c.text(612, 550, "reserve", 17, color=QUIET)
    c.arrow([(885, gb.y0), (885, us.y1)])
    c.text(899, 545, "expire", 17, color=QUIET)
    c.arrow([(gb.x1, 640), (1150, 640)])
    c.text_c(1105, 622, "free", 17, color=QUIET)

    # Capacity strip.
    c.text(45, 762, f"Drive scale ({cap['factor']} row of capacity_at_scale.json): "
           f"{cap['users'] / 1e9:g} billion users, {cap['storedPBAfterDedup']:,} PB after de-duplication, {cap['rawPBReplicatedPlusEC']:,} PB raw "
           "(hot 10% replicated, the rest 6+3),", 17, bold=True)
    c.text(45, 792, f"{cap['uploadPBPerDay']:g} PB uploaded a day, {cap['peakMetadataQps'] / 1e6:.1f} M metadata ops/s "
           f"at peak = {cap['metadataShards']} metadata shards, {cap['openLongPolls'] / 1e6:,.0f} M open long polls on "
           f"{cap['notifyServers']:,} notification servers.", 17)
    c.text(45, 824, "Assumptions and the 1x / 10x rows: README, Going deeper, section 6.", 17, color=QUIET)
    c.arrow([(900, 940), (900, 872)], color=PAL["purple"][0], dash=True)

    # 2. Load test --------------------------------------------------------------------
    zone(c, 20, 940, 1780, 1480,
         f"2. make load-test: {w['users']:,} users x {w['devicesPerUser']} devices, {w['uploadsPerSec']} uploads/s "
         f"for {w['durationSec']} s, a {w['hotMembers']}-member shared folder, {w['dropRate'] * 100:g}% of transfers "
         f"dropped, rack {w['failRack']} lost (virtual clock)", "gray", size=18)
    rows = load["results"]
    panels = [("Journal reads per second", "journalReadsPerSec", 60, 470, False),
              ("Busiest metadata node, ops/s", "busiestNodeOpsPerSec", 490, 900, False),
              ("Shed (503) %", "shedPct", 920, 1330, False),
              ("Change to pull p99, ms (log)", "notifyToPullP99Ms", 1350, 1760, True)]
    top, bottom = 1040, 1340
    for title, key, x0, x1, log in panels:
        c.text(x0, 988, title, 19, bold=True)
        vals = [r[key] for r in rows]
        scale = (lambda v: math.log10(max(v, 1))) if log else (lambda v: v)
        peak = max(scale(v) for v in vals) or 1
        slot = (x1 - x0) / len(rows)
        c.line([(x0, bottom), (x1 - 10, bottom)], QUIET, 2)
        for i, v in enumerate(vals):
            stroke, fill = PAL[CONFIG_KIND[i]]
            bx0 = x0 + i * slot + 10
            bx1 = bx0 + slot - 26
            h = (bottom - top - 40) * scale(v) / peak
            c.rect(bx0, bottom - h, bx1, bottom, 6, fill, stroke, 2.2)
            c.text_c((bx0 + bx1) / 2, bottom - h - 18, _fmt(v), 16, bold=True)
            c.text_c((bx0 + bx1) / 2, bottom + 20, str(i + 1), 17, color=QUIET)
    x = 60
    for i, r in enumerate(rows):
        b = chip(c, x, 1374, f"{i + 1}. {r['config']}", CONFIG_KIND[i], size=16, h=30)
        x = b.x1 + 16
    safe = all(r["lostFiles"] == 0 and r["corruptedFiles"] == 0 and r["orphanBlocks"] == 0
               and r["quotaMismatches"] == 0 for r in rows)
    commits = sum(r["commits"] for r in rows)
    c.text(60, 1424, (f"All four: {commits:,} commits, 0 lost or corrupted files, 0 orphan blocks, 0 quota mismatches."
                      if safe else "SAFETY CHECK FAILED: see load_test.json"), 17, bold=True,
           color=PAL["green"][0] if safe else PAL["red"][0])

    legend(c, [("amber", "uploads, quota, GC"), ("purple", "permissions"), ("teal", "sync"),
               ("blue", "metadata; run 3"), ("green", "blocks; run 4"), ("red", "overloaded run 2"),
               ("gray", "outside, layer; run 1"), ("arrow", "call or write"), ("dash", "read"),
               ("dash-purple", "result of")])
    return c


DIAGRAMS = {"scaling": scaling}

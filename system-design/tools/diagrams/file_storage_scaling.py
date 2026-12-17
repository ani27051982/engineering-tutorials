"""Scaling diagram of system-design/file-storage (Node.js): docs/scaling.{svg,png}.

Shows the Drive-scale layer (stateless API servers with upload sessions,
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

    c = Canvas(1400, "File storage at Drive scale: namespaces, blocks, sync and the load test",
               "Drive layer of file-storage/ (buildDrive). Numbers come from tests/regression/golden/*.json.")

    # 1. Request paths -------------------------------------------------------------
    zone(c, 20, 130, 1780, 760, "1. Request paths: stateless API servers, metadata sharded by namespace, "
         "blocks erasure-coded across racks", "blue")
    dev = box(c, 45, 200, 255, 330, "Devices", ["laptop, phone:", "chunk + SHA-256"], "gray")
    web = box(c, 45, 370, 255, 470, "Link viewers", ["no account"], "gray")
    lb = box(c, 285, 270, 425, 380, "LB", ["any server"], "gray")

    c.rect(460, 180, 1010, 560, 16, WHITE, PAL["gray"][0], 1.6)
    c.text(477, 190, "API server (one of N, no state of its own)", 18, bold=True, color=QUIET)
    us = box(c, 480, 225, 735, 345, "Upload sessions", ["parts by offset, resume,", "commit when complete"],
             "amber", title_size=19, line_size=16)
    qt = box(c, 755, 225, 990, 345, "Quota", ["reserve at start,", "commit or release"], "amber",
             title_size=19, line_size=16)
    pm = box(c, 480, 365, 735, 455, "Permission check", ["on every block read"], "purple",
             title_size=19, line_size=16)
    nt = box(c, 755, 365, 990, 455, "Long-poll notifier", ["coalesce 1 s + jitter"], "teal",
             title_size=19, line_size=16)
    gc = up["garbageCollection"]
    gb = box(c, 480, 475, 990, 545, "Expiry + GC with a grace period",
             [f"abandoned upload: its {gc[0]['blocks'] - gc[-1]['blocks']} blocks freed after the grace period"],
             "amber", title_size=19, line_size=16)

    # Metadata shards.
    c.rect(1045, 180, 1760, 470, 16, WHITE, PAL["blue"][0], 1.6)
    c.text(1062, 190, "Metadata: namespace -> shard (ring + directory of moved ones)", 17, bold=True,
           color=PAL["blue"][0])
    for i in range(4):
        x0 = 1065 + i * 172
        box(c, x0, 228, x0 + 158, 330, f"m{i}", ["p  f1  f2", "journals"], "blue", title_size=19, line_size=16)
    c.text(1065, 345, "Writes and permission checks on the primary; journal reads on a", 16, color=QUIET)
    c.text(1065, 369, "follower that has the client's own last write (minSeq).", 16, color=QUIET)
    a, rb = shard["addShard"], shard["rebalance"]
    c.text(1065, 403, f"Add a shard: {a['movedPct']:g}% of namespaces move. Rebalance: max/mean "
           f"{rb['maxOverMeanBefore']:g} -> {rb['maxOverMeanAfter']:g}", 16, color=QUIET)
    c.text(1065, 427, "(a hot shared drive is moved whole, never split).", 16, color=QUIET)

    # Block store.
    c.rect(1045, 490, 1760, 735, 16, WHITE, PAL["green"][0], 1.6)
    c.text(1062, 500, f"Blocks: content-addressed, {ec['scheme']} over {dur['racks']} racks", 17, bold=True,
           color=PAL["green"][0])
    for i in range(9):
        x0 = 1065 + i * 76
        box(c, x0, 536, x0 + 66, 600, f"r{i}" if i < 6 else f"p{i - 6}", [], "green" if i < 6 else "teal",
            title_size=17)
    one = ec["oneRackLost"]
    c.text(1065, 614, f"Raw bytes: {ec['overhead']:g}x the data ({rep['overhead']:g}x with 3 copies), "
           f"survives {dur['atScale']['erasure']['toleratesFailures']} lost racks.", 16, color=QUIET)
    c.text(1065, 638, f"One rack lost: every block readable, {one['fragmentsRepaired']} fragments rebuilt,", 16,
           color=QUIET)
    c.text(1065, 662, f"repair read {one['repairBytesRead'] / one['repairBytesWritten']:g}x what it wrote "
           f"(the price of erasure coding).", 16, color=QUIET)
    c.text(1065, 686, "Every fragment has a checksum; the scrub rebuilds rotten ones.", 16, color=QUIET)

    c.arrow([(dev.x1, 265), (270, 265), (270, 305), (lb.x0, 305)])
    c.arrow([(web.x1, 420), (270, 420), (270, 345), (lb.x0, 345)])
    c.arrow([(lb.x1, 325), (460, 325)])
    c.arrow([(990, 285), (1045, 285)], "commit", at=(1018, 262), label_size=15)
    c.arrow([(1045, 410), (990, 410)], "head", at=(1018, 432), label_size=15)
    c.arrow([(990, 520), (1045, 520)])

    # Capacity strip.
    c.text(45, 585, f"Drive scale ({cap['factor']} row of capacity_at_scale.json): {cap['users'] / 1e9:g} billion users,", 17,
           bold=True)
    c.text(45, 613, f"{cap['storedPBAfterDedup']:,} PB after de-duplication, {cap['rawPBReplicatedPlusEC']:,} PB raw "
           f"(hot 10% replicated, the rest 6+3),", 17)
    c.text(45, 641, f"{cap['uploadPBPerDay']:g} PB uploaded a day, {cap['peakMetadataQps'] / 1e6:.1f} M metadata ops/s "
           f"at peak = {cap['metadataShards']} metadata shards,", 17)
    c.text(45, 669, f"{cap['openLongPolls'] / 1e6:,.0f} M open long polls on {cap['notifyServers']:,} notification "
           f"servers.", 17)
    c.text(45, 705, "Assumptions and the 1x / 10x rows: README, Going deeper, section 6.", 16, color=QUIET)

    # 2. Load test --------------------------------------------------------------------
    zone(c, 20, 780, 1780, 1320,
         f"2. make load-test: {w['users']:,} users x {w['devicesPerUser']} devices, {w['uploadsPerSec']} uploads/s "
         f"for {w['durationSec']} s, a {w['hotMembers']}-member shared folder, {w['dropRate'] * 100:g}% of transfers "
         f"dropped, rack {w['failRack']} lost (virtual clock)", "green", size=18)
    rows = load["results"]
    panels = [("Journal reads per second", "journalReadsPerSec", 60, 470, False),
              ("Busiest metadata node, ops/s", "busiestNodeOpsPerSec", 490, 900, False),
              ("Shed (503) %", "shedPct", 920, 1330, False),
              ("Change to pull p99, ms (log)", "notifyToPullP99Ms", 1350, 1760, True)]
    top, bottom = 880, 1180
    for title, key, x0, x1, log in panels:
        c.text(x0, 828, title, 19, bold=True)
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
        b = chip(c, x, 1214, f"{i + 1}. {r['config']}", CONFIG_KIND[i], size=16, h=30)
        x = b.x1 + 16
    safe = all(r["lostFiles"] == 0 and r["corruptedFiles"] == 0 and r["orphanBlocks"] == 0
               and r["quotaMismatches"] == 0 for r in rows)
    commits = sum(r["commits"] for r in rows)
    c.text(60, 1262, (f"All four: {commits:,} commits, 0 lost or corrupted files, 0 orphan blocks, 0 quota mismatches."
                      if safe else "SAFETY CHECK FAILED: see load_test.json"), 17, bold=True,
           color=PAL["green"][0] if safe else PAL["red"][0])

    legend(c, [("amber", "uploads, quota, GC"), ("purple", "permissions"), ("teal", "sync / parity"),
               ("blue", "metadata"), ("green", "blocks"), ("red", "overload"), ("arrow", "request")])
    return c


DIAGRAMS = {"scaling": scaling}

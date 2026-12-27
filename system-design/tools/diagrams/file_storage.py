"""Diagrams of system-design/file-storage (Node.js): architecture and worked examples.

Every number in the algorithms image is read from
file-storage/tests/regression/golden/*.json (chunking comparison, delta sync,
de-duplication and the conflict scenario).

Author: Animesh Kumar Dubey
"""

from render_diagrams import EDGE, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, zone

PATTERN = "file-storage"


def architecture() -> Canvas:
    c = Canvas(940, "File storage: blocks, versions, delta sync",
               "file-storage/ (Node.js, zero dependencies). Clients send hashes first and bytes only for blocks the "
               "server is missing; metadata and blocks live apart.")
    dc = box(c, 50, 190, 300, 350, "Desktop client", ["sync.js: chunk (CDC),", "SHA-256 each block,", "local block cache"],
             "amber")
    br = box(c, 50, 500, 300, 620, "Browser / script", ["simple upload:", "the whole file"], "gray")
    zone(c, 370, 150, 1330, 800, "File service (service.js)", "blue")
    hd = box(c, 400, 200, 800, 380, "node:http handler", ["1. POST /blocks/missing", "2. PUT /blocks/:hash (missing)",
                                                          "3. POST /files/:id/versions",
                                                          "or POST /files/upload (whole file)"], "blue")
    ch = box(c, 400, 500, 800, 620, "chunking.js", ["fixed or content-defined", "(rolling hash) blocks"], "amber")
    fs = box(c, 880, 200, 1300, 380, "FileService (files.js)", ["files, versions (block lists),", "baseVersion check ->",
                                                                "conflicted copy, viewer / editor"], "blue")
    bs = box(c, 880, 500, 1300, 640, "BlockStore", ["blockstore.js: name = SHA-256,", "stored once, refcounted,",
                                                    "garbage-collected"], "green")
    c.text(400, 700, "The server re-hashes every block it receives and only lets a user reference blocks they", 17,
           color=QUIET)
    c.text(400, 726, "uploaded or can already read (de-duplication must not leak other users' files).", 17, color=QUIET)
    md = box(c, 1400, 200, 1740, 320, "Metadata database", ["sharded SQL: files, versions,", "ACLs, block lists"], "gray")
    ob = box(c, 1400, 520, 1740, 640, "Object storage", ["blocks by hash, replicated or", "erasure-coded (durability.js)"], "gray")
    nt = box(c, 1400, 360, 1740, 480, "Change notifications", ["Drive layer: notify.js, long poll:", "'namespace u.ana changed'"], "gray")

    c.arrow([(dc.x1, 230), (hd.x0, 230)], "1", at=(335, 212))
    c.arrow([(dc.x1, 275), (hd.x0, 275)], "2", at=(335, 257))
    c.arrow([(dc.x1, 320), (hd.x0, 320)], "3", at=(335, 302))
    c.arrow([(br.x1, 560), (335, 560), (335, 360), (hd.x0, 360)], "bytes", at=(335, 460))
    c.arrow([(hd.x1, 270), (fs.x0, 270)])
    c.arrow([(600, hd.y1), (600, ch.y0)], "whole file", at=(600, 438))
    c.arrow([(ch.x1, 560), (840, 560), (840, 345), (fs.x0, 345)], "putBlock", at=(840, 460))
    c.arrow([(1090, fs.y1), (1090, bs.y0)], "put, retain, read", at=(1090, 438))
    c.arrow([(fs.x1, 260), (md.x0, 260)], dash=True)
    c.arrow([(bs.x1, 580), (ob.x0, 580)], dash=True)
    c.arrow([(fs.x1, 340), (1365, 340), (1365, 420), (nt.x0, 420)], dash=True)
    c.arrow([(nt.x1, 420), (1772, 420), (1772, 840), (25, 840), (25, 270), (dc.x0, 270)], dash=True)
    c.text_c(900, 840, "Drive layer: other devices learn that something changed and pull it", 17, color=QUIET, bg=WHITE)
    legend(c, [("blue", "metadata / API"), ("amber", "chunking"), ("green", "block storage"),
               ("gray", "client / outside the core"), ("arrow", "request"), ("dash", "not in the core")])
    return c


def _strip(c, x0, y, width, lengths, total, changed, kind_changed="red"):
    """One horizontal bar per block, proportional to its length; changed ones in red."""
    x = x0
    for i, n in enumerate(lengths):
        w = n * width / total
        stroke, fill = PAL[kind_changed if i in changed else "green"]
        c.rect(x + 1, y, x + w - 1, y + 40, 4, fill, stroke, 1.6)
        x += w


def algorithms() -> Canvas:
    c = Canvas(1450, "File storage: chunking, delta sync, de-duplication, conflicts",
               "Read from file-storage/tests/regression/golden/ (seeded file contents, manual clock, counter ids).")

    # 1. Fixed vs CDC -----------------------------------------------------------------------
    ck = golden(PATTERN, "chunking.json")
    size, fixed = ck["fileBytes"], ck["fixedSize"]
    insert = ck["edits"][0]
    zone(c, 20, 140, 1780, 470, f"1. {insert['edit']} of a {size // 1024} KiB file: which blocks change? "
                                "(chunking.json)", "amber")
    width, x0 = 1480, 260
    fixed_lengths = [min(fixed, size - o) for o in range(0, size, fixed)]
    rows = [("fixed 8 KiB", fixed_lengths, set(range(len(fixed_lengths))), insert["fixed"]),
            ("content-defined", ck["cdcBlockLengths"], None, insert["cdc"])]
    y = 200
    for label, lengths, changed, res in rows:
        if changed is None:
            # The insert lands in whichever block covers offset 100; only that block's bytes change.
            ends, acc = [], 0
            for n in lengths:
                acc += n
                ends.append(acc)
            changed = {next(i for i, e in enumerate(ends) if e > 100)}
        c.text(40, y + 8, label, 18, bold=True)
        _strip(c, x0, y, width, lengths, size, changed)
        note = (f"{res['newBlocks']} of {res['blocksAfter']} blocks are new after the edit"
                if res["blocksBefore"] == res["blocksAfter"] else
                f"{res['blocksBefore']} blocks become {res['blocksAfter']} after the edit, {res['newBlocks']} of them new")
        c.text(x0, y + 50, f"{note}: {res['uploadBytes']:,} bytes to upload", 17,
               color=PAL["red"][0] if res["newBlocks"] > 1 else PAL["green"][0], bold=True)
        y += 120
    stats = ck["cdcBlockStats"]
    c.text(40, 430, f"Fixed blocks start every {fixed:,} bytes, so an insert shifts every later boundary. CDC cuts where "
                    f"a rolling hash of the last 48 bytes matches: here {stats['blocks']} blocks of "
                    f"{stats['min']:,}-{stats['max']:,} bytes (mean {stats['mean']:,}).", 16, color=QUIET)

    # 2. Bytes per edit ---------------------------------------------------------------------
    zone(c, 20, 500, 880, 900, "2. Bytes to upload per edit, fixed vs CDC (chunking.json)", "purple")
    y = 548
    for e in ck["edits"]:
        c.text(40, y, e["edit"], 17, bold=True)
        for j, (name, kind) in enumerate([("fixed", "gray"), ("cdc", "green")]):
            v = e[name]["uploadBytes"]
            w = max(3, v * 560 / size)
            stroke, fill = PAL[kind]
            c.rect(150, y + 30 + j * 30, 150 + w, y + 54 + j * 30, 4, fill, stroke, 2)
            c.text(40, y + 31 + j * 30, name, 15, color=QUIET)
            c.text(160 + w, y + 31 + j * 30, f"{v:,} B", 15)
        y += 86

    # 3. Delta sync -------------------------------------------------------------------------
    ds = golden(PATTERN, "delta_sync.json")
    zone(c, 900, 500, 1780, 900, "3. Delta sync of a 1 MiB file, laptop -> phone (delta_sync.json)", "blue")
    hx = [920, 1290, 1420, 1560]
    for x, h in zip(hx, ["save", "blocks sent", "bytes sent", "file size"]):
        c.text(x, 546, h, 16, bold=True)
    y = 576
    for s in ds["saves"]:
        c.text(hx[0], y, s["edit"], 16)
        c.text(hx[1], y, f"{s['uploadedBlocks']} / {s['blocks']}", 16, mono=True)
        c.text(hx[2], y, f"{s['uploadedBytes']:,}", 16, mono=True, color=PAL["blue"][0] if s["version"] > 1 else QUIET)
        c.text(hx[3], y, f"{s['fileBytes']:,}", 16, mono=True, color=QUIET)
        y += 28
    un = ds["unchangedSave"]
    c.text(hx[0], y, f"save again, no change: {un['status']}, {un['uploadedBytes']} bytes", 16, color=QUIET)
    y += 40
    p1, p2 = ds["phone"]["firstPull"], ds["phone"]["lastPull"]
    c.text(hx[0], y, f"phone pull v{p1['version']}: {p1['downloadedBlocks']} blocks, {p1['downloadedBytes']:,} bytes", 16,
           bold=True)
    c.text(hx[0], y + 28, f"phone pull v{p2['version']}: {p2['downloadedBlocks']} blocks, {p2['downloadedBytes']:,} bytes "
                          f"(identical bytes: {str(p2['matchesLaptop']).lower()})", 16, bold=True, color=PAL["blue"][0])

    # 4. De-duplication ---------------------------------------------------------------------
    dd = golden(PATTERN, "dedup.json")
    zone(c, 20, 930, 880, 1370, "4. De-duplication by SHA-256 (dedup.json)", "green")
    y = 976
    top = max(s["storedBytes"] for s in dd["steps"])
    for s in dd["steps"]:
        c.text(40, y, s["step"], 16)
        w = s["storedBytes"] * 250 / top
        stroke, fill = PAL["green"]
        c.rect(520, y, 520 + w, y + 22, 4, fill, stroke, 2)
        c.text(530 + w, y, f"{s['storedBytes'] // 1024} KiB", 15, color=QUIET)
        sent = f"sent {s['uploadedBytes']:,} B" + (f", {s['duplicatePuts']} dup" if s["duplicatePuts"] else "")
        c.text(40, y + 24, sent, 14, color=QUIET)
        y += 58
    c.text(40, y + 4, f"{dd['logicalBytes']:,} logical bytes stored in {dd['storedBytes']:,}: {dd['savedPct']}% saved. "
                      f"The first block is", 16, bold=True)
    c.text(40, y + 28, f"referenced {dd['refsOfFirstBlock']} times. Bob's upload still crosses the network: the "
                       "server never tells", 16, color=QUIET)
    c.text(40, y + 50, "one user, from a hash alone, which blocks another user has.", 16, color=QUIET)

    # 5. Conflict ---------------------------------------------------------------------------
    cf = golden(PATTERN, "conflicts.json")
    zone(c, 900, 930, 1780, 1370, "5. Concurrent edits: a conflicted copy, never a lost update", "red")
    c.text(920, 968, "(conflicts.json) agenda.txt, shared with bob (editor) and cara (viewer)", 16, color=QUIET)
    vs = cf["versions"]
    y = 1010
    prev, chips = None, []
    for v in vs:
        origin = f"based on v{v['basedOn']}" if v["basedOn"] else "new file"
        b = chip(c, 920, y, f"v{v['version']} by {v['author']}, {origin}", "blue", size=16)
        if prev:
            c.arrow([(prev.x0 + 30, prev.y1), (b.x0 + 30, b.y0)])
        prev = b
        chips.append(b)
        y += 62
    cc = chip(c, 1300, 1072, cf["ana"]["conflictedCopy"], "amber", size=15)
    # Axis-aligned, whole-pixel path from the copy back to the version it was based on (v1).
    c.arrow([(1300, round(cc.cy)), (1250, round(cc.cy)), (1250, round(chips[0].cy)), (round(chips[0].x1), round(chips[0].cy))],
            dash=True)
    c.text(1300, 1116, "ana's save from v1 arrived after bob's v2:", 15, color=QUIET)
    c.text(1300, 1138, f"status '{cf['ana']['status']}', head is still bob's", 15, color=QUIET)
    aap = cf["anaAfterPull"]
    c.text(1300, 1176, f"ana pulls v{aap['pulledVersion']}, saves again: '{aap['status']}' as v{aap['version']}", 15,
           color=QUIET)
    c.text(920, 1220, f"cara (viewer) tries to save: {cf['caraSave']['status']} {cf['caraSave']['error']}", 16,
           color=PAL["red"][0])
    c.text(920, 1250, "cara can read both files:", 16, bold=True)
    y = 1278
    for f in cf["filesSeenByCara"]:
        c.text(940, y, f, 15, mono=True)
        y += 24
    legend(c, [("green", "unchanged block / stored"), ("red", "changed block / refused"), ("gray", "fixed-size"),
               ("blue", "version / delta bytes"), ("amber", "conflicted copy"), ("arrow", "next version"),
               ("dash", "kept aside")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

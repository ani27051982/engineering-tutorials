"""Diagrams for system-design/message-queue (Java 21).

architecture: producers, the partitioned log, a consumer group and the SQS-style queue.
algorithms:   range vs round-robin assignment and a rebalance timeline, at-least-once
              redelivery after a crash, and retention by size and by age.

Key-to-partition mappings, assignments, the redelivery run, the retention runs and the
queue timeline are read from message-queue/tests/regression/golden/*.json; the range
assignment of the architecture picture is computed with the same rule as RangeAssignor.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, zone

PATTERN = "message-queue"


def range_assign(members, partitions):
    """RangeAssignor for one topic: consecutive blocks, extras to the first members."""
    each, extra = divmod(partitions, len(members))
    out, start = {}, 0
    for i, m in enumerate(sorted(members)):
        count = each + (1 if i < extra else 0)
        out[m] = list(range(start, start + count))
        start += count
    return out


def cell(c, x, y, top, bottom, kind, w=96, h=62):
    """One record in a partition: offset on top, key or value below."""
    stroke, fill = PAL[kind]
    c.rect(x, y, x + w, y + h, 8, fill, stroke, 2)
    c.text_c(x + w / 2, y + 19, top, 17, bold=True)
    c.text_c(x + w / 2, y + 44, bottom, 15, color=QUIET)


def architecture() -> Canvas:
    c = Canvas(1010, "Message queue: a partitioned log and a visibility-timeout queue",
               "message-queue/ (Java 21). Producers append to partitions chosen by key; a consumer group splits the "
               "partitions; workers lease queue messages.")
    part = golden(PATTERN, "partitioning.json")["partitions_3"]
    vq = golden(PATTERN, "visibility_queue.json")

    prod = box(c, 30, 230, 220, 350, "Producers", ["key + value"], "gray")
    http = box(c, 270, 180, 520, 290, "HTTP server", ["POST /topics/t/records"], "blue", line_size=16)
    pt = box(c, 270, 330, 520, 440, "Partitioner", ["murmur2(key) % 3"], "blue", line_size=17)
    c.arrow([(prod.x1, 260), (http.x0, 260)])
    c.arrow([(395, http.y1), (395, pt.y0)])

    zone(c, 570, 140, 1290, 560, "Topic orders: 3 partitions, append-only", "green")
    rows = {p: [k for k, v in part.items() if v == p] for p in range(3)}
    for p in range(3):
        y = 190 + p * 100
        c.text(600, y + 20, f"orders-{p}", 19, bold=True, color=PAL["green"][0])
        for i, key in enumerate(rows[p]):
            cell(c, 710 + i * 104, y, str(i), key, "green")
        if p < 2:
            c.line([(600, y + 81), (1260, y + 81)], (203, 208, 216), 1.5, dash=True)
    c.arrow([(pt.x1, 385), (570, 385)])
    c.text(600, 500, "Keys user-1..user-8 placed as partitioning.json (partitions_3) maps them. Same key,", 16,
           color=QUIET)
    c.text(600, 524, "same partition, so per-key order holds; there is no order across partitions.", 16, color=QUIET)

    zone(c, 1340, 140, 1780, 560, "Consumer group billing (range)", "teal")
    coord = box(c, 1370, 190, 1750, 290, "ConsumerGroup", ["generation, assignment, commits"], "amber",
                line_size=16)
    assign = range_assign(["c1", "c2"], 3)
    for i, (m, ps) in enumerate(sorted(assign.items())):
        y = 330 + i * 110
        box(c, 1370, y, 1750, y + 90, m, ["owns " + ", ".join(f"orders-{p}" for p in ps)], "teal", line_size=16)
    c.arrow([(1560, coord.y1), (1560, 330)], "assign", at=(1660, 310))
    c.arrow([(1270, 385), (1340, 385)], "poll", at=(1315, 362))

    zone(c, 30, 600, 1780, 930, "SQS-style queue thumbnails: visibility timeout 30 s, max 3 receives, then DLQ",
         "purple")
    q = box(c, 270, 660, 560, 780, "VisibilityQueue", ["receive = lease + receipt", "delete with latest receipt"],
            "purple", line_size=16)
    dlq = box(c, 270, 810, 560, 905, "thumbnails-dlq", ["poison messages"], "red", line_size=16)
    w = box(c, 30, 660, 220, 780, "Workers", ["receive, work,", "delete"], "gray", line_size=16)
    c.arrow([(w.x1, 720), (q.x0, 720)], both=True)
    c.arrow([(415, q.y1), (415, dlq.y0)])
    # The golden timeline, one row per event.
    c.text(620, 650, "Golden timeline (visibility_queue.json)", 18, bold=True, color=PAL["purple"][0])
    for i, ev in enumerate(vq):
        y = 684 + i * 29
        what = ev["action"]
        if "received" in ev:
            what += ": " + (", ".join(r.split(" (")[0] + " #" + r.split("receive ")[1].split(",")[0]
                                      for r in ev["received"]) or "nothing visible")
        else:
            what += f" with {ev['receiptHandle']} -> {'deleted' if ev['deleted'] else 'refused (stale)'}"
        c.text(620, y, f"t={ev['t']:>3}s", 16, mono=True, color=QUIET)
        c.text(720, y, what, 16)
        c.text(1420, y, f"in flight {ev['inFlight']}, DLQ {ev['movedToDeadLetter']}", 16, mono=True, color=QUIET)

    legend(c, [("gray", "clients"), ("blue", "broker front"), ("green", "log (offsets)"),
               ("amber", "coordinator"), ("teal", "consumers"), ("purple", "queue"), ("red", "dead letters"),
               ("arrow", "call / data")])
    return c


def algorithms() -> Canvas:
    c = Canvas(1300, "Message queue: assignment, at-least-once redelivery and retention",
               "Every number below is read from message-queue/tests/regression/golden/*.json.")
    a = golden(PATTERN, "assignment.json")
    zone(c, 20, 135, 1780, 545, "1. Range vs round robin (2 members, topics a:3 and b:3), then a rebalance timeline",
         "teal")
    case = a["cases"][0]
    for col, strategy in enumerate(("range", "roundrobin")):
        x0 = 50 + col * 420
        c.text(x0, 180, strategy, 19, bold=True, color=PAL["teal"][0])
        for r, (member, tps) in enumerate(sorted(case[strategy].items())):
            y = 220 + r * 56
            c.text(x0, y + 7, member, 18, bold=True)
            x = x0 + 50
            for tp in tps:
                x = chip(c, x, y, tp, "teal" if tp.startswith("a") else "blue", size=17).x1 + 8
            c.text(x + 6, y + 7, f"({len(tps)})", 17, color=QUIET)
    c.text(50, 340, "Range gives each member the same block of every topic, so the", 17, color=QUIET)
    c.text(50, 366, "extra partitions pile up on c1; round robin deals them evenly.", 17, color=QUIET)

    tx = 900
    c.text(tx, 180, "Live group, topic orders:6, range (assignment.json)", 18, bold=True, color=PAL["teal"][0])
    heads = [("event", tx), ("gen", tx + 140), ("assignment", tx + 200), ("moved", tx + 790)]
    for h, x in heads:
        c.text(x, 214, h, 16, bold=True, color=QUIET)
    for i, row in enumerate(a["rebalanceTimeline"]):
        y = 246 + i * 52
        c.text(tx, y, row["event"], 17)
        c.text(tx + 150, y, str(row["generation"]), 17, mono=True)
        x = tx + 200
        for m, tps in row["assignment"].items():
            nums = ",".join(t.split("-")[1] for t in tps)
            x = chip(c, x, y - 6, f"{m}: {nums}", "teal", size=15, h=30, pad=8).x1 + 8
        c.text(tx + 805, y, str(row["partitionsMoved"]), 17, mono=True)
    c.text(50, 420, "Every join, leave or session timeout bumps the generation; polls and commits that", 17,
           color=QUIET)
    c.text(50, 446, "quote an older one are refused, so a paused zombie cannot commit for partitions", 17,
           color=QUIET)
    c.text(50, 472, "that moved. A moved partition restarts at its committed offset.", 17, color=QUIET)

    r = golden(PATTERN, "redelivery.json")
    zone(c, 20, 575, 1780, 905, "2. At-least-once: c1 commits 4, reads 4..6, crashes; c2 resumes at the committed "
                                "offset", "amber")
    steps = r["steps"]
    committed_first = steps[1]["committed"][0]
    lost = steps[2]["offsets"]
    counts = r["deliveriesPerRecord"]
    for i, (value, n) in enumerate(counts.items()):
        x = 60 + i * 140
        kind = "green" if i < committed_first else ("amber" if i in lost else "blue")
        cell(c, x, 650, f"offset {i}", value, kind, w=124, h=66)
        c.text_c(x + 62, 740, f"delivered x{n}", 16, bold=n > 1, color=PAL["red"][0] if n > 1 else QUIET)
    xc = 60 + committed_first * 140 - 8
    c.line([(xc, 632), (xc, 770)], PAL["green"][0], 4)
    c.text_c(xc, 778, f"committed {committed_first}", 16, bold=True, color=PAL["green"][0], bg=WHITE)
    crash = steps[3]
    c.text(60, 820, f"Steps: c1 poll {steps[0]['offsets']} -> commit {committed_first} -> poll {lost} -> "
                    f"crash (expired {', '.join(crash['expired'])}, generation {crash['generation']}) -> c2 poll "
                    f"{steps[4]['offsets']} -> commit {steps[5]['committed'][0]}", 17)
    c.text(60, 852, f"{r['duplicates']} records were processed twice: consumers must be idempotent "
                    "(dedupe by key/offset, or use upserts).", 17, color=QUIET)

    ret = golden(PATTERN, "retention.json")
    zone(c, 20, 935, 1780, 1220, "3. Retention deletes whole segments (20-byte segments of three 6-byte "
                                 "records, 10 s apart)", "green")
    for col, (name, title) in enumerate((("by_size", "by size: keep at least 40 bytes"),
                                         ("by_age", "by age: newest record older than 45 s"))):
        x0 = 50 + col * 870
        c.text(x0, 980, title, 18, bold=True, color=PAL["green"][0])
        phase = ret[name][-1]
        before, after = phase["before"], phase["after"]
        for r_i, (label, snap) in enumerate((("before", before), ("after", after))):
            y = 1020 + r_i * 70
            c.text(x0, y + 12, label, 17, color=QUIET)
            x = x0 + 80
            for base in before["segments"]:
                kept = base in snap["segments"]
                kind = "green" if kept else "gray"
                stroke, fill = PAL[kind]
                end = next((s for s in before["segments"] if s > base), before["logEndOffset"]) - 1
                c.rect(x, y, x + 130, y + 48, 8, fill if kept else WHITE, stroke, 2, )
                c.text_c(x + 65, y + 24, f"{base}..{end}", 17, bold=kept, color=INK if kept else QUIET)
                x += 140
        c.text(x0, 1170, f"at t={phase['clockSeconds']} s: {phase['segmentsDeleted']} segments deleted, start "
                         f"offset {before['logStartOffset']} -> {after['logStartOffset']}, {before['bytes']} -> "
                         f"{after['bytes']} bytes", 16, color=QUIET)
    legend(c, [("teal", "topic a / consumers"), ("blue", "topic b / read once"), ("green", "committed or kept"),
               ("amber", "read, not committed"), ("gray", "deleted segment")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

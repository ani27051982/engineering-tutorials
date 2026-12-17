"""Scaling diagram of system-design/chat-app (Node.js): docs/scaling.{svg,png}.

Shows the scaled backbone (connection gateways, session registry, router,
partitioned and replicated message storage, hybrid fan-out, presence at scale)
and the load-test results with a gateway crash. Every number is read from the
lesson's golden files (load_test.json, partitioning.json, receipts_at_scale.json,
presence_at_scale.json, fanout.json), so the image always matches the code.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, cross, golden, legend, zone

PATTERN = "chat-app"

CONFIG_KIND = ["gray", "red", "green", "amber"]


def _fmt(n: float) -> str:
    return f"{n:,.0f}" if n >= 100 else f"{n:g}"


def scaling() -> Canvas:
    load = golden(PATTERN, "load_test.json")
    part = golden(PATTERN, "partitioning.json")
    rec = golden(PATTERN, "receipts_at_scale.json")
    pres = golden(PATTERN, "presence_at_scale.json")
    fan = golden(PATTERN, "fanout.json")
    w = load["workload"]

    c = Canvas(1440, "Chat app at scale: gateways, partitions, fan-out and a gateway crash",
               "Scaled backbone of chat-app/ (gateway.js, partitioning.js, fanout.js, device.js, presence-scale.js). "
               "Numbers come from tests/regression/golden/*.json.")

    # 1. Deployment ------------------------------------------------------------------
    zone(c, 20, 130, 1780, 790, "1. Connections on gateways, routing by session registry, storage partitioned by conversation", "blue")
    dev = box(c, 45, 190, 255, 300, "Devices", ["dedupe by id,", "hold back gaps"], "gray", title_size=20, line_size=16)
    lb = box(c, 45, 350, 255, 440, "Load balancer", ["health check 1 s"], "gray", title_size=20, line_size=16)
    rc = box(c, 45, 500, 255, 610, "Reconnect", ["capped backoff,", "full jitter"], "gray", title_size=20, line_size=16)

    gws = []
    for i in range(4):
        y0 = 190 + i * 112
        kind = "red" if f"g{i}" == w["crashGateway"] else "teal"
        lines = ["crashed at 6 s"] if kind == "red" else ["~100k sockets"]
        gws.append(box(c, 320, y0, 540, y0 + 96, f"Gateway g{i}", lines, kind, title_size=19, line_size=16))
    crashed = gws[1]
    cross(c, crashed.x1 - 22, crashed.y0 + 22, 10, PAL["red"][0])

    reg = box(c, 610, 190, 905, 300, "Session registry", ["(user, device) -> gateway,", "session number per connect"],
              "purple", title_size=19, line_size=16)
    rt = box(c, 610, 330, 905, 440, "Router", ["groups recipients by gateway:", "one RPC per gateway"], "blue",
             title_size=19, line_size=16)
    pr = box(c, 610, 470, 905, 600, "Presence service", ["1 batch/s per gateway,", "lazy: visible users only,",
                                                          "30 s grace period"], "teal", title_size=19, line_size=16)

    ds = box(c, 965, 190, 1255, 300, "DeliveryService", ["store, fan out, push;", "resume from cursors"], "amber",
             title_size=19, line_size=16)
    thr = fan["threshold"]
    fw = box(c, 965, 330, 1255, 440, "Fan-out on write", [f"<= {thr} members: a pointer", "in every member's inbox"],
             "amber", title_size=19, line_size=16)
    fr = box(c, 965, 470, 1255, 600, "Fan-out on read", [f"> {thr} members: stored once,", "read by cursor on resume"],
             "amber", title_size=19, line_size=16)

    c.rect(1310, 180, 1760, 600, 16, WHITE, PAL["green"][0], 1.6)
    c.text(1328, 190, f"{w['partitions']} partitions, ring of 64 vnodes", 17, bold=True, color=PAL["green"][0])
    for i in range(8):
        col, row = i % 4, i // 4
        x0, y0 = 1328 + col * 106, 228 + row * 118
        box(c, x0, y0, x0 + 96, y0 + 102, f"p{i}", ["L S A"], "green", title_size=18, line_size=16)
    c.text(1328, 470, "L leader: seq per conversation,", 16, color=QUIET)
    c.text(1328, 494, "dedupe (sender, clientMsgId).", 16, color=QUIET)
    c.text(1328, 518, "S sync follower: ack after 2 of 3.", 16, color=QUIET)
    c.text(1328, 542, "A async follower: may lag; token", 16, color=QUIET)
    c.text(1328, 566, "minSeq sends a read to L.", 16, color=QUIET)

    c.line([(lb.x1, lb.cy), (290, lb.cy)])
    c.line([(290, gws[0].cy), (290, gws[-1].cy)])
    for g in gws:
        c.arrow([(290, g.cy), (g.x0, g.cy)])
    c.arrow([(dev.cx, dev.y1), (dev.cx, lb.y0)])
    c.arrow([(rc.cx, rc.y0), (rc.cx, lb.y1)])
    c.arrow([(gws[0].x1, 238), (reg.x0, 238)], "register", at=(575, 222))
    c.arrow([(rt.x0, 385), (gws[1].x1 + 8, 385)])
    c.arrow([(gws[3].x1, 560), (pr.x0, 560)], "batches", at=(575, 586))
    c.arrow([(ds.x0, 245), (reg.x1, 245)], "lookup", at=(935, 228))
    c.arrow([(ds.x0, 280), (930, 280), (930, 385), (rt.x1, 385)])
    c.arrow([(ds.cx, ds.y1), (ds.cx, fw.y0)])
    c.arrow([(fw.x1, 385), (1310, 385)])
    c.arrow([(fr.x1, 535), (1310, 535)])
    c.arrow([(ds.x1, 245), (1310, 245)], "append", at=(1283, 228))

    # Numbers from the golden files.
    hot = part["hotConversation"]
    ev = rec["events"]
    co = pres["coalescing"]
    le = pres["lazyVsEager"]
    facts = [
        ("Add partition p8", [f"ring moves {part['addPartition']['movedPct']:g}% of conversations",
                              f"hash % N would move {part['moduloMovedPct']:g}%"], "green"),
        ("Hot group pinned", [f"partition shared with {hot['unpinned']['conversationsSharingIt']}",
                              f"conversations -> {hot['pinned']['conversationsSharingIt']}"], "green"),
        (f"Receipts, {rec['members']:,} members", [f"{ev['naiveEveryMemberEveryRead']:,} events naive",
                                                   f"{ev['aggregatedEverySecond']:,} aggregated per second"], "purple"),
        ("Presence", [f"{co['heartbeats']:,} pings -> {co['batchesToPresence']} batches",
                      f"{le['eagerNotifications']:,} eager -> {le['lazyNotifications']} lazy"], "teal"),
    ]
    for i, (title, lines, kind) in enumerate(facts):
        x0 = 45 + i * 434
        box(c, x0, 640, x0 + 414, 770, title, lines, kind, title_size=19, line_size=16)

    # 2. Load test --------------------------------------------------------------------
    zone(c, 20, 820, 1780, 1360,
         f"2. make load-test: {w['users']:,} users, {w['messagesPerSec']:,} messages/s for {w['durationSec']} s, "
         f"{w['gateways']} gateways, {w['partitions']} partitions; {w['crashGateway']} crashes at {w['crashAtSec']} s",
         "green")
    rows = load["results"]
    panels = [("Reconnect peak (handshakes/s)", "reconnectPeakPerSec", 60, 620),
              ("p99 delivery, send to app (ms)", "p99Ms", 660, 1200),
              ("Inbox writes per second", "inboxWritesPerSec", 1240, 1760)]
    top, bottom = 920, 1210
    for title, key, x0, x1 in panels:
        c.text(x0, 866, title, 19, bold=True)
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
    x = 60
    for i, r in enumerate(rows):
        b = chip(c, x, 1250, f"{i + 1}. {r['config']}", CONFIG_KIND[i], size=16, h=30)
        x = b.x1 + 16
    lost = sum(r["lostMessages"] for r in rows)
    dups = sum(r["duplicatesToApp"] for r in rows)
    c.text(60, 1300, f"Every configuration: lost messages {lost}, duplicates delivered to the app {dups}, "
                     f"out of order {sum(r['outOfOrder'] for r in rows)} (checked for "
                     f"{rows[0]['expectedDeliveries']:,} message-device pairs).", 17, color=QUIET)

    legend(c, [("teal", "connections / presence"), ("purple", "registry / receipts"), ("blue", "routing"),
               ("amber", "delivery and fan-out"), ("green", "storage / healthy run"), ("red", "failure"),
               ("gray", "client"), ("arrow", "call")])
    return c


DIAGRAMS = {"scaling": scaling}

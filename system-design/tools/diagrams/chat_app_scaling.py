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

    c = Canvas(1504, "Chat app at scale: gateways, partitions, fan-out and a gateway crash",
               "Scaled backbone of chat-app/ (gateway.js, partitioning.js, fanout.js, device.js, presence-scale.js). "
               "Numbers come from tests/regression/golden/*.json.")

    # 1. Deployment ------------------------------------------------------------------
    zone(c, 20, 130, 1780, 835, "1. Connections on gateways, routing by session registry, storage partitioned by conversation", "blue")
    dev = box(c, 45, 190, 230, 310, "Devices", ["dedupe by id,", "hold back gaps"], "gray", title_size=20, line_size=16)
    lb = box(c, 45, 440, 230, 560, "Load balancer", ["health check 1 s"], "gray", title_size=20, line_size=16)
    rc = box(c, 45, 695, 230, 815, "Reconnect", ["capped backoff,", "full jitter"], "gray", title_size=20, line_size=16)

    tier = (290, 185, 475, 815)
    c.rect(*tier, 16, WHITE, PAL["teal"][0], 1.6)
    c.text(308, 195, "Gateway tier", 17, bold=True, color=PAL["teal"][0])
    gws = []
    for i in range(4):
        y0 = 230 + i * 144
        kind = "red" if f"g{i}" == w["crashGateway"] else "teal"
        lines = ["crashed at 6 s"] if kind == "red" else ["~100k sockets"]
        gws.append(box(c, 304, y0, 461, y0 + 128, f"Gateway g{i}", lines, kind, title_size=19, line_size=16))
    crashed = gws[1]
    cross(c, crashed.x1 - 22, crashed.y0 + 22, 10, PAL["red"][0])

    reg = box(c, 632, 190, 885, 290, "Session registry", ["(user, device) -> gateway,", "session number per connect"],
              "purple", title_size=19, line_size=16)
    rt = box(c, 632, 345, 885, 445, "Router", ["groups recipients by", "gateway: one RPC each"], "blue",
             title_size=19, line_size=16)
    pr = box(c, 632, 520, 885, 645, "Presence service", ["1 batch/s per gateway,", "lazy: visible users only,",
                                                         "30 s grace period"], "teal", title_size=19, line_size=16)

    thr = fan["threshold"]
    fw = box(c, 1015, 190, 1280, 290, "Fan-out on write", [f"<= {thr} members: a pointer", "in every member's inbox"],
             "amber", title_size=19, line_size=16)
    ds = box(c, 1015, 345, 1280, 500, "DeliveryService", ["store, fan out, push;", "resume from cursors"], "amber",
             title_size=19, line_size=16)
    fr = box(c, 1015, 555, 1280, 645, "Fan-out on read", [f"> {thr} members: stored once,", "read by cursor on resume"],
             "amber", title_size=19, line_size=16)

    c.rect(1405, 185, 1760, 645, 16, WHITE, PAL["green"][0], 1.6)
    c.text(1423, 195, f"{w['partitions']} partitions, ring of 64 vnodes", 17, bold=True, color=PAL["green"][0])
    for i in range(8):
        col, row = i % 4, i // 4
        x0, y0 = 1422 + col * 81, 230 + row * 130
        box(c, x0, y0, x0 + 76, y0 + 114, f"p{i}", ["L S A"], "green", title_size=18, line_size=16)
    c.text(1423, 498, "L leader: seq per conversation,", 16, color=QUIET)
    c.text(1423, 522, "dedupe (sender, clientMsgId).", 16, color=QUIET)
    c.text(1423, 546, "S sync follower: ack after 2 of 3.", 16, color=QUIET)
    c.text(1423, 570, "A async follower: may lag; token", 16, color=QUIET)
    c.text(1423, 594, "minSeq sends a read to L.", 16, color=QUIET)

    c.arrow([(dev.cx, dev.y1), (dev.cx, lb.y0)])
    c.arrow([(rc.cx, rc.y0), (rc.cx, lb.y1)])
    c.arrow([(lb.x1, lb.cy), (290, lb.cy)])
    c.arrow([(475, reg.cy), (reg.x0, reg.cy)], "register")
    c.arrow([(rt.x0, rt.cy), (475, rt.cy)], "push")
    c.arrow([(475, 473), (ds.x0, 473)], "send", at=(550, 473))
    c.arrow([(475, pr.cy), (pr.x0, pr.cy)], "batches")
    c.arrow([(rt.cx, rt.y0), (rt.cx, reg.y1)])
    c.text(rt.cx + 14, 306, "lookup", 18, color=QUIET)
    c.arrow([(ds.x0, rt.cy), (rt.x1, rt.cy)], "route")
    c.arrow([(ds.cx, ds.y0), (ds.cx, fw.y1)])
    c.arrow([(ds.cx, ds.y1), (ds.cx, fr.y0)])
    c.arrow([(fw.x1, fw.cy), (1405, fw.cy)])
    c.arrow([(ds.x1, ds.cy), (1405, ds.cy)])
    c.text_c(1337, ds.cy - 17, "append", 18, color=QUIET)
    c.arrow([(fr.x1, fr.cy), (1405, fr.cy)])

    # Numbers from the golden files.
    hot = part["hotConversation"]
    ev = rec["events"]
    co = pres["coalescing"]
    le = pres["lazyVsEager"]
    facts = [
        ("Presence", [f"{co['heartbeats']:,} pings -> {co['batchesToPresence']} batches",
                      f"{le['eagerNotifications']:,} eager -> {le['lazyNotifications']} lazy"], "teal", 500, 790, 755),
        (f"Receipts, {rec['members']:,} members", [f"{ev['naiveEveryMemberEveryRead']:,} events naive",
                                                   f"{ev['aggregatedEverySecond']:,} events, flushed every 1 s"],
         "purple", 810, 1110, 1065),
        ("Hot group pinned", [f"partition shared with {hot['unpinned']['conversationsSharingIt']}",
                              f"conversations -> {hot['pinned']['conversationsSharingIt']}"], "green", 1125, 1444, 1428),
        ("Add partition p8", [f"ring moves {part['addPartition']['movedPct']:g}% of conversations",
                              f"hash % N would move {part['moduloMovedPct']:g}%"], "green", 1462, 1760, 1615),
    ]
    for title, lines, kind, x0, x1, x in facts:
        box(c, x0, 705, x1, 815, title, lines, kind, title_size=19, line_size=16)
        c.arrow([(x, 705), (x, 645)], dash=True)

    # 2. Load test --------------------------------------------------------------------
    zone(c, 20, 865, 1780, 1390,
         f"2. make load-test: {w['users']:,} users, {w['messagesPerSec']:,} messages/s for {w['durationSec']} s, "
         f"{w['gateways']} gateways, {w['partitions']} partitions; {w['crashGateway']} crashes at {w['crashAtSec']} s",
         "green")
    rows = load["results"]
    panels = [("Reconnect peak (handshakes/s)", "reconnectPeakPerSec", 60, 620),
              ("p99 delivery, send to app (ms)", "p99Ms", 660, 1200),
              ("Inbox writes per second", "inboxWritesPerSec", 1240, 1760)]
    top, bottom = 965, 1255
    for title, key, x0, x1 in panels:
        c.text(x0, 911, title, 19, bold=True)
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
        b = chip(c, x, 1295, f"{i + 1}. {r['config']}", CONFIG_KIND[i], size=16, h=30)
        x = b.x1 + 16
    lost = sum(r["lostMessages"] for r in rows)
    dups = sum(r["duplicatesToApp"] for r in rows)
    c.text(60, 1345, f"Every configuration: lost messages {lost}, duplicates delivered to the app {dups}, "
                     f"out of order {sum(r['outOfOrder'] for r in rows)} (checked for "
                     f"{rows[0]['expectedDeliveries']:,} message-device pairs).", 17, color=QUIET)

    legend(c, [("teal", "connections / presence"), ("purple", "registry / receipts"), ("blue", "routing"),
               ("amber", "delivery and fan-out"), ("green", "storage / healthy run"), ("red", "failure"),
               ("gray", "client / no crash"), ("arrow", "call"), ("dash", "result measured on")])
    return c


DIAGRAMS = {"scaling": scaling}

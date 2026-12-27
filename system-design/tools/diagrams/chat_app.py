"""Diagrams of system-design/chat-app (Node.js): architecture and worked examples.

The worked examples are read from chat-app/tests/regression/golden/*.json, so
every number in the image is what the lesson code produced.

Author: Animesh Kumar Dubey
"""

from render_diagrams import EDGE, INK, PAL, QUIET, WHITE, Canvas, box, chip, cross, golden, legend, line_height, wrap, zone

PATTERN = "chat-app"

# One colour per user in the ordering example.
USER_KIND = {"ana": "blue", "bob": "purple", "cara": "teal", "dan": "amber"}
# Receipt states: the colours are kept in the legend.
STATE_KIND = {"sent": "gray", "delivered": "blue", "read": "green"}


def architecture() -> Canvas:
    c = Canvas(934, "Chat app: send, fan out, push, sync",
               "chat-app/ (Node.js, zero dependencies). REST for sending and syncing, one Server-Sent Events "
               "stream per device for live events.")
    ph = box(c, 30, 230, 240, 350, "Phone (ana)", ["online: SSE stream", "+ heartbeats"], "gray")
    lp = box(c, 30, 500, 240, 620, "Laptop (bob)", ["was offline:", "GET /sync, then ack"], "gray")
    zone(c, 320, 150, 1300, 790, "Chat service instance (service.js + chat.js)", "blue")
    hd = box(c, 350, 200, 760, 320, "node:http handler", ["POST .../messages  POST .../read", "GET /sync  POST /sync/ack"], "blue")
    hub = box(c, 800, 200, 1270, 320, "ConnectionHub + SSE", ["hub.js: user -> device sinks", "sse.js: GET /events, Last-Event-ID"],
              "teal")
    cs = box(c, 350, 380, 1270, 470, "ChatService (chat.js)", ["send: store -> inbox per member -> push -> receipts"], "amber")
    w, gap, x0 = 215, 20, 350
    names = [("ConversationStore", ["seq per conversation,", "dedupe clientMsgId"]),
             ("InboxLog", ["one log per user,", "cursor per device"]),
             ("ReceiptTracker", ["delivered / read", "watermarks"]),
             ("PresenceTracker", ["heartbeats,", "30 s timeout"])]
    parts = [box(c, x0 + i * (w + gap), 540, x0 + i * (w + gap) + w, 660, t, ls, "blue", title_size=18, line_size=16)
             for i, (t, ls) in enumerate(names)]
    c.text(500, 700, "Time comes from an injected clock (clock.js), so tests never sleep.", 17, color=QUIET)
    c.text(500, 730, "The message bodies stored here are in memory; production writes them to a database.", 17,
           color=QUIET)
    ps = box(c, 1370, 200, 1770, 320, "Pub/sub between servers", ["reaches the server that", "holds the device's stream"],
             "gray")
    pn = box(c, 1370, 375, 1770, 475, "Push notifications", ["APNs / FCM wake devices", "that have no stream"], "gray")
    db = box(c, 1370, 600, 1770, 720, "Message database", ["partitioned by conversation,", "ordered by seq"], "green")

    c.arrow([(ph.x1, 260), (hd.x0, 260)])
    c.text_c(280, 243, "HTTP", 17, color=QUIET)
    c.arrow([(hub.cx, hub.y0), (hub.cx, 128), (ph.cx, 128), (ph.cx, ph.y0)], "text/event-stream",
            at=(560, 128), color=PAL["teal"][0], label_color=PAL["teal"][0])
    c.arrow([(lp.x1, 560), (300, 560), (300, 290), (hd.x0, 290)])
    c.text_c(268, 543, "sync", 17, color=QUIET)
    c.arrow([(555, hd.y1), (555, cs.y0)])
    c.arrow([(1035, cs.y0), (1035, hub.y1)])
    c.text(1049, 340, "push", 17, color=QUIET)
    for p in parts:
        c.arrow([(p.cx, cs.y1), (p.cx, p.y0)])
    c.arrow([(parts[0].cx, parts[0].y1), (parts[0].cx, 770), (1330, 770), (1330, 660), (db.x0, 660)],
            "production: durable writes", at=(840, 770), dash=True)
    c.arrow([(hub.x1, 260), (ps.x0, 260)], dash=True)
    c.arrow([(cs.x1, 425), (pn.x0, 425)], dash=True)
    legend(c, [("blue", "service component"), ("amber", "orchestration"), ("teal", "real-time push"),
               ("green", "source of truth"), ("gray", "client / production only"), ("arrow", "call / request"),
               ("arrow-teal", "event stream"), ("dash", "production-only path")])
    return c


def _presence_bars(rows, timeout):
    """Each device's online interval: from its first heartbeat to last heartbeat + timeout, or its disconnect."""
    active, bars = {}, []
    for r in rows:
        t, action = r["t"], r["action"]
        if action.startswith("heartbeat "):
            dev = action.split()[1]
            start, _ = active.get(dev, (t, t))
            active[dev] = (start, t)
        elif action.startswith("disconnect "):
            dev = action.split()[1]
            start, _ = active.pop(dev)
            bars.append((dev, start, t, "disconnect"))
        for dev, (start, last) in list(active.items()):
            if last + timeout <= t:
                bars.append((dev, start, last + timeout, "timeout"))
                del active[dev]
    return bars


def algorithms() -> Canvas:
    c = Canvas(1344, "Chat app: order, receipts, presence and offline sync",
               "Every number below is read from chat-app/tests/regression/golden/ (manual clock, scripted "
               "users, no randomness).")

    # 1. Ordering ---------------------------------------------------------------------
    od = golden(PATTERN, "ordering.json")
    zone(c, 20, 140, 880, 540, "1. One order for everyone: the server assigns seq", "blue")
    c.text(40, 178, f"Group {od['conversation']}: sends in the order they reach the server (ordering.json)", 17,
           color=QUIET)
    y = 214
    for s in od["sends"]:
        a = chip(c, 40, y, f"{s['sender']}  clientMsgId {s['clientMsgId']}", USER_KIND[s["sender"]], size=17)
        b = chip(c, a.x1 + 60, y, f"seq {s['seq']}", "amber" if s["duplicate"] else "green", size=17, bold=True)
        c.arrow([(a.x1, a.cy), (b.x0, b.cy)])
        note = "retry after a lost ack: same seq, not stored again" if s["duplicate"] else "stored"
        c.text(b.x1 + 16, y + 6, note, 17, color=QUIET)
        y += 40
    c.text(40, y + 8, "History every member reads:", 18, bold=True)
    x = 40
    for seq, sender, _body in od["history"]:
        b = chip(c, x, y + 40, f"{seq} {sender}", USER_KIND[sender], size=17)
        x = b.x1 + 12

    # 2. Receipts ---------------------------------------------------------------------
    rc = golden(PATTERN, "receipts.json")
    zone(c, 900, 140, 1780, 540, "2. Receipts in a four-person group (ana sends)", "green")
    snaps = rc["snapshots"]
    recipients = list(snaps[0]["messages"][0]["recipients"])
    cell, label_w = 34, 300
    gx = 920 + label_w
    for j, m in enumerate(snaps[0]["messages"]):
        cx0 = gx + j * (3 * cell + 3 * 4 + 22)
        c.text_c(cx0 + (3 * cell + 8) / 2, 204, f"seq {m['seq']}", 17, bold=True)
        for k, user in enumerate(recipients):
            c.text_c(cx0 + k * (cell + 4) + cell / 2, 234, user[0], 16, color=QUIET)
    c.text(gx + 3 * (3 * cell + 34) + 4, 192, "status", 17, bold=True)
    y = 258
    for snap in snaps:
        lines = wrap(snap["step"], 17, label_w - 30)
        for i, ln in enumerate(lines):
            c.text(920, y + i * 22 + (0 if len(lines) > 1 else 6), ln, 17)
        for j, m in enumerate(snap["messages"]):
            cx0 = gx + j * (3 * cell + 3 * 4 + 22)
            for k, user in enumerate(recipients):
                stroke, fill = PAL[STATE_KIND[m["recipients"][user]]]
                c.rect(cx0 + k * (cell + 4), y, cx0 + k * (cell + 4) + cell, y + cell, 6, fill, stroke, 2)
        overall = snap["messages"][0]["status"]
        c.text(gx + 3 * (3 * cell + 34) + 4, y + 6, overall, 17, bold=True, color=PAL[STATE_KIND[overall]][0])
        y += 58
    c.text(920, y - 4, f"Columns: {', '.join(recipients)}. A message shows 'read' only when every recipient has", 16,
           color=QUIET)
    c.text(920, y + 18, "read it; each member keeps two watermarks (highest delivered, highest read seq).", 16,
           color=QUIET)

    # 3. Presence ---------------------------------------------------------------------
    pr = golden(PATTERN, "presence.json")
    timeout = pr["timeoutMs"]
    zone(c, 20, 570, 1780, 880, f"3. Presence: heartbeats and a {timeout // 1000} s timeout per device (presence.json)",
         "teal")
    end = max(r["t"] for r in pr["rows"]) + 5000
    X = lambda ms: 220 + ms * 1500 / end  # noqa: E731
    lanes = {"online": 630, "phone": 690, "laptop": 750}
    for name, ly in lanes.items():
        c.text(40, ly - 1, "ana online" if name == "online" else f"{name}", 18, bold=name == "online")
    for dev, t0, t1, why in _presence_bars(pr["rows"], timeout):
        stroke, fill = PAL["teal"]
        c.rect(X(t0), lanes[dev] - 2, X(t1), lanes[dev] + 24, 6, fill, stroke, 2)
        c.text(X(t1) + 8, lanes[dev] + 1, "expired" if why == "timeout" else "closed", 16, color=QUIET)
    for r in pr["rows"]:
        if r["action"].startswith("heartbeat "):
            c.circle(X(r["t"]), lanes[r["action"].split()[1]] + 11, 7, PAL["green"][0])
    prev = None
    for r in pr["rows"] + [{"t": end, "online": None}]:
        if prev is not None and prev["online"]:
            stroke, fill = PAL["green"]
            c.rect(X(prev["t"]), lanes["online"] - 2, X(r["t"]), lanes["online"] + 24, 6, fill, stroke, 2)
        if prev is None or r["online"] != prev["online"]:
            prev = r
    for r in pr["rows"]:
        if r["wentOffline"]:
            cross(c, X(r["t"]), lanes["online"] + 11, 8, PAL["red"][0])
            c.text(X(r["t"]) + 16, lanes["online"] + 1, "sweep: offline event to contacts", 16, color=PAL["red"][0])
    axis_y = 800
    c.line([(X(0), axis_y), (X(end), axis_y)], EDGE, 2)
    for s in range(0, end // 1000 + 1, 10):
        c.line([(X(s * 1000), axis_y), (X(s * 1000), axis_y + 8)], EDGE, 2)
        c.text_c(X(s * 1000), axis_y + 22, f"{s} s", 16, color=QUIET)
    c.text(40, 838, "A device counts until its last heartbeat + timeout; the user is online while any device is.",
           17, color=QUIET)

    # 4. Offline sync -------------------------------------------------------------------
    ib = golden(PATTERN, "inbox_sync.json")
    zone(c, 20, 910, 1780, 1230, "4. Offline sync: one inbox per user, one cursor per device (inbox_sync.json)", "amber")
    entries = {}
    for step in ib["steps"]:
        for e in step.get("entries", []):
            entries[e[0]] = e
    ex0, ew = 230, 160
    c.text(40, 976, "bob's inbox", 18, bold=True)
    for n in range(1, ib["latest"] + 1):
        _, conv, seq, sender = entries[n]
        x = ex0 + (n - 1) * (ew + 12)
        box(c, x, 960, x + ew, 1035, f"#{n}", [f"{conv} {seq} {sender}"], "amber", title_size=18, line_size=14)
    rows = {"phone": 1076, "laptop": 1156}
    for dev, ry in rows.items():
        c.text(40, ry + 4, f"{dev} cursor", 18, bold=True)
    X2 = lambda n: ex0 + n * (ew + 12) - 6  # noqa: E731 - just after entry n
    phone_acks = [s["cursor"] for s in ib["steps"] if s["device"] == "phone" and s["action"].startswith("ack")]
    prevc = 0
    for cur in phone_acks:
        c.arrow([(X2(prevc) + 6, rows["phone"] + 14), (X2(cur), rows["phone"] + 14)], color=PAL["green"][0])
        c.text_c((X2(prevc) + X2(cur)) / 2, rows["phone"] - 16, f"sync, ack {cur}", 16, color=QUIET, bg=WHITE)
        prevc = cur
    late = [s for s in ib["steps"] if "ignored" in s["action"]]
    if late:
        # The late ack is not the last step: say which ack it came after.
        before = ib["steps"][:ib["steps"].index(late[0])]
        after = [s["cursor"] for s in before if s["device"] == "phone" and s["action"].startswith("ack")][-1]
        c.text(X2(ib["latest"]) + 24, rows["phone"] + 4, f"{late[0]['action']} after ack {after}:", 16, color=QUIET)
        c.text(X2(ib["latest"]) + 24, rows["phone"] + 26, "cursors never move back", 16, color=QUIET)
    laptop = [s for s in ib["steps"] if s["device"] == "laptop"]
    c.arrow([(X2(0) + 6, rows["laptop"] + 14), (X2(ib["latest"]), rows["laptop"] + 14)], dash=True,
            color=PAL["red"][0])
    c.text_c((X2(0) + X2(ib["latest"])) / 2, rows["laptop"] - 16,
             f"got {len(laptop[0]['entries'])} entries, crashed before ack: cursor still {laptop[-1]['cursor']}",
             16, color=QUIET, bg=WHITE)
    c.text(X2(ib["latest"]) + 24, rows["laptop"] + 4, "next sync resends them (at least", 16, color=QUIET)
    c.text(X2(ib["latest"]) + 24, rows["laptop"] + 26, "once; the device drops known ids)", 16, color=QUIET)
    legend(c, [("green", "stored / read / online"), ("blue", "delivered / ana"), ("purple", "bob"),
               ("teal", "device alive / cara"), ("gray", "sent"), ("amber", "retry / inbox entry"),
               ("dot-green", "heartbeat"), ("x-red", "went offline"), ("arrow", "server assigns seq"),
               ("arrow-green", "cursor advance"), ("dash-red", "sync without an ack")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

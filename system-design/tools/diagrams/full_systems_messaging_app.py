"""Diagrams of system-design/full-systems/messaging-app (Python 3.12).

architecture: phones and a linked laptop, the load balancer, the gateways with the connection
              registry, the services (directory and pre-keys, send and sequencer, groups,
              receipts, presence), the per-device inboxes sharded by user id, push and the encrypted
              media store, with the numbered path of one message from encryption to the ack.
algorithms:   (1) X3DH and the double ratchet: forward secrecy and break-in recovery, safety
              numbers, a ghost device; (2) group fan-out, pairwise against sender keys, and key
              rotation on removal; (3) store-and-forward delivery: order by server seq, dedupe,
              receipts, push wake-ups; (4) gateways: fencing and the reconnect storm.
scaling:      (1) the New Year's Eve load test on a virtual clock (four configs); (2) connected
              devices and inbox depth around a gateway crash, fixed against jittered reconnects;
              (3) the capacity plan; (4) what changes at 10x and 100x.

Every number drawn is read from full-systems/messaging-app/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import EDGE, INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "full-systems/messaging-app"

LIGHT = (203, 208, 216)


def _g(name):
    return golden(PATTERN, f"{name}.json")


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _num(c, x, y, n):
    """A numbered step marker on an arrow."""
    c.rect(x - 13.5, y - 13.5, x + 13.5, y + 13.5, 13.5, PAL["blue"][0])
    c.text_c(x, y, str(n), 17, bold=True, color=(255, 255, 255))


def _bar(c, x, y, w, h, kind):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 1.5)


def _sec(ms):
    if ms is None:
        return "-"
    return f"{ms / 1000:,.1f} s" if ms >= 10_000 else f"{ms:,} ms"


def _yes(v):
    return "yes" if v else "no"


def _by_config():
    return {r["config"]: r for r in _g("load_test")["results"]}


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    e = _g("e2ee")
    md = _g("multidevice")
    dl = _g("delivery")
    c = Canvas(1190, "Messenger: the whole system, from one encrypted message to every device",
               "full-systems/messaging-app/ (Node.js 22, standard library). The server routes and stores "
               "ciphertext only; keys live on the devices.")

    # Five rows: a request row holds one gateway, one service and its storage where it can.
    rows = [258, 382, 506, 630, 786]
    h = 48

    alice = box(c, 30, rows[0] - h, 250, rows[0] + h, "Alice's phone", ["identity key, sessions,", "encrypts per device"],
                "gray", title_size=20, line_size=16)
    bob = box(c, 30, rows[2] - h, 250, rows[2] + h, "Bob's phone", ["online: decrypts,", "acks, sends receipts"], "gray",
              title_size=20, line_size=16)
    laptop = box(c, 30, rows[3] - h, 250, rows[3] + h, "Bob's laptop", ["linked, own keys,", "offline right now"], "gray",
                 title_size=20, line_size=16)
    apns = box(c, 30, rows[4] - h, 250, rows[4] + h, "APNs / FCM", ["wake-up only:", "no sender, no text"], "teal",
               title_size=20, line_size=16)

    zone(c, 310, 165, 600, 856, "Gateways", "amber")
    gws = [box(c, 330, y - 45, 580, y + 45, f"gw-{i}", ["long-lived connections,", "wake on new entry"], "amber",
               title_size=19, line_size=16) for i, y in enumerate(rows[:3])]
    reg = box(c, 330, 622, 580, 834, "Connection registry", ["device -> gateway, epoch;", "fenced unregister;",
                                                             "a lease drops a dead", "gateway's devices"],
              "amber", title_size=19, line_size=16)

    zone(c, 735, 165, 1340, 856, "Services (port 18147)", "blue")
    left = [("Directory + keys", ["signed device lists,", "pre-key bundles (pop one)"], "blue"),
            ("Fetch, acks, receipts", ["delivered on first ack,", "read when read"], "blue"),
            ("Send + sequencer", ["seq per conversation, 409,", "dedupe by client id (7 days)"], "green"),
            ("Groups", ["members, admin,", "system entries in order"], "blue"),
            ("Presence", ["last seen to the minute,", "privacy + reciprocity"], "blue")]
    dirx, rcpt, sendb, groups, pres = [
        box(c, 755, y - h, 1015, y + h, t, ls, k, title_size=19, line_size=16) for y, (t, ls, k) in zip(rows, left)]
    fan = box(c, 1085, sendb.y0, 1320, groups.y1, "Fan-out on write",
              ["per recipient device", "1:1: one ciphertext each", "groups: one shared body,", "a pointer per device",
               "sender keys: one", "encryption per message"], "green", title_size=19, line_size=16)
    push = box(c, 1085, pres.y0, 1320, pres.y1, "Push", ["one pending wake", "per device (coalesced)"], "teal",
               title_size=19, line_size=16)

    zone(c, 1400, 165, 1755, 856, "Storage", "purple")
    ddb = box(c, 1420, dirx.y0, 1735, dirx.y1, "Directory DB", ["users, devices, device lists,", "one-time pre-keys"],
              "purple", title_size=19, line_size=16)
    inbox = box(c, 1420, rcpt.y0, 1735, groups.y1, "Per-device inboxes", ["sharded by user id (hash ring),",
                                                                         "entry = seq, prev, ciphertext;",
                                                                         "deleted on ack, TTL 30 days,",
                                                                         "shared bodies refcounted"],
                "purple", title_size=19, line_size=16)
    media = box(c, 1420, pres.y0, 1735, pres.y1, "Media blobs", ["AES-GCM ciphertext, random id;",
                                                                 "the key travels in the message"],
                "purple", title_size=19, line_size=16)

    c.arrow([(alice.x1, alice.cy), (gws[0].x0, alice.cy)], both=True)
    c.arrow([(bob.x1, bob.cy), (gws[2].x0, bob.cy)], both=True)
    _num(c, 280, bob.cy, 6)
    c.arrow([(alice.cx, alice.y0), (alice.cx, 134), (1778, 134), (1778, media.cy), (media.x1, media.cy)],
            label="photo, encrypted once on the phone: POST /v1/media", at=(900, 134))

    bus, pres_in = 660, pres.y0 + 26
    for g in gws:
        c.line([(g.x1, g.cy), (bus, g.cy)])
        c.circle(bus, g.cy, 6, EDGE)
    c.line([(bus, gws[0].cy), (bus, pres_in)])
    for b, y in ((dirx, dirx.cy), (rcpt, rcpt.cy), (sendb, sendb.cy), (groups, groups.cy), (pres, pres_in)):
        c.arrow([(bus, y), (b.x0, y)])
    _num(c, 698, dirx.cy, 1)
    _num(c, 698, rcpt.cy, 6)
    _num(c, 698, sendb.cy, 2)

    c.arrow([(dirx.x1, dirx.cy), (ddb.x0, dirx.cy)], label="keys, device lists", at=(1202, dirx.cy))
    c.arrow([(rcpt.x1, rcpt.cy), (inbox.x0, rcpt.cy)], both=True, label="read, delete, add receipts", at=(1202, rcpt.cy))
    c.arrow([(sendb.x1, sendb.cy), (fan.x0, sendb.cy)])
    c.arrow([(groups.x1, groups.cy), (fan.x0, groups.cy)])
    c.arrow([(fan.x1, fan.cy), (inbox.x0, fan.cy)])
    _num(c, 1370, fan.cy, 3)

    ask = (groups.y1 + pres.y0) / 2
    c.arrow([(1110, fan.y1), (1110, ask), (reg.x1, ask)], label="which gateway holds it?", at=(885, ask))
    c.arrow([(reg.cx, reg.y0), (reg.cx, gws[2].y1)], dash=True)
    _num(c, reg.cx, 588, 4)
    c.arrow([(pres.x0, pres.y1 - 20), (reg.x1, pres.y1 - 20)])
    c.text_c(668, pres.y1 - 6, "online?", 17, color=QUIET)
    c.arrow([(1175, fan.y1), (1175, push.y0)], dash=True)
    c.text(1190, ask - 10, "not connected", 17, color=QUIET)
    c.arrow([(push.cx, push.y1), (push.cx, 880), (apns.cx, 880), (apns.cx, apns.y1)], dash=True)
    _num(c, 660, 880, 5)
    c.arrow([(apns.cx, apns.y0), (apns.cx, laptop.y1)], dash=True)

    y = 915
    c.text(40, y, "One message, step by step", 20, bold=True)
    sizes = e["serverView"]["ciphertextBytes"]
    left = [
        "(1) Alice's phone fetches Bob's signed device list and one pre-key bundle per device (Bob may be "
        f"offline): X3DH gives a shared secret; a one-time pre-key is used once ({e['prekeys']['oneTimeBefore']} "
        f"-> {e['prekeys']['oneTimeAfterFirstContact']} left).",
        f"(2) The phone encrypts once per recipient device ({md['steps'][1]['copies']} copies for Bob's phone, laptop and "
        f"tablet) and sends one envelope with a client message id; ciphertexts of {min(sizes)} to {max(sizes)} bytes.",
        "(3) The sequencer gives the conversation's next seq and writes one inbox entry per device, linked to "
        "the previous entry that device got (prev). A stale device list is refused with 409.",
    ]
    right = [
        "(4) After each entry the server asks the registry which gateway holds the device; that gateway wakes "
        "the connection, which fetches its inbox.",
        f"(5) Offline devices get one content-free push ({dl['offline']['wakesSent']} for "
        f"{dl['offline']['inboxDepth']} waiting messages, payload: type and collapse key only).",
        "(6) The device decrypts, delivers in seq order and acks; the ack deletes the entry and the first ack "
        "per user becomes a \"delivered\" receipt to Alice. Photos go to the blob store once, encrypted.",
    ]
    _lines(c, 40, y + 34, left, size=16, step=23, color=INK, width=840)
    _lines(c, 920, y + 34, right, size=16, step=23, color=INK, width=840)
    legend(c, [("gray", "devices (hold keys)"), ("amber", "connections"), ("blue", "services"),
               ("green", "send path"), ("teal", "push"), ("purple", "storage"), ("arrow", "call"),
               ("dash", "wake-up")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _e2ee_panel(c, x0, y0, x1, y1):
    e = _g("e2ee")
    fs = e["forwardSecrecy"]
    zone(c, x0, y0, x1, y1, "1. End-to-end encryption: what a thief with Bob's session state can read", "purple",
         size=18)
    y = _lines(c, x0 + 24, y0 + 48, [
        "X3DH (identity, signed pre-key, one-time pre-key, ephemeral key) gives the first secret; the double "
        "ratchet derives a new key per message and a new DH pair on every change of direction.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)
    rows = [("a message Bob already read", fs["pastMessage"]),
            ("next message, same chain", fs["sameChainBeforeReply"]),
            ("after Bob replies once", fs["afterOneTurn"]),
            ("after two turns", fs["afterTwoTurns"])]
    for i, (label, res) in enumerate(rows):
        ry = y + 8 + i * 44
        c.text(x0 + 24, ry + 7, label, 15, bold=True, color=INK)
        safe = res == "cannot decrypt"
        chip(c, x0 + 300, ry, "cannot decrypt" if safe else "reads it", "green" if safe else "red", size=15, h=32)
    _lines(c, x0 + 470, y + 8, [
        ("Forward secrecy", INK, True),
        "Used message keys are deleted: the past stays closed.",
        ("Break-in recovery", INK, True),
        "Bob's next ratchet key was in the stolen state, so one turn is not enough; after two, fresh DH "
        "keys the thief never saw lock it out.",
    ], size=15, step=22, color=QUIET, width=x1 - x0 - 500)
    y = y + 8 + 4 * 44 + 10
    sn = e["safetyNumber"]
    _lines(c, x0 + 24, y, [
        (f"Safety number (both phones): {sn['alice']}", INK, True),
        f"Bob reinstalls: the number changes, Alice is warned; Alice had verified Bob, so sending stops "
        f"(\"{sn['sendToVerifiedContactBlocked']}\") until Alice checks again.",
        f"A server that adds a ghost device to Bob's account: \"{e['ghostDevice']['result']}\". Plaintext found "
        f"in server storage: {e['serverView']['plaintextFoundOnServer']}.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def _groups_panel(c, x0, y0, x1, y1):
    gr = _g("groups")
    zone(c, x0, y0, x1, y1, "2. Group messages: pairwise fan-out against sender keys", "green", size=18)
    y = y0 + 50
    c.text(x0 + 24, y, "ciphertext the sender uploads for one message (after the first), by group size", 15, bold=True,
           color=QUIET)
    sizes = sorted({f["size"] for f in gr["fanout"]})
    top = max(f["messages"][1]["uploadBytes"] for f in gr["fanout"])
    full = x1 - x0 - 420
    y += 30
    for s in sizes:
        pw = next(f for f in gr["fanout"] if f["size"] == s and f["mode"] == "pairwise")
        sk = next(f for f in gr["fanout"] if f["size"] == s and f["mode"] == "sender-keys")
        c.text(x0 + 24, y + 4, f"{s:,} members", 15, bold=True, color=INK)
        c.text(x0 + 24, y + 26, f"{pw['devices']:,} devices", 14, color=QUIET)
        for j, (f, kind) in enumerate(((pw, "red"), (sk, "green"))):
            m = f["messages"][1]
            w = full * m["uploadBytes"] / top
            _bar(c, x0 + 170, y + j * 24, w, 20, kind)
            c.text(x0 + 178 + max(w, 3), y + j * 24 + 1, f"{m['uploadBytes']:,} B, {m['encryptions']:,} enc", 14,
                   color=INK)
        y += 60
    rot = gr["rotation"]
    _lines(c, x0 + 24, y + 4, [
        "Sender keys: the first message to a member carries the sender's chain key, pairwise encrypted; after "
        "that one encryption and one shared body serve every device (the request still names each device).",
        (f"Dave removed: every member rotates its sender key ({rot['keyIdBefore']} -> {rot['keyIdAfter']}). "
         f"With the new ciphertext Dave gets: {rot['removedMemberWithCiphertext']}; without rotation Dave reads "
         f"\"{rot['removedMemberWithoutRotation']}\".", PAL["red"][0], False),
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def _delivery_panel(c, x0, y0, x1, y1):
    d = _g("delivery")
    zone(c, x0, y0, x1, y1, "3. Store-and-forward: exactly once, in order, per device", "blue", size=18)
    y = y0 + 52
    c.text(x0 + 24, y, "Entries arrive (seq):", 15, bold=True, color=QUIET)
    x = x0 + 220
    for i, (s, out) in enumerate(zip(d["reorder"]["arrived"], d["reorder"]["deliveredAfterEach"])):
        b = chip(c, x, y - 6, f"#{s}", "amber", size=15, h=30, bold=True)
        label = "hold" if not out else "deliver " + ",".join(str(v) for v in out)
        if not out and i == 2:
            label = "duplicate"
        c.text_c(b.cx, y + 44, label, 14, color=PAL["green"][0] if out else QUIET)
        x = b.x1 + 80
    y += 80
    r = d["receipts"]
    steps = [("sent", "gray"), ("delivered", "blue"), ("read", "green")]
    x = x0 + 24
    c.text(x, y + 6, "Receipts:", 15, bold=True, color=QUIET)
    x += 100
    prev = None
    for s, k in steps:
        b = chip(c, x, y, s, k, size=15, h=30, bold=True)
        if prev:
            c.arrow([(prev.x1 + 4, prev.cy), (b.x0 - 4, b.cy)])
        prev = b
        x = b.x1 + 40
    c.text(x + 10, y + 6, f"group: {r['groupAfterOneOfTwoRead']} until all read; receipts off: {r['readReceiptsOff']}",
           14, color=QUIET)
    y += 52
    _lines(c, x0 + 24, y, [
        f"Offline: {d['offline']['inboxDepth']} entries wait, {d['offline']['wakesSent']} wake-up "
        f"({d['offline']['wakesCoalesced']} coalesced); on reconnect all {len(d['offline']['afterReconnect']['delivered'])} "
        f"arrive in order and the inbox is {d['offline']['afterReconnect']['inboxDepth']}.",
        f"Lost ack: the entries come again, {d['lostAck']['duplicatesDropped']} duplicates dropped. Lost send "
        f"response: the same client id is resent and deduped (seq {d['lostResponse']['seq']}, stored once).",
        f"Dave's clock is {abs(d['clocks']['daveClockOffsetSec'])} s slow: by server seq the chat reads "
        f"\"{d['clocks']['byServerSeq'][0]}\" then \"{d['clocks']['byServerSeq'][1]}\"; by phone clocks the answer "
        f"would come first.",
        f"Disappearing ({d['disappearing']['timerSec']} s): devices sweep; undelivered copies expire on the server "
        f"and the next entry is relinked, so nothing waits behind a gap.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def _gateway_panel(c, x0, y0, x1, y1):
    g = _g("gateways")
    zone(c, x0, y0, x1, y1, "4. Gateways: fencing and the reconnect storm (2,001 devices of a dead gateway)", "amber",
         size=18)
    y = y0 + 48
    heads = ["refusal debt", "policy", "back", "refused", "peak / 100 ms", "p50", "p99"]
    xs = [x0 + 24, x0 + 190, x0 + 330, x0 + 430, x0 + 540, x0 + 680, x0 + 770]
    for x, h in zip(xs, heads):
        c.text(x, y, h, 15, bold=True, color=QUIET)
    for i, s in enumerate(g["storms"]):
        ry = y + 30 + i * 30
        bad = s["reconnected"] < s["dropped"]
        good = s["policy"] == "full-jitter"
        col = PAL["red"][0] if bad else (PAL["green"][0] if good else INK)
        cells = [f"{s['refusalDebtSec']} s", s["policy"], f"{s['reconnected']:,}", f"{s['rejectedHandshakes']:,}",
                 f"{s['peakAttemptsPer100ms']:,}", "never" if s["p50Sec"] is None else f"{s['p50Sec']:g} s",
                 "never" if s["p99Sec"] is None else f"{s['p99Sec']:g} s"]
        for x, v in zip(xs, cells):
            c.text(x, ry, v, 15, color=col, bold=good and x == xs[1])
    y = y + 30 + len(g["storms"]) * 30 + 8
    f = g["fencing"]
    _lines(c, x0 + 24, y, [
        "Fixed 1 s retries arrive together, burn the handshake budget on refusals and, when refused work piles "
        "up for a second, never recover. Full jitter spreads the herd and gets everyone back.",
        (f"A late disconnect from the dead gateway: with epochs the device stays routable "
         f"({_yes(f['withEpochs']['routableAfterLateDisconnect'])}); without, it looks offline "
         f"(routable: {_yes(f['withoutEpochs']['routableAfterLateDisconnect'])}).", INK, False),
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def algorithms() -> Canvas:
    c = Canvas(1020, "Messenger: the four mechanisms that make it work",
               "Every number is from the lesson's golden files (tests/regression/golden/), produced by the same "
               "code that serves the API. A teaching model, not audited crypto.")
    _e2ee_panel(c, 20, 125, 895, 560)
    _groups_panel(c, 905, 125, 1780, 560)
    _delivery_panel(c, 20, 575, 895, 940)
    _gateway_panel(c, 905, 575, 1780, 940)
    legend(c, [("green", "safe or chosen"), ("red", "leaks or costly"), ("amber", "arrival or gateway"),
               ("blue", "delivery state"), ("gray", "start"), ("purple", "encryption"),
               ("arrow", "next receipt")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _sim_panel(c, x0, y0, x1, y1):
    d = _g("load_test")
    w = d["workload"]
    zone(c, x0, y0, x1, y1, f"1. New Year's Eve on a virtual clock: {w['users']:,} users, {w['devices']:,} devices, "
                            f"{w['baselinePerSec']} then {w['spikePerSec']} messages/s at midnight", "amber", size=17)
    heads = ["configuration", "delivered", "online p50 / p95 / p99", "encryptions/msg", "upload", "refused handshakes",
             "reconnect p99", "delayed by crash (p99)"]
    xs = [x0 + 24, x0 + 410, x0 + 590, x0 + 800, x0 + 960, x0 + 1070, x0 + 1260, x0 + 1400]
    y = y0 + 48
    for x, h in zip(xs, heads):
        c.text(x, y, h, 15, bold=True, color=QUIET)
    for i, r in enumerate(d["results"]):
        ry = y + 34 + i * 40
        chosen = r["config"] in ("sender keys, healthy", "gateway crash, full-jitter reconnect")
        if chosen:
            c.rect(x0 + 12, ry - 6, x1 - 12, ry + 30, 8, PAL["green"][1], PAL["green"][0], 1.5)
        red = PAL["red"][0]
        cells = [
            (r["config"], INK),
            (f"{r['deliveries']:,}/{r['expected']:,}", INK),
            (f"{r['onlineP50Ms']:,} / {r['onlineP95Ms']:,} / {r['onlineP99Ms']:,} ms", red if r["onlineP99Ms"] > 1000 else INK),
            (f"{r['encryptionsPerMessage']:g}", red if r["encryptionsPerMessage"] > 5 else INK),
            (f"{r['uploadMB']:g} MB", red if r["uploadMB"] > 20 else INK),
            (f"{r['handshakesRejected']:,}", red if r["handshakesRejected"] > 10_000 else INK),
            ("-" if r["reconnectP99Sec"] is None else f"{r['reconnectP99Sec']:g} s", red if (r["reconnectP99Sec"] or 0) > 60 else INK),
            ("-" if not r["crashDelayed"] else f"{r['crashDelayed']:,}, {_sec(r['crashDelayedP99Ms'])}",
             red if r["crashDelayedP99Ms"] > 60_000 else INK),
        ]
        for x, (s, col) in zip(xs, cells):
            c.text(x, ry, s, 16, bold=chosen and x == xs[0], color=col)
    h = d["results"][0]
    _lines(c, x0 + 24, y + 34 + 4 * 40 + 6, [
        f"Every config: every copy delivered exactly once and in order (in the healthy run {h['duplicatesDropped']:,} "
        f"duplicates from lost acks dropped by devices, {h['dedupedSends']} resends after lost responses deduped). \"Online\" is the time from "
        f"send to the device for devices connected when the server accepted it; the all-device p99 "
        f"({_sec(h['p99Ms'])}) is phones that were switched off. Pairwise fan-out saturates the sender's uplink.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def _timeline_panel(c, x0, y0, x1, y1):
    by = _by_config()
    w = _g("load_test")["workload"]
    zone(c, x0, y0, x1, y1, f"2. {w['crash']['gateway']} dies at {w['crash']['atSec']} s: connected devices "
                            f"and inbox entries", "red", size=18)
    series = [("gateway crash, fixed 1 s reconnect", "red", "fixed 1 s"),
              ("gateway crash, full-jitter reconnect", "green", "full jitter"),
              ("sender keys, healthy", "gray", "no crash")]
    tmax = 200
    gx0, gx1 = x0 + 90, x1 - 30
    for k, (key, top, label, gy0, gy1) in enumerate([("connected", 2100, "connected devices", y0 + 70, y0 + 230),
                                                      ("inbox", 26_000, "inbox entries", y0 + 280, y0 + 420)]):
        c.text(x0 + 24, gy0 - 30, label, 15, bold=True, color=QUIET)
        lo = 1400 if key == "connected" else 0
        sx = lambda t: gx0 + (gx1 - gx0) * t / tmax  # noqa: E731
        sy = lambda v: gy1 - (gy1 - gy0) * (v - lo) / (top - lo)  # noqa: E731
        c.line([(gx0, gy1), (gx1, gy1)], LIGHT, 2)
        c.line([(gx0, gy0), (gx0, gy1)], LIGHT, 2)
        for v in ((1400, 2100) if key == "connected" else (0, 25_000)):
            c.text(x0 + 24, sy(v) - 8, f"{v:,}", 13, color=QUIET)
        for name, kind, _ in series:
            pts = [(sx(p["t"]), sy(p[key])) for p in by[name]["timeline"] if p["t"] <= tmax]
            c.line(pts, PAL[kind][0], 3, dash=kind == "gray")
        cx = sx(w["crash"]["atSec"])
        c.line([(cx, gy0), (cx, gy1)], PAL["red"][0], 1.5, dash=True)
        if k == 1:
            for t in (0, 50, 100, 150, 200):
                c.text_c(sx(t), gy1 + 16, f"{t} s", 13, color=QUIET)
    y = y0 + 460
    for i, (_, kind, label) in enumerate(series):
        chip(c, x0 + 24 + i * 160, y, label, kind, size=14, h=28)
    f, j = by[series[0][0]], by[series[1][0]]
    _lines(c, x0 + 24, y + 44, [
        f"Fixed: {f['handshakesRejected']:,} refused handshakes, reconnect p99 {f['reconnectP99Sec']:g} s, inbox peak "
        f"{f['maxInboxEntries']:,}. Jitter: {j['handshakesRejected']:,} refused, p99 {j['reconnectP99Sec']:g} s, "
        f"peak {j['maxInboxEntries']:,}. Nothing is lost either way: entries wait in the inbox.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def _capacity_panel(c, x0, y0, x1, y1):
    cap = _g("capacity")
    a, one = cap["assumptions"], cap["at"][0]
    zone(c, x0, y0, x1, y1, f"3. Capacity plan at {a['dailyActiveUsers'] / 1e6:,.0f} M daily users (assumed)", "blue",
         size=18)
    rows = [
        ("messages", f"{one['messagesPerDayB']:g} B/day, avg {one['avgPerSec']:,}/s, peak {one['peakPerSec']:,}/s, "
                     f"New Year {one['newYearPerSec']:,}/s"),
        ("inbox writes", f"{one['inboxWritesNewYearPerSec']:,}/s at New Year ({a['copiesPerMessage']} copies + receipts)"),
        ("connections", f"{one['connectionsM']:g} M ({a['connectedShare']:.0%} of devices) on {one['gateways']} gateways "
                        f"of {a['connectionsPerGateway'] / 1000:,.0f}k"),
        ("gateway memory", f"{one['gatewayMemoryTB']:g} TB at {a['bytesPerConnection'] / 1000:g} KB per connection"),
        ("zone loss", f"{one['zoneLossReconnectsM']:g} M reconnects, at least {one['zoneLossMinReconnectSec']} s at "
                      f"{a['handshakesPerSecPerGateway']:,} handshakes/s per gateway"),
        ("inbox storage", f"{one['inboxEntriesB'] * 1000:,.0f} M entries waiting, {one['inboxStorageTB']:g} TB with "
                          f"x{a['replication']} replication"),
        ("media", f"{one['mediaTBPerDay']:,} TB/day, {one['mediaStoredPB']:g} PB kept {a['mediaKeepDays']} days with "
                  f"x{a['replication']} replication"),
        ("shards", f"{one['sequencerShards']} sequencer, {one['inboxShards']} inbox (powers of two)"),
    ]
    y = y0 + 50
    for label, val in rows:
        c.text(x0 + 24, y, label, 15, bold=True)
        y = _lines(c, x0 + 190, y, [val], size=15, step=22, color=INK, width=x1 - x0 - 220) + 6
    y += 14
    c.text(x0 + 24, y, "Assumptions (change them in src/capacity.js)", 15, bold=True, color=QUIET)
    _lines(c, x0 + 24, y + 30, [
        f"{a['devicesPerUser']} devices per user, {a['messagesPerUserPerDay']} messages per user per day, "
        f"{a['copiesPerMessage']} device copies per message, {a['receiptsPerCopy']} receipts per copy.",
        f"Daily peak x{a['dailyPeakFactor']} of the average, New Year x{a['newYearFactor']} of the daily peak; "
        f"{a['envelopeBytes']} B per envelope.",
        f"{a['offlineCopyShare']:.0%} of copies wait for an offline device, about {a['offlineWaitHours']} h on average.",
        f"{a['mediaShare']:.0%} of messages carry a {a['mediaBytes'] / 1000:g} KB encrypted photo.",
        f"A sequencer shard takes {a['sequencerSendsPerShard']:,} sends/s, an inbox shard "
        f"{a['inboxWritesPerShard']:,} writes/s; gateways sized x{a['gatewayHeadroom']} over the peak.",
        "The bottleneck is inbox writes and connections, not message bytes: one message becomes "
        f"{a['copiesPerMessage']} encrypted copies and almost as many receipts.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def _growth_panel(c, x0, y0, x1, y1):
    cap = _g("capacity")
    zone(c, x0, y0, x1, y1, "4. What changes at 10x and 100x", "purple", size=18)
    rows = [("daily users", "dailyActiveUsers", lambda v: f"{v / 1e6:,.0f} M"),
            ("New Year msg/s", "newYearPerSec", lambda v: f"{v:,}"),
            ("connections", "connectionsM", lambda v: f"{v:,g} M"),
            ("gateways", "gateways", lambda v: f"{v:,}"),
            ("inbox storage", "inboxStorageTB", lambda v: f"{v:g} TB"),
            ("media kept", "mediaStoredPB", lambda v: f"{v:g} PB"),
            ("inbox shards", "inboxShards", lambda v: f"{v:,}")]
    xs = [x0 + 24, x0 + 200, x0 + 330, x0 + 470]
    y = y0 + 48
    for x, s in zip(xs, ["", "1x", "10x", "100x"]):
        c.text(x, y, s, 15, bold=True, color=QUIET)
    for i, (label, key, fmt) in enumerate(rows):
        ry = y + 28 + i * 26
        c.text(xs[0], ry, label, 15, bold=True)
        for x, at in zip(xs[1:], cap["at"]):
            c.text(x, ry, fmt(at[key]), 15, color=INK)
    _lines(c, x0 + 680, y0 + 48, [
        ("10x: ", INK, True),
        "regional gateway pools and inbox clusters; the connection registry becomes its own sharded service; "
        "media moves to a CDN with per-region buckets.",
        ("100x (the largest messengers' order): ", INK, True),
        "cells of users with their own gateways, inboxes and sequencers; cross-cell sends through a "
        "router; per-device fan-out and big groups need limits.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 720)


def _key(c: Canvas, items):
    """The legend, with a plain end on its dashed lines: here a dash marks a value or a moment, it is no arrow."""
    n = len(c.ops)
    legend(c, items)
    heads = [op for op in c.ops[n:] if op[0] == "poly"]
    for op, kind in zip(heads, [k for k, _ in items if k.startswith(("arrow", "dash"))]):
        if kind.startswith("dash"):
            c.ops.remove(op)


def scaling() -> Canvas:
    c = Canvas(1400, "Messenger at scale: New Year's Eve, a gateway crash, capacity and growth",
               "Simulated with a virtual clock (deterministic, machine-independent); the capacity numbers are "
               "arithmetic on stated assumptions.")
    _sim_panel(c, 20, 125, 1780, 440)
    _timeline_panel(c, 20, 455, 895, 1015)
    _capacity_panel(c, 905, 455, 1780, 1015)
    _growth_panel(c, 20, 1030, 1780, 1310)
    _key(c, [("green", "chosen design"), ("red", "slow, costly or crashed"), ("amber", "simulation"),
             ("blue", "plan"), ("purple", "growth"), ("dash-gray", "no crash"), ("dash-red", "the crash")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

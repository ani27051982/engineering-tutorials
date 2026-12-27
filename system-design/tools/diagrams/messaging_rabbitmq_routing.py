"""Diagrams of system-design/messaging/rabbitmq-routing (Python 3.12).

architecture: publishers, the five exchange types of example 1 with their bindings and the
              alternate exchange, the queues with their depths, consumers with prefetch,
              inside one node: queue process, message store, dead-letter path, memory
              alarm and /metrics; below, as a separate model, a quorum queue on three nodes.
algorithms:   (1) the topic trie against one regex per binding; (2) the life of a message
              in a queue (ack, requeue, dead-letter, retry loop with x-death, head-only
              TTL); (3) a quorum queue against classic mirroring under one failure
              sequence; (4) ordering: competing consumers, consistent hashing, rebalance.
scaling:      the virtual-clock load test: (1) prefetch 1, 10, 50 and unlimited;
              (2) crash and replication; (3) partitioning and per-key order;
              (4) back-pressure with a burst three times the consumer capacity.

The results drawn are read from messaging/rabbitmq-routing/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import INK, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "messaging/rabbitmq-routing"

LIGHT = (203, 208, 216)


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _bar(c, x, y, w, h, kind, label=None, size=14):
    """A horizontal bar with an optional value label to its right; returns the label's right edge."""
    w = max(w, 3)
    c.rect(x, y, x + w, y + h, 5, PAL[kind][1], PAL[kind][0], 1.6)
    if label is None:
        return x + w
    return c.text(x + w + 8, y + (h - 17) / 2, label, size, bold=True, color=PAL[kind][0])[2]


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
EXCHANGES = {
    # name: (type, centre y)
    "events": ("topic, has an alternate exchange", 280),
    "events.unrouted": ("fanout, the alternate exchange (AE)", 396),
    "payments": ("direct", 480),
    '"" (default)': ("direct, by queue name", 562),
    "broadcast": ("fanout", 658),
    "documents": ("headers", 774),
}
# (exchange, binding label, queue, centre y)
BINDINGS = [
    ("events", "orders.eu.*", "eu-orders", 236),
    ("events", "orders.#", "all-orders", 280),
    ("events", "#.failed", "failures", 324),
    ("events.unrouted", "(all)", "unrouted", 396),
    ("payments", "card", "card-payments", 458),
    ("payments", "wire", "wire-payments", 502),
    ("broadcast", "(all)", "audit", 614),
    ("broadcast", "(all)", "search-index", 658),
    ("broadcast", "(all)", "cache-invalidate", 702),
    ("documents", "all: pdf, eu", "pdf-eu", 752),
    ("documents", "any: high, gold", "urgent", 796),
]


def architecture() -> Canvas:
    rt = golden(PATTERN, "routing.json")
    depths = rt["queue_depths"]
    blue, red, teal, green, purple = (PAL[k][0] for k in ("blue", "red", "teal", "green", "purple"))
    c = Canvas(1812, "RabbitMQ-style routing: exchanges, bindings, queues, consumers",
               "messaging/rabbitmq-routing/ (Python 3.12, standard library). Example 1's topology; queue depths after "
               f"its {len(rt['publishes'])} publishes (routing.json).")
    zone(c, 20, 126, 1780, 850, "Routing: the publisher names an exchange and a routing key, bindings decide the "
                                "queues", "blue")
    zone(c, 20, 916, 1780, 1334, "Inside one node", "green")

    # the publisher, as tall as the exchange column so that every publish is a straight line
    c.rect(40, 218, 330, 808, 14, PAL["teal"][1], teal, 2.5)
    c.text_c(185, 262, "Publisher", 22, bold=True)
    for i, s in enumerate(["channel in confirm mode", "basic.publish(exchange,", "routing key, body, props)",
                           "mandatory flag"]):
        c.text_c(185, 300 + i * 28, s, 17)
    _lines(c, 58, 520, [
        ("basic.return: mandatory", red, True),
        ("and unroutable (no queue,", red, True),
        ("no AE)", red, True),
        f"{rt['returned']} returned to the publisher,",
        f"{rt['dropped']} dropped silently (no flag),",
        f"{rt['via_alternate']} saved by the AE",
    ], size=16, step=25, width=262)

    ex = {}
    for name, (kind_text, cy) in EXCHANGES.items():
        ex[name] = box(c, 450, cy - 33, 770, cy + 33, name, [kind_text], "blue", title_size=19, line_size=16)
        if name != "events.unrouted":
            c.arrow([(330, cy - 8), (450, cy - 8)])
    for name in ("payments", "documents"):
        y = ex[name].cy + 16
        c.arrow([(450, y), (330, y)], color=red, dash=True)
        c.text_c(390, y + 15, "return", 16, color=red)
    c.arrow([(610, ex["events"].y1), (610, ex["events.unrouted"].y0)], dash=True)
    c.text(624, 328, "no binding matched", 16, color=QUIET)

    # queues in one frame: push, ack and the detail below hold for each of them
    qx0, qx1 = 1010, 1250
    zone(c, 990, 172, 1270, 832, "Queues and depth", "green", size=18)
    for name, label, q, y in BINDINGS:
        c.rect(qx0, y - 18, qx1, y + 18, 10, PAL["green"][1], green, 2)
        c.text(qx0 + 12, y - 10, q, 16)
        c.text(qx1 - 12, y - 10, str(depths[q]), 16, bold=True, anchor="r", color=green)
        b = ex[name]
        c.arrow([(b.x1, b.cy), (qx0, y)] if y == b.cy else [(b.x1, b.cy), (794, b.cy), (794, y), (qx0, y)],
                color=blue, sw=2.5)
    for name, label, q, y in BINDINGS:
        c.text_c(882, y, label, 16, mono=True, bg=WHITE)
    d = ex['"" (default)']
    c.arrow([(d.x1, d.cy), (1130, d.cy), (1130, 596)], color=blue, sw=2.5)
    c.text_c(882, d.cy, "key: audit", 16, mono=True, bg=WHITE)

    con = box(c, 1400, 200, 1760, 420, "Consumers", ["basic.consume, basic.qos(prefetch)",
                                                     "or basic.get (pull; the only way", "over the HTTP API)",
                                                     "ack, nack, reject", "redelivered flag"], "teal",
              line_size=17)
    c.arrow([(1270, 270), (con.x0, 270)])
    c.text_c(1335, 252, "push", 17, color=QUIET)
    c.arrow([(con.x0, 350), (1270, 350)], color=teal)
    c.text_c(1335, 370, "ack", 17, color=teal)
    _lines(c, 1300, 470, [
        ("A message is copied once per matching queue;", INK, True),
        ("a queue holds it once even if two bindings", INK, True),
        ("match.", INK, True),
        "Topic keys are dot-separated words: * is one word,",
        "# is zero or more. Headers bindings match on",
        "message headers (x-match all or any).",
        "The default exchange routes by queue name: a",
        "message with the key audit goes to audit.",
    ], size=17, step=27, width=462)

    # one node: the queue in the middle, what it uses around it
    qp = box(c, 940, 966, 1300, 1310, "Queue (each one above)", [
        "ready: FIFO per priority level", "unacked: per channel, by tag", "TTL expires at the head only",
        "x-max-length: drop-head or", "reject-publish"], "green", line_size=17)
    st = box(c, 450, 966, 790, 1146, "Message store", [
        "persistent copies, durable queues", "fsync in batches of 20 to 40 ms", "(make run: every write at once)",
        "confirm sent after the fsync", "crash: the batch is lost"], "amber", line_size=17)
    met = box(c, 450, 1210, 790, 1310, "GET /metrics", ["ready, unacked, publish and", "deliver rate, confirms, alarm"],
              "gray", line_size=17)
    al = box(c, 40, 1040, 330, 1310, "Memory alarm", ["bytes held >= watermark:", "block every publisher",
                                                      "(HTTP 503 + Retry-After)", "until consumers drain"],
             "amber", line_size=17)
    dl = box(c, 1430, 966, 1760, 1146, "Dead-letter exchange", [
        "reasons: rejected, expired,", "maxlen, delivery_limit", "x-death: count per (queue,",
        "reason), then republished"], "red", line_size=17)
    c.arrow([(1060, 832), (1060, qp.y0)], color=purple, dash=True)
    c.text(1048, 872, "inside each queue", 17, color=purple, anchor="r")
    c.arrow([(qp.x0, 1020), (st.x1, 1020)])
    c.text_c(865, 1002, "persist", 17, color=QUIET)
    c.arrow([(st.x1, 1090), (qp.x0, 1090)])
    c.text_c(865, 1110, "recover", 17, color=QUIET)
    c.arrow([(st.x0, 1000), (290, 1000), (290, 808)], color=teal)
    c.text(304, 872, "confirm, after the fsync", 17, color=teal)
    c.arrow([(230, al.y0), (230, 808)], color=red, dash=True)
    c.text(218, 872, "publish refused", 17, color=red, anchor="r")
    c.arrow([(qp.x0, 1178), (al.x1, 1178)], "bytes held (ready and unacked)", at=(620, 1178), color=green, dash=True,
            label_size=17, label_color=green)
    c.arrow([(qp.x0, 1260), (met.x1, 1260)], color=green, dash=True)
    c.text_c(865, 1242, "counts", 17, color=green)
    c.arrow([(qp.x1, 1050), (dl.x0, 1050)])
    c.text_c(1365, 1032, "dead-letter", 17, color=QUIET)
    c.arrow([(1600, dl.y0), (1600, 883), (1190, 883), (1190, 832)])
    c.text(1612, 872, "republish", 17, color=QUIET)

    # the replicated queue is a model of its own: no broker code calls it
    zone(c, 20, 1392, 1780, 1572, "A separate model (replication.py; example 4, simulation): "
                                  "a quorum queue on 3 nodes", "purple")
    lead = box(c, 940, 1442, 1300, 1552, "Leader (node A)", ["appends publish and ack to its log,",
                                                            "confirms once 2 of 3 have it"], "purple", line_size=17)
    fb = box(c, 450, 1442, 790, 1552, "Follower (node B)", ["copies the log, may lead only if",
                                                            "its log is up to date"], "purple", line_size=17)
    fc = box(c, 1430, 1442, 1760, 1552, "Follower (node C)", ["same log; with 2 nodes down", "nothing is confirmed"],
             "purple", line_size=17)
    c.arrow([(1120, qp.y1), (1120, lead.y0)], color=purple, dash=True)
    c.text(1134, 1354, "the same queue, replicated", 17, color=purple)
    c.arrow([(lead.x0, 1497), (fb.x1, 1497)], color=purple)
    c.text_c(865, 1479, "log", 17, color=purple)
    c.arrow([(lead.x1, 1497), (fc.x0, 1497)], color=purple)
    c.text_c(1365, 1479, "log", 17, color=purple)
    _lines(c, 40, 1444, ["In the broker above, x-queue-type", "quorum is a durable queue on one", "node that writes every message:",
                         "no replicas, no election."], size=17, step=26, width=390)

    _lines(c, 40, 1588, [
        "Delivery guarantees come from three separate switches, and only all three together survive a crash: "
        "a durable queue, a persistent message (delivery mode 2) and publisher confirms. Consumers get "
        "at-least-once delivery with manual acks, so they must be idempotent: a crash redelivers what was "
        "delivered but not acked.",
        "Kafka keeps a replayable log and partitions it by key; this broker routes each message to queues by "
        "rules and deletes it once acked. Choose by whether consumers need to re-read history.",
    ], size=16, step=24, width=1715)
    legend(c, [("teal", "publisher, consumer"), ("blue", "exchange"), ("green", "queue"), ("amber", "disk, memory"),
               ("red", "dead-letter exchange"), ("purple", "replicated queue"), ("gray", "metrics"),
               ("arrow", "message flow"), ("arrow-blue", "binding: one copy per queue"), ("dash", "no binding matched"),
               ("arrow-teal", "ack or confirm"), ("dash-red", "returned or refused"),
               ("dash-green", "queue state read"), ("dash-purple", "detail"),
               ("arrow-purple", "log copied to a follower")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
# (level, row, word, terminal binding or None, parent index)
TRIE = [
    (0, 2, "root", None, None),
    (1, 0, "orders", None, 0),
    (1, 3, "#", "#", 0),
    (1, 4, "*", None, 0),
    (2, 0, "*", None, 1),
    (2, 1, "#", "orders.#", 1),
    (2, 2, "eu", None, 1),
    (2, 3, "failed", "#.failed", 2),
    (2, 4, "eu", None, 3),
    (3, 0, "created", "orders.*.created", 4),
    (3, 2, "*", None, 6),
    (3, 4, "#", "*.eu.#", 8),
    (4, 2, "paid", "orders.eu.*.paid", 10),
]


def _trie(c, tm):
    zone(c, 20, 130, 880, 790, "1. Topic matching: one trie of binding words (topic_matching.json)", "blue")
    xs = [44, 150, 280, 410, 550]
    ys = [180, 222, 264, 306, 348]
    boxes = []
    for level, row, word, term, parent in TRIE:
        kind = "green" if term else "blue"
        b = chip(c, xs[level], ys[row], word, kind, size=15, h=30, pad=10, mono=True)
        boxes.append(b)
        if parent is not None:
            p = boxes[parent]
            c.line([(p.x1, p.cy), (b.x0, b.cy)], LIGHT, 2)
    terms = {}
    for (level, row, word, term, parent), b in zip(TRIE, boxes):
        if term:
            terms.setdefault(row, []).append(term)
    for row, names in terms.items():
        c.text(660, ys[row] + 6, "  and  ".join(names), 14, mono=True, color=PAL["green"][0])
    _lines(c, 44, 386, ["A key walks the trie word by word; # may take zero or more words, so the walk "
                        "branches, and (node, position) pairs are memoised."], size=14, step=18, width=820)
    cols = [(44, "routing key"), (300, "bindings matched"), (640, "trie visits"), (760, "regex tests")]
    for x, h in cols:
        c.text(x, 430, h, 15, bold=True, color=PAL["blue"][0])
    for i, smp in enumerate(tm["samples"]):
        y = 456 + i * 26
        c.text(44, y, smp["routing_key"] or '"" (empty)', 14, mono=True)
        c.text(300, y, ", ".join(smp["matches"]), 13, mono=True, color=QUIET)
        c.text(700, y, str(smp["trie_visits"]), 14, bold=True, anchor="r", color=PAL["green"][0])
        c.text(830, y, str(smp["regex_evaluations"]), 14, anchor="r")
    c.text(44, 640, "More bindings (realistic event-bus keys, 200 messages each):", 15, bold=True)
    peak = max(r["regex_evaluations_per_message"] for r in tm["scaling"])
    for i, r in enumerate(tm["scaling"]):
        y = 668 + i * 30
        c.text(44, y + 3, f"{r['bindings']:,} bindings", 14, bold=True)
        w = 330 * math.log10(r["regex_evaluations_per_message"]) / math.log10(peak)
        _bar(c, 200, y, w, 24, "red", f"{r['regex_evaluations_per_message']:,} regex", size=13)
        tw = 330 * math.log10(max(r["trie_visits_per_message_mean"], 1)) / math.log10(peak)
        c.rect(200, y + 8, 200 + tw, y + 16, 3, PAL["green"][0])
        c.text(640, y + 3, f"{r['trie_visits_per_message_mean']:g} visits", 13, color=PAL["green"][0], bold=True)
        c.text(830, y + 3, f"{r['work_ratio']:g}x", 13, bold=True, anchor="r")
    rc = tm["random_check"]
    c.text(44, 762, f"Bars on a log scale. Random check: {rc['bindings']} bindings x {rc['keys']:,} keys, "
                        f"{rc['mismatches']} disagreements with the regex matcher.", 13, color=QUIET)


def _lifecycle(c, qs):
    zone(c, 900, 130, 1780, 790, "2. A message in a queue: ack, requeue, dead-letter (queue_semantics.json)", "green")
    pub = chip(c, 920, 190, "publish", "gray", size=15, h=32)
    rdy = chip(c, 1070, 190, "ready", "green", size=15, h=32, bold=True)
    una = chip(c, 1260, 190, "unacked", "teal", size=15, h=32, bold=True)
    gone = chip(c, 1480, 190, "acked: removed", "gray", size=15, h=32)
    c.arrow([(pub.x1, 206), (rdy.x0, 206)])
    c.arrow([(rdy.x1, 206), (una.x0, 206)], "deliver", at=((rdy.x1 + una.x0) / 2, 184), label_size=13)
    c.arrow([(una.x1, 206), (gone.x0, 206)], "ack", at=((una.x1 + gone.x0) / 2, 184), label_size=13)
    c.arrow([(una.x0 + 20, una.y1), (una.x0 + 20, 258), (rdy.cx, 258), (rdy.cx, rdy.y1)])
    c.text(1100, 264, "nack or reject with requeue, or channel closed:", 13, color=QUIET)
    c.text(1100, 282, "back at its original place, redelivered = true", 13, color=QUIET)
    dlx = box(c, 1272, 320, 1520, 380, "dead-letter exchange", ["+ x-death entry"], "red", title_size=15,
              line_size=13)
    c.arrow([(una.x1 - 20, una.y1), (una.x1 - 20, 244), (1560, 244), (1560, dlx.cy), (dlx.x1, dlx.cy)])
    c.text(1570, 300, "reject(requeue=false),", 13, color=PAL["red"][0])
    c.text(1570, 318, "delivery limit passed", 13, color=PAL["red"][0])
    c.arrow([(rdy.cx - 20, rdy.y1), (rdy.cx - 20, dlx.cy), (dlx.x0, dlx.cy)])
    c.text(1100, 304, "TTL expired at the head,", 13, color=PAL["red"][0])
    c.text(1100, 322, "x-max-length drop-head", 13, color=PAL["red"][0])

    rl = qs["retry_loop"]
    c.text(920, 406, "Retry loop: work -(reject)-> work.retry (TTL 1 s) -(expired)-> work, park after 3 retries",
           14, bold=True)
    for x, h in ((920, "arrives"), (1010, "consumer"), (1200, "x-death on arrival: work, rejected"),
                 (1500, "work.retry, expired")):
        c.text(x, 436, h, 14, bold=True, color=PAL["green"][0])
    for i, hop in enumerate(rl["hops"]):
        y = 462 + i * 26
        counts = {(d["queue"], d["reason"]): d["count"] for d in hop["x_death"]}
        c.text(920, y, f"{hop['at_ms'] / 1000:g} s", 14)
        c.text(1010, y, hop["action"], 14, bold=hop["action"] == "park",
               color=PAL["red"][0] if hop["action"] == "park" else INK)
        c.text(1200, y, f"count {counts.get(('work', 'rejected'), 0)}", 14)
        c.text(1500, y, f"count {counts.get(('work.retry', 'expired'), 0)}", 14)
    ttl, mx, poison = qs["ttl"], qs["max_length"], qs["poison_message"]
    lim = poison["x-delivery-limit 3"]
    _lines(c, 920, 580, [
        (f"TTL expires at the head only: a message with a 1 s TTL behind one with a 10 s TTL expired "
         f"{ttl['short_ttl_waited_past_expiry_ms']} ms late, when the head was consumed.", QUIET, False),
        (f"x-max-length 3, five publishes: drop-head kept {', '.join(mx['drop-head']['kept'])} and dead-lettered "
         f"{', '.join(mx['drop-head']['dead_lettered'])}; reject-publish kept {', '.join(mx['reject-publish']['kept'])}"
         f" and nacked the rest.", QUIET, False),
        (f"Poison message: {poison['no limit']['deliveries']} deliveries and counting without a limit; "
         f"x-delivery-limit 3 stops it after {lim['deliveries']} ({lim['dead_lettered_reason']}).", PAL["red"][0],
         True),
        ("x-max-priority 9, priorities " + ", ".join("none" if m["priority"] is None else str(m["priority"])
                                                      for m in qs["priority"]["sent"])
         + f" (a to f) come out {', '.join(qs['priority']['delivered'])}: 200 is capped at 9.", QUIET, False),
    ], size=14, step=20, width=840)


def _replication(c, du):
    rep = du["replicated"]
    names = [("quorum", "quorum"), ("mirrored, promote when-synced", "mirrored, when-synced"),
             ("mirrored, promote always", "mirrored, always")]
    zone(c, 20, 810, 880, 1370, "3. Same failures, three replicated queues (durability.json)", "purple")
    xs = [440, 580, 730]
    for x, (_, short) in zip(xs, names):
        for k, part in enumerate(short.split(", ")):
            c.text_c(x, 858 + k * 18, part, 14, bold=True, color=PAL["purple"][0])
    c.text(44, 858, "event (3 nodes A, B, C; A leads)", 14, bold=True, color=PAL["purple"][0])
    events = [e["event"] for e in rep["quorum"]["timeline"]]
    for i, ev in enumerate(events):
        y = 900 + i * 38
        c.text(44, y + 6, ev, 14)
        for x, (key, _) in zip(xs, names):
            t = rep[key]["timeline"][i]
            up = t.get("available", True)
            leader = t["leader"] or "none"
            chip_ = f"leader {leader}" if up else "unavailable"
            w = 120
            kind = "green" if up else "amber"
            c.rect(x - w / 2, y, x + w / 2, y + 28, 8, PAL[kind][1], PAL[kind][0], 1.6)
            c.text_c(x, y + 14, chip_, 13, color=INK)
    y = 1100
    for label, field, fmt in (("confirmed", "confirmed", "{:,}"), ("confirmed then lost", "lost", "{:,}"),
                              ("unavailable", "unavailable_ms", "{:,.0f} ms")):
        c.text(44, y + 4, label, 14, bold=True)
        for x, (key, _) in zip(xs, names):
            v = rep[key][field]
            bad = field == "lost" and v > 0
            c.text_c(x, y + 12, fmt.format(v), 15, bold=True, color=PAL["red"][0] if bad else INK)
        y += 32
    always = rep["mirrored, promote always"]
    vr = du["vote_rule"]
    _lines(c, 44, 1206, [
        (f"Promote always: C rejoined empty and unsynchronised, was promoted, and "
         f"{always['lost_confirmed'][0]} to {always['lost_confirmed'][-1]} were gone although every one was "
         "confirmed.", PAL["red"][0], True),
        ("Quorum: a confirm means a majority has it on disk; with a majority down the queue waits rather than "
         "lose anything.", QUIET, False),
        (f"Vote rule: only a node with the most up-to-date log may lead (leader {vr['up_to_date']['new_leader']}, "
         f"{vr['up_to_date']['lost_confirmed']} lost); \"first live node\" elected {vr['any']['new_leader']} and lost "
         f"{vr['any']['lost_confirmed']} confirmed messages.", QUIET, False),
    ], size=14, step=21, width=820)


def _ordering(c, od):
    zone(c, 900, 810, 1780, 1370, "4. Ordering: requeues, competing consumers, keys (ordering.json)", "amber")
    c.text(920, 852, "completed order of m01 to m10 (amber: after a later message)", 14, bold=True,
           color=PAL["amber"][0])
    for i, (name, r) in enumerate(od["competing_consumers"].items()):
        y = 882 + i * 44
        c.text(920, y + 6, name.replace(", m03 fails once", ", m03 fails"), 13)
        best = 0
        x = 1290
        for m in r["completed"]:
            n = int(m[1:])
            late = n < best
            best = max(best, n)
            b = chip(c, x, y, str(n), "amber" if late else "green", size=13, h=28, pad=7)
            x = b.x1 + 4
        c.text(1770, y + 6, f"{r['inversions']}", 14, bold=True, anchor="r",
               color=PAL["red"][0] if r["inversions"] else PAL["green"][0])
    add = od["add_a_queue"]
    y = 1074
    c.text(920, y, f"A 5th queue for {add['keys']:,} keys: keys that change queue", 14, bold=True)
    for j, (label, share, kind) in enumerate((("consistent hash", add["share_consistent_hash"], "green"),
                                             ("hash mod n", add["share_modulo"], "red"))):
        yy = y + 28 + j * 32
        c.text(920, yy + 4, label, 14)
        _bar(c, 1080, yy, 560 * share, 24, kind, f"{share:.1%}", size=13)
    rb = od["rebalance"]
    y = 1176
    c.text(920, y, f"Moving key {rb['switch at once']['key']} from {rb['switch at once']['from']} to "
                   f"{rb['switch at once']['to']} with 3 messages still queued:", 14, bold=True)
    for j, (label, r) in enumerate((("switch at once", rb["switch at once"]), ("drain first", rb["drain first"]))):
        yy = y + 28 + j * 38
        c.text(920, yy + 6, label, 14)
        x = 1080
        best = 0
        for m in r["processed"]:
            n = int(m[1:])
            late = n < best
            best = max(best, n)
            b = chip(c, x, yy, m, "amber" if late else "green", size=13, h=28, pad=7)
            x = b.x1 + 4
        c.text(x + 12, yy + 6, f"{r['inversions']} inverted pairs", 14, bold=True,
               color=PAL["red"][0] if r["inversions"] else PAL["green"][0])
    c.text(920, 1290, "Order holds per queue with one consumer and prefetch 1. A consistent-hash exchange gives", 14,
           color=QUIET)
    c.text(920, 1310, "each key one queue; when the ring changes, pause the moved keys until the old queue", 14,
           color=QUIET)
    c.text(920, 1330, "drains, or accept a short reorder. Single active consumer: c1 then c2, never both.", 14,
           color=QUIET)


def algorithms() -> Canvas:
    c = Canvas(1484, "RabbitMQ-style routing: matching, message life, replication, ordering",
               "Every row is a worked example from messaging/rabbitmq-routing/tests/regression/golden/ (make golden).")
    _trie(c, golden(PATTERN, "topic_matching.json"))
    _lifecycle(c, golden(PATTERN, "queue_semantics.json"))
    _replication(c, golden(PATTERN, "durability.json"))
    _ordering(c, golden(PATTERN, "ordering.json"))
    legend(c, [("blue", "trie node, thin line to the next word"), ("green", "binding end, in order, kept"), ("teal", "unacked"),
               ("amber", "late or unavailable"), ("red", "lost, dead-lettered or slow path"),
               ("purple", "replication"), ("gray", "outside the queue"), ("arrow", "a message moves")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _log_x(x0, width, lo, hi):
    """A function from a value to an x on a log axis from ``lo`` to ``hi``."""
    a, b = math.log10(lo), math.log10(hi)

    def px(v):
        return x0 + (math.log10(min(max(v, lo), hi)) - a) / (b - a) * width

    return px


def _latency_dots(c, px, y, lat):
    c.line([(px(1), y), (px(100_000), y)], LIGHT, 2)
    for v, kind in zip((lat["p50"], lat["p95"], lat["p99"]), ("green", "amber", "red")):
        c.circle(px(v), y, 6, PAL[kind][0])


def _axis(c, px, y, marks):
    for v, label in marks:
        c.text_c(px(v), y, label, 12, color=QUIET)


MARKS = ((1, "1 ms"), (100, "100 ms"), (10_000, "10 s"))


def _prefetch(c, sim):
    w = sim["workloads"]["prefetch"]
    zone(c, 20, 130, 880, 590, f"1. Prefetch: {w['rate_per_s']:,} msg/s, four consumers, one 10x slower "
                               f"({w['duration_s']} s)", "teal")
    cols = [(40, "prefetch"), (150, "done per second"), (470, "slow share"), (575, "held"),
            (640, "latency p50, p95, p99 (log)")]
    for x, h in cols:
        c.text(x, 174, h, 14, bold=True, color=PAL["teal"][0])
    px = _log_x(650, 210, 1, 100_000)
    for i, r in enumerate(sim["prefetch"]):
        y = 210 + i * 60
        c.text(40, y + 4, str(r["prefetch"]), 15, bold=True)
        ok = r["done_per_s_during_run"] >= 0.95 * w["rate_per_s"]
        _bar(c, 150, y, 200 * r["done_per_s_during_run"] / w["rate_per_s"], 24, "green" if ok else "amber",
             f"{r['done_per_s_during_run']:,.0f}", size=13)
        fair = r["slow_consumer_share"] < 0.1
        c.text(470, y + 4, f"{r['slow_consumer_share']:.1%}", 14, bold=not fair,
               color=INK if fair else PAL["red"][0])
        c.text(575, y + 4, f"{r['max_held_by_one_consumer']:,}", 14)
        _latency_dots(c, px, y + 12, r["latency_ms"])
        c.text(650, y + 28, f"p99 {r['latency_ms']['p99']:,.0f} ms", 12, color=QUIET)
    _axis(c, px, 456, MARKS)
    one, ten, unl = sim["prefetch"][0], sim["prefetch"][1], sim["prefetch"][3]
    _lines(c, 40, 486, [
        (f"Prefetch 1: every message waits a round trip between acks, so throughput drops to "
         f"{one['done_per_s_during_run']:,.0f}/s and the queue grows.", QUIET, False),
        (f"Unlimited: the slow consumer is pushed {unl['slow_consumer_share']:.0%} of the messages and sits on "
         f"{unl['max_held_by_one_consumer']:,} of them; p99 {unl['latency_ms']['p99'] / 1000:,.0f} s.",
         PAL["red"][0], True),
        (f"Prefetch 10 keeps every consumer busy and the p99 at {ten['latency_ms']['p99']:,.0f} ms. Start near "
         "round trip / processing time, then measure.", QUIET, False),
    ], size=14, step=20, width=820)


def _durability(c, sim):
    w = sim["workloads"]["crash"]
    zone(c, 900, 130, 1780, 590, f"2. Durability: {w['rate_per_s']:,} msg/s, broker crash at "
                                 f"{w['crash_at_ms'] / 1000:g} s, back at {w['restart_at_ms'] / 1000:g} s", "amber")
    for x, h in ((920, "single node"), (1310, "lost"), (1400, "dupes"), (1500, "confirm p99")):
        c.text(x, 174, h, 14, bold=True, color=PAL["amber"][0])
    short = {"transient queue and messages, no confirms": "transient, no confirms",
             "durable + persistent, no confirms": "durable + persistent",
             "durable + persistent + confirms": "durable + persistent + confirms"}
    for i, r in enumerate(sim["crash"]):
        y = 204 + i * 34
        c.text(920, y, short[r["name"]], 14, bold=True)
        c.text(1310, y, f"{r['lost']:,}", 14, bold=True, color=PAL["red"][0] if r["lost"] else PAL["green"][0])
        c.text(1400, y, f"{r['duplicates']:,}", 14, color=PAL["amber"][0] if r["duplicates"] else INK)
        cp = r["confirm_p99_ms"]
        c.text(1500, y, "no confirms" if cp is None else f"{cp:,.0f} ms", 14, color=QUIET)
    rw = sim["workloads"]["replicated"]
    c.text(920, 318, f"Three nodes, {rw['rate_per_s']:,} msg/s: C down and back, then B and the leader A crash",
           14, bold=True)
    for x, h in ((920, "replicated queue"), (1310, "lost"), (1400, "waited"), (1500, "safe copies")):
        c.text(x, 348, h, 14, bold=True, color=PAL["amber"][0])
    short = {"quorum queue (3 nodes, Raft-like)": "quorum (Raft-like)",
             "mirrored, promote when-synced": "mirrored, when-synced",
             "mirrored, promote always": "mirrored, promote always"}
    for i, r in enumerate(sim["replicated"]):
        y = 378 + i * 34
        c.text(920, y, short[r["name"]], 14, bold=True)
        lost = r["lost_confirmed"]
        c.text(1310, y, f"{lost:,}", 14, bold=True, color=PAL["red"][0] if lost else PAL["green"][0])
        c.text(1400, y, f"{r['unavailable_s']:g} s", 14)
        c.text(1500, y, str(r["safe_copies_before_leader_crash"]), 14)
    no_conf, conf = sim["crash"][1], sim["crash"][2]
    _lines(c, 920, 486, [
        (f"Without confirms the publisher cannot tell which {no_conf['lost']} messages to resend. With them it "
         f"resends what was not confirmed: 0 lost, at {conf['confirm_p99_ms']:,.0f} ms p99 confirm latency "
         "(the crash).", QUIET, False),
        (f"Both durable rows redeliver {conf['duplicates']} messages twice. Consumers must be idempotent.", PAL["amber"][0],
         True),
        ("Safe copies: nodes holding every confirmed message just before the leader died.", QUIET, False),
    ], size=14, step=20, width=840)


def _partitioning(c, sim):
    w = sim["workloads"]["partitioning"]
    zone(c, 20, 610, 880, 1170, f"3. Partitioning: {w['rate_per_s']:,} msg/s over {w['keys']:,} keys (Zipf "
                                f"{w['zipf_s']:g}), {w['failure_prob']:.0%} fail once", "purple")
    for x, h in ((40, "setup"), (390, "out of order"), (520, "busiest consumer"), (760, "p99")):
        c.text(x, 654, h, 14, bold=True, color=PAL["purple"][0])
    for i, r in enumerate(sim["partitioning"]):
        y = 686 + i * 40
        c.text(40, y + 4, r["name"].replace(", retry in place", ", retry"), 13, bold=True)
        oo = r["out_of_order"]
        c.text(470, y + 4, f"{oo:,}", 14, bold=True, anchor="r", color=PAL["red"][0] if oo else PAL["green"][0])
        u = r["busiest_consumer_utilisation"]
        kind = "red" if u >= 0.99 else "amber" if u > 0.8 else "green"
        _bar(c, 520, y, 160 * u, 24, kind, f"{u:.2f}", size=13)
        p99 = r["latency_ms"]["p99"]
        c.text(860, y + 4, f"{p99:,.0f} ms" if p99 < 10_000 else f"{p99 / 1000:,.1f} s", 14, anchor="r",
               color=PAL["red"][0] if p99 > 1_000 else INK)
    hot = sim["partitioning"][0]["hottest_key_share"]
    four = sim["partitioning"][5]["busiest_consumer_utilisation"]
    moved = sim["partitioning"][6]["keys_moved"]
    _lines(c, 40, 1016, [
        (f"Order per key needs one queue per key and one consumer per queue, so a hot key (the hottest is "
         f"{hot:.1%} of the traffic) can never be spread. With 4 queues, one gets four of the six hottest keys: "
         f"its consumer runs at {four:.2f} and the p99 grows.",
         QUIET, False),
        (f"Adding a 5th queue moves {moved} keys; switching them at once reorders a few messages, draining the "
         "old queue first does not.", QUIET, False),
        ("Requeue on failure puts the message back behind its successors on the consumer; retry in place keeps "
         "order.", QUIET, False),
    ], size=14, step=20, width=820)


def _backpressure(c, sim):
    w = sim["workloads"]["backpressure"]
    zone(c, 900, 610, 1780, 1170, f"4. Back-pressure: {w['rate_per_s']:,} msg/s of {w['message_bytes'] // 1024} KB, "
                                  f"consumers take a third, {w['node_memory_mb']} MB node", "red")
    for x, h in ((920, "limit"), (1090, "lost"), (1190, "publishers waited"), (1400, "peak memory"),
                 (1600, "p99")):
        c.text(x, 654, h, 14, bold=True, color=PAL["red"][0])
    for i, r in enumerate(sim["backpressure"]):
        y = 690 + i * 44
        c.text(920, y + 4, r["mode"], 14, bold=True)
        lost = r["lost"]
        c.text(1090, y + 4, f"{lost:,}", 14, bold=True, color=PAL["red"][0] if lost else PAL["green"][0])
        c.text(1190, y + 4, f"{r['publisher_blocked_s']:g} s", 14)
        mem = r["peak_memory_mb"]
        _bar(c, 1400, y, 120 * mem / w["node_memory_mb"], 24, "red" if r["oom_crashes"] else "green",
             f"{mem:g} MB", size=13)
        c.text(1760, y + 4, f"{r['latency_ms']['p99'] / 1000:,.1f} s", 14, anchor="r")
    none, alarm, dh = sim["backpressure"][0], sim["backpressure"][1], sim["backpressure"][3]
    _lines(c, 920, 880, [
        (f"No limit: the queue grows until the node runs out of memory and crashes; {none['lost']:,} messages "
         "are gone.", PAL["red"][0], True),
        (f"Memory alarm at {w['watermark']:.0%} of memory: publishers are blocked (HTTP 503 here) until it "
         f"clears; nothing is lost and the peak stays at {alarm['peak_memory_mb']:g} MB. The backlog moves to the "
         "publishers, which must be able to hold or slow down.", QUIET, False),
        (f"x-max-length {w['max_length']:,} with reject-publish: same result, decided per queue. With drop-head "
         f"the publishers never wait, but {dh['lost']:,} old messages are dropped (dead-lettered if a DLX is "
         "set).", QUIET, False),
        ("The burst is three times what the consumers can take: only more consumers, or a lower rate, makes it "
         "fit. A limit chooses who pays: the publisher (blocked) or the message (dropped).", QUIET, False),
    ], size=14, step=20, width=840)


def scaling() -> Canvas:
    sim = golden(PATTERN, "load_simulation.json")
    c = Canvas(1260, "RabbitMQ-style routing at scale: prefetch, durability, partitions, back-pressure",
               "The virtual-clock load test (make load-test part 1; load_simulation.json): deterministic, the same "
               "numbers on every machine.")
    _prefetch(c, sim)
    _durability(c, sim)
    _partitioning(c, sim)
    _backpressure(c, sim)
    legend(c, [("green", "fine"), ("amber", "busy or duplicated"), ("red", "lost, unfair or saturated"),
               ("dot-green", "latency dots: p50 green, p95 amber, p99 red")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

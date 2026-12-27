"""Third diagram for system-design/event-sourcing-cqrs (Java 21): running it at scale.

scaling: (1) routing account ids through 256 slots to 4 partitions, and the global
         sequencer whose publish watermark stops a reader from skipping a hole;
         (2) streams moved by adding partitions, slots versus hash mod N; (3) the
         transfer saga: retries, the cancelled credit and the refund; (4) the read side: a crash
         and redelivery, read-your-writes, and a blue-green rebuild; (5) the load-test
         table with a log-scale latency strip and the projection lag.

Every route, position, balance and number is read from
event-sourcing-cqrs/tests/regression/golden/ (partitioning.json, subscriptions.json,
consistency.json, saga.json and load_test.json).

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "event-sourcing-cqrs"

LIGHT = (203, 208, 216)


def lines(c, x, y, texts, size=16, step=26, color=QUIET, width=800):
    """Wrapped text lines; ``texts`` holds strings or (string, color, bold) tuples. Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def routing(c, part):
    zone(c, 20, 130, 890, 660, "1. Routing by account id, one global order", "blue")
    route = box(c, 50, 172, 866, 212, "account id, FNV-1a hash, one of 256 slots, then the slot table: 4 partitions", [], "blue",
                title_size=16)
    by_partition = {p: [] for p in range(4)}
    for account, r in part["routing4"].items():
        by_partition[r["partition"]].append(f"{account} (slot {r['slot']})")
    boxes = []
    for p in range(4):
        x0 = 50 + p * 207
        rows = by_partition[p] or ["no example account"]
        boxes.append(box(c, x0, 246, x0 + 195, 372, f"partition {p}", rows, "blue" if by_partition[p] else "gray",
                         title_size=18, line_size=15))
    seq = box(c, 50, 406, 866, 446, "global sequencer: positions 1, 2, 3, ... and a publish watermark", [], "purple",
              title_size=16)
    for b in boxes:
        c.arrow([(b.cx, route.y1), (b.cx, b.y0)])
        c.arrow([(b.cx, b.y1), (b.cx, seq.y0)])
    steps = []
    for i, s in enumerate(part["watermark"], 1):
        naive = "naive" in s or "ignoring" in s
        steps.append((f"{i}. {s}", PAL["red"][0] if naive else PAL["green"][0] if "publishes:" in s else QUIET,
                      naive))
    lines(c, 50, 474, steps, width=810)


def rebalance(c, part):
    zone(c, 910, 130, 1780, 660, "2. Adding partitions: streams moved (10,000 accounts)", "purple")
    x0, full = 1150, 420
    for i, r in enumerate(part["rebalance"]):
        y = 186 + i * 128
        c.text(940, y, f"{r['from']} to {r['to']} partitions", 17, bold=True)
        c.text(940, y + 26, f"{r['slotsMoved']} of 256 slots move", 15, color=QUIET)
        for j, (key, kind, label) in enumerate((("streamsMovedWithSlots", "green", "slots"),
                                                ("streamsMovedWithHashModN", "red", "hash mod N"))):
            yy = y + j * 40
            moved = r[key]
            w = max(4, full * moved / r["streams"])
            stroke, fill = PAL[kind]
            c.rect(x0, yy, x0 + w, yy + 28, 6, fill, stroke, 2)
            c.text(x0 + w + 10, yy + 4, f"{moved:,} ({label})", 16, bold=True, color=stroke)
    first = part["rebalance"][0]
    after = first["eventsPerPartitionAfter"]
    lines(c, 940, 574, [
        f"After {first['from']} to {first['to']}: the new partition holds {after[-1]:,} streams, the old ones "
        f"{', '.join(f'{n:,}' for n in after[:-1])}.",
        "Moved streams keep their history and their global positions.",
    ], width=820)


def saga(c, sg):
    zone(c, 20, 680, 890, 1090, "3. Transfer saga across two accounts, with compensation", "amber")
    a = chip(c, 50, 722, "debit source", "blue", size=16)
    b = chip(c, a.x1 + 46, 722, "credit target", "blue", size=16)
    d = chip(c, 640, 722, "COMPLETED", "green", size=16, bold=True)
    c.arrow([(a.x1, a.cy), (b.x0, b.cy)])
    c.arrow([(b.x1, b.cy), (d.x0, d.cy)])
    # The target's stream decides: the refund only follows a cancelled credit.
    x = chip(c, b.x0, 800, "cancel credit at target", "amber", size=16)
    r = chip(c, x.x1 + 46, 800, "refund source", "amber", size=16)
    e = chip(c, r.x1 + 46, 800, "COMPENSATED", "amber", size=16, bold=True)
    c.arrow([(b.cx, b.y1), (b.cx, x.y0)], dash=True)
    c.arrow([(x.x1, x.cy), (r.x0, r.cy)])
    c.arrow([(r.x1, r.cy), (e.x0, e.cy)])
    c.arrow([(x.x1 - 40, x.y0), (x.x1 - 40, 776), (d.x0 + 30, 776), (d.x0 + 30, d.y1)])
    c.text(x.x1 - 30, 780, "it was credited after all", 14, color=QUIET)
    debits = {e["transferId"]: e for e in sg["transferEvents"] if e["type"] == "TransferDebited"}
    kinds = {"COMPLETED": "green", "COMPENSATED": "amber", "FAILED": "red"}
    for i, (tid, status) in enumerate(sg["statuses"].items()):
        y = 860 + i * 36
        word = status.split(" ")[0]
        what = (f"{debits[tid]['amountCents']:,} cents {debits[tid]['stream']} to {debits[tid]['toAccountId']}"
                if tid in debits else "debit refused, nothing to undo")
        c.text(50, y + 6, tid, 16, bold=True)
        c.text(96, y + 6, what, 16)
        chip(c, 470, y, status, kinds[word], size=15, h=30, pad=10)
    bal = sg["balances"]
    conserved = "conserved" if sg["moneyConserved"] else "MONEY NOT CONSERVED"
    lines(c, 50, 1050, [(f"Final {', '.join(f'{k} {v:,}' for k, v in sorted(bal.items()))} ({conserved}); "
                         f"redelivery and recovery wrote "
                         f"{sg['eventsWrittenByFullRedelivery'] + sg['eventsWrittenByRecovery']} events.",
                         PAL["green"][0] if sg["moneyConserved"] else PAL["red"][0], True)], width=820)


def read_side(c, subs, cons):
    zone(c, 910, 680, 1780, 1090, "4. Read side: redelivery, read-your-writes, rebuild", "teal")
    before, after = subs["beforeCrash"], subs["afterRestart"]
    y = lines(c, 940, 722, [
        (f"Crash after {before['handled']} events with checkpoint {before['savedCheckpoint']}: "
         f"{after['redelivered']} redelivered, {after['skippedByRowVersion']} skipped by the row version guard.",
         QUIET, False),
        (f"Balance {after['balance']:,} (a projection that only adds would show {after['naiveTotal']:,}).",
         PAL["green"][0], True),
    ], width=820)
    y = lines(c, 940, y + 10, [(s, PAL["red"][0] if "stale" in s and "never" not in s else
                                PAL["green"][0] if "never stale" in s else QUIET, False)
                               for s in cons["readYourWrites"]], width=820)
    rb = cons["rebuild"]
    head = rb["storeHead"]
    x0, x1, by = 960, 1740, y + 30
    px = lambda p: x0 + (x1 - x0) * p / head  # noqa: E731
    c.rect(x0, by, px(rb["headAtStart"]), by + 22, 6, PAL["teal"][1], PAL["teal"][0], 2)
    c.rect(px(rb["headAtStart"]), by, px(head), by + 22, 6, PAL["amber"][1], PAL["amber"][0], 2)
    for p in (0, rb["headAtStart"], rb["switchedAtPosition"], head):
        c.line([(px(p), by - 6), (px(p), by + 28)], PAL["purple"][0] if p == rb["switchedAtPosition"] else QUIET,
               3 if p == rb["switchedAtPosition"] else 2)
    c.text(x0, by + 34, "0", 15, color=QUIET)
    c.text(px(rb["headAtStart"]), by + 34, f"head at start {rb['headAtStart']}", 15, color=QUIET, anchor="r")
    c.text(px(head), by - 30, f"caught up, then switched at {rb['switchedAtPosition']}", 15, color=PAL["purple"][0],
           anchor="r", bold=True)
    lines(c, 940, by + 62, [
        f"Blue-green rebuild: {rb['batches']} batches ({rb['eventsReplayed']} events) while "
        f"{rb['liveCommandsDuringRebuild']} commands arrived, then the last "
        f"{rb['switchedAtPosition'] - rb['eventsReplayed']} before the switch; balance {rb['balanceBeforeRebuild']:,} to "
        f"{rb['balanceAfterSwitch']:,}, generation {rb['readModelGeneration']}.",
    ], width=820)


def latency_strip(c, x0, x1, y, values):
    """Log-scale axis from 0.1 ms to 100 ms with p50, p95 and p99 markers."""
    lo, hi = math.log10(0.1), math.log10(100)

    def px(ms):
        return x0 + (math.log10(min(max(ms, 0.1), 100)) - lo) / (hi - lo) * (x1 - x0)

    c.line([(x0, y), (x1, y)], LIGHT, 2)
    for ms in (0.1, 1, 10, 100):
        c.line([(px(ms), y - 6), (px(ms), y + 6)], LIGHT, 2)
    for ms, kind in zip(values, ("green", "amber", "red")):
        c.circle(px(ms), y, 8, PAL[kind][0])
    return px


def load_test(c, load):
    w = load["workload"]
    zone(c, 20, 1110, 1780, 1540,
         f"5. Load test on a virtual clock: {w['ratePerSec']:,.0f} commands/s for {w['durationMs'] // 1000} s over "
         f"{w['accounts']:,} accounts, Zipf({w['zipfS']}), up to {w['maxAttempts']} attempts", "teal")
    cols = [(50, "configuration"), (370, "cmds/s"), (470, "conflicts"), (580, "failed"), (680, "p50"),
            (780, "p95"), (880, "p99"), (985, "max lag"), (1095, "stale p99")]
    for x, h in cols:
        c.text(x, 1156, h, 17, bold=True, color=PAL["teal"][0])
    c.text(1240, 1156, "command latency, log scale", 17, bold=True, color=PAL["teal"][0])
    px = None
    for i, r in enumerate(load["results"]):
        y = 1198 + i * 50
        cells = [r["config"], f"{r['throughputPerSec']:,.0f}", f"{r['conflicts']:,}", f"{r['errorRate'] * 100:.2f}%",
                 f"{r['p50Ms']:.2f} ms", f"{r['p95Ms']:.2f} ms", f"{r['p99Ms']:.2f} ms", f"{r['maxLagEvents']:,}",
                 f"{r['stalenessP99Ms']:,.1f} ms" if r["stalenessP99Ms"] < 100 else f"{r['stalenessP99Ms']:,.0f} ms"]
        bad = {580: r["failed"] > 0, 985: r["maxLagEvents"] > 1000, 1095: r["stalenessP99Ms"] > 1000,
               880: r["p99Ms"] > 5}
        for (x, _), v in zip(cols, cells):
            kw = {"color": PAL["red"][0]} if bad.get(x) else {}
            c.text(x, y, v, 16, bold=(x == 50), **kw)
        px = latency_strip(c, 1250, 1740, y + 11, [r["p50Ms"], r["p95Ms"], r["p99Ms"]])
    for ms, label in ((0.1, "0.1 ms"), (1, "1 ms"), (10, "10 ms"), (100, "100 ms")):
        c.text_c(px(ms), 1406, label, 15, color=QUIET)
    one, four, sixteen, slow = load["results"]
    lines(c, 50, 1430, [
        f"One partition is {one['busiestUtilization'] * 100:.0f}% busy: commands queue between read and append, "
        f"conflicts rise to {one['conflicts']:,} and {one['failed']:,} commands give up. Four partitions: "
        f"{four['busiestUtilization'] * 100:.0f}% busy, none fail.",
        f"Sixteen barely help: {sixteen['hotAccountConflictShare'] * 100:.0f}% of the remaining conflicts are on one "
        f"hot account. A slow projection leaves commands untouched but lags {slow['maxLagEvents']:,} events "
        f"({slow['stalenessP99Ms'] / 1000:.1f} s stale at p99).",
        "Markers: green p50, amber p95, red p99.",
    ], width=1700)


def scaling() -> Canvas:
    part = golden(PATTERN, "partitioning.json")
    subs = golden(PATTERN, "subscriptions.json")
    cons = golden(PATTERN, "consistency.json")
    sg = golden(PATTERN, "saga.json")
    load = golden(PATTERN, "load_test.json")
    c = Canvas(1658, "Event sourcing + CQRS at scale: partitions, subscriptions, sagas and load",
               "event-sourcing-cqrs/ (Java 21). Routes, positions, balances and numbers are read from "
               "tests/regression/golden/.")
    routing(c, part)
    rebalance(c, part)
    saga(c, sg)
    read_side(c, subs, cons)
    load_test(c, load)
    legend(c, [("green", "kept or correct"), ("amber", "compensated, or appended during a rebuild"),
               ("red", "lost, wrong or over budget"), ("purple", "global order"), ("gray", "unused"),
               ("blue", "routing, partition, saga step"), ("teal", "events replayed by the rebuild"),
               ("arrow", "next step"), ("dash", "credit rejected, or no answer 3 times")])
    return c


DIAGRAMS = {"scaling": scaling}

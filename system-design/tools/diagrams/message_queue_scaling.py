"""Third diagram for system-design/message-queue (Java 21): running it at scale.

scaling: (1) acks=1 vs acks=all through a leader crash, with the high watermark and the
         records the old leader truncates; (2) the only in-sync replica dies: clean
         election (offline, nothing lost), unclean election (committed records lost) and
         min.insync.replicas=2 (writes refused up front); (3) the load-test table with a
         log-scale latency strip per configuration.

Every log, high watermark and number is read from
message-queue/tests/regression/golden/replication.json and load_test.json.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, Canvas, box, golden, legend, zone

PATTERN = "message-queue"

CELL_W, CELL_H = 54, 40


def cell(c, x, y, value, kind):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + CELL_W, y + CELL_H, 7, fill, stroke, 2)
    c.text_c(x + CELL_W / 2, y + CELL_H / 2, value, 17, bold=True)


def log_rows(c, x0, y0, step, lost=(), down=(), note=None):
    """One row of cells per broker for a golden step; a dashed line marks the HW."""
    hw = step["highWatermark"]
    for i, (broker, values) in enumerate(sorted(step["logs"].items())):
        y = y0 + i * 52
        b = int(broker)
        role = "leader" if b == step["leader"] else ("down" if b in down else
                                                     ("ISR" if b in step["isr"] else "out of sync"))
        c.text(x0, y + 10, f"broker {b}", 17, bold=True)
        c.text(x0 + 84, y + 11, role, 15, color=QUIET)
        for j, v in enumerate(values):
            kind = "red" if v in lost else ("gray" if b in down else ("green" if j < hw else "amber"))
            cell(c, x0 + 180 + j * (CELL_W + 6), y, v, kind)
    x = x0 + 180 + hw * (CELL_W + 6) - 3
    rows = len(step["logs"])
    c.line([(x, y0 - 12), (x, y0 + rows * 52 - 4)], PAL["blue"][0], 3, dash=True)
    c.text_c(x, y0 - 24, note or f"HW {hw}", 16, bold=True, color=PAL["blue"][0])


def step_named(story, prefix):
    return next(s for s in story["steps"] if s["step"].startswith(prefix))


def latency_strip(c, x0, x1, y, values):
    """Log-scale axis from 0.1 ms to 10 s with p50, p95 and p99 markers."""
    lo, hi = math.log10(0.1), math.log10(10_000)

    def px(ms):
        return x0 + (math.log10(max(ms, 0.1)) - lo) / (hi - lo) * (x1 - x0)

    c.line([(x0, y), (x1, y)], (203, 208, 216), 2)
    for ms in (0.1, 1, 10, 100, 1000, 10_000):
        c.line([(px(ms), y - 6), (px(ms), y + 6)], (203, 208, 216), 2)
    for (_, ms), kind in zip(values, ("green", "amber", "red")):
        c.circle(px(ms), y, 8, PAL[kind][0])


def scaling() -> Canvas:
    rep = golden(PATTERN, "replication.json")
    load = golden(PATTERN, "load_test.json")
    c = Canvas(1270, "Message queue at scale: replication, failover and the load test",
               "message-queue/ (Java 21). Logs, high watermarks and numbers are read from "
               "tests/regression/golden/replication.json and load_test.json.")

    # -- 1. acks=1 vs acks=all ------------------------------------------------------
    zone(c, 20, 130, 890, 670, "1. Leader 0 crashes right after d and e were acknowledged", "blue")
    one = rep["leader_crash_acks_1"]
    allx = rep["leader_crash_acks_all"]
    c.text(50, 172, "acks=1: answered by the leader alone", 18, bold=True)
    log_rows(c, 50, 230, step_named(one, "produce d,e"))
    crash = step_named(one, "broker 0 (leader) crashes")
    c.text(50, 392, f"Broker {crash['leader']} takes over (epoch {crash['leaderEpoch']}) with "
           f"{' '.join(crash['logs'][str(crash['leader'])])}; broker 0 returns and truncates to the epoch "
           f"boundary:", 16, color=QUIET)
    c.text(50, 416, f"acknowledged {', '.join(one['lostAcknowledged'])} are lost; final log "
           f"{' '.join(one['committedAtEnd'])}.", 16, color=PAL["red"][0], bold=True)
    c.text(50, 460, "acks=all: answered once the HW passed it", 18, bold=True)
    s = step_named(allx, "produce d,e")
    c.text(50, 494, "Every in-sync replica already holds " + " ".join(s["logs"]["0"]) +
           f" (HW {s['highWatermark']}), so any of them can lead.", 16, color=QUIET)
    c.text(50, 518, f"Lost after the crash: {len(allx['lostAcknowledged'])}; final log "
           f"{' '.join(allx['committedAtEnd'])}.", 16, color=PAL["green"][0], bold=True)
    c.text(50, 562, "Consumers read only below the HW, so they never saw d or e in the acks=1 run;", 16,
           color=QUIET)
    c.text(50, 586, "the producer did, which is why acks=1 is a durability bet, not a guarantee.", 16,
           color=QUIET)

    # -- 2. clean vs unclean election ----------------------------------------------
    zone(c, 910, 130, 1780, 670, "2. The only in-sync replica dies (min.insync.replicas=1)", "purple")
    clean = rep["min_insync_1_unclean_false"]
    unclean = rep["min_insync_1_unclean_true"]
    strict = rep["min_insync_2_unclean_false"]
    before = step_named(clean, "broker 1 restarts")
    log_rows(c, 940, 230, before, down=(2,))
    c.text(940, 392, "Brokers 1 and 2 had crashed, so the ISR shrank to {0} and acks=all still accepted d, e.", 16,
           color=QUIET)
    c.text(940, 416, "Broker 1 is back but has only a b c when broker 0 crashes.", 16, color=QUIET)
    box(c, 940, 442, 1350, 596, "unclean election off",
        ["partition offline: f refused", "broker 0 returns and leads", "lost: " +
         (", ".join(clean["lostAcknowledged"]) or "nothing"), "final: " + " ".join(clean["committedAtEnd"])],
        "green", title_size=19, line_size=16)
    box(c, 1365, 442, 1760, 596, "unclean election on",
        ["out-of-sync broker 1 leads", "available at once, but", "lost: " + ", ".join(unclean["lostAcknowledged"]),
         "final: " + " ".join(unclean["committedAtEnd"])], "red", title_size=19, line_size=16)
    refused = [r.split(" (")[0] for r in strict["refused"] if "NOT_ENOUGH_REPLICAS" in r]
    c.text(940, 610, f"min.insync.replicas=2 instead: {', '.join(refused)} refused with NOT_ENOUGH_REPLICAS "
           f"while the ISR", 16, color=PAL["green"][0], bold=True)
    c.text(940, 634, "was {0}: never acknowledged, so never lost (Kafka's usual RF=3, min.insync=2).", 16,
           color=PAL["green"][0], bold=True)

    # -- 3. load test ---------------------------------------------------------------
    w = load["workload"]
    zone(c, 20, 690, 1780, 1190,
         f"3. Load test on a virtual clock: {w['ratePerSec']:,.0f} records/s, {w['partitions']} partitions, "
         f"broker {w['crashBroker']} crashes at {w['crashAtMs'] / 1000:.0f} s, "
         f"empty replacement at {w['restartEmptyAtMs'] / 1000:.0f} s", "teal")
    cols = [(50, "configuration"), (420, "records/s"), (560, "errors"), (670, "lost"), (760, "p50"),
            (860, "p95"), (970, "p99")]
    for x, h in cols:
        c.text(x, 738, h, 17, bold=True, color=PAL["teal"][0])
    c.text(1110, 738, "produce latency, log scale (0.1 ms to 10 s)", 17, bold=True, color=PAL["teal"][0])
    for i, r in enumerate(load["results"]):
        y = 782 + i * 70
        cells = [r["config"], f"{r['throughputPerSec']:,.0f}", f"{r['errorRate'] * 100:.2f}%", f"{r['lost']:,}",
                 f"{r['p50Ms']:.1f} ms", f"{r['p95Ms']:.0f} ms", f"{r['p99Ms']:.0f} ms"]
        for (x, _), v in zip(cols, cells):
            color = PAL["red"][0] if (x == 670 and r["lost"] > 0) else None
            c.text(x, y, v, 17, bold=(x == 50), **({"color": color} if color else {}))
        latency_strip(c, 1120, 1740, y + 11, [("p50", r["p50Ms"]), ("p95", r["p95Ms"]), ("p99", r["p99Ms"])])
    for ms, label in ((0.1, "0.1 ms"), (1, "1 ms"), (10, "10 ms"), (100, "100 ms"), (1000, "1 s"), (10_000, "10 s")):
        x = 1120 + (math.log10(ms) + 1) / 5 * 620
        c.text_c(x, 1000, label, 15, color=QUIET)
    rf1, rf3, rfall = load["results"]
    c.text(50, 1032, f"RF=1: broker {w['crashBroker']}'s disk was the only copy of its partitions: "
           f"{rf1['lost']:,} acknowledged records lost, and writes failed until the replacement started.", 16,
           color=QUIET)
    c.text(50, 1058, f"RF=3, acks=1: {rf3['lost']} records acknowledged by broker {w['crashBroker']} but not yet "
           f"copied were lost. acks=all lost {rfall['lost']} and failed {rfall['failed']}.", 16, color=QUIET)
    c.text(50, 1084, f"acks=all costs a follower round trip (p50 {rfall['p50Ms']:.1f} ms vs {rf3['p50Ms']:.1f} ms) "
           f"and waits out GC-paused followers until they leave the ISR ({w['replicaLagMs']} ms): "
           f"p95 {rfall['p95Ms']:.0f} ms vs {rf3['p95Ms']:.0f} ms. The p99 is alike: paused leaders, failover.",
           16, color=QUIET)
    c.text(50, 1110, f"Zipf key skew put {rfall['hottestPartitionShare'] * 100:.0f}% of records on the busiest of "
           f"{w['partitions']} partitions (an even spread would be {100 / w['partitions']:.0f}%).", 16, color=QUIET)
    c.text(50, 1136, "Markers: green p50, amber p95, red p99.", 16, color=QUIET)
    legend(c, [("green", "committed (below the HW)"), ("amber", "acknowledged, not committed"),
               ("red", "lost"), ("gray", "broker down"), ("line-blue", "high watermark (HW)")])
    return c


DIAGRAMS = {"scaling": scaling}

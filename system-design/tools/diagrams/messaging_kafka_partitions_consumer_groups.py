"""Diagrams of system-design/messaging/kafka-partitions-consumer-groups (Java 21).

architecture: producers with the partitioner, accumulator and idempotent sequence numbers;
              three brokers holding leader and follower replicas of a partitioned topic; one
              partition's log with its segments, high watermark and log end offsets; the group
              coordinator with the compacted offsets log; a consumer group; metrics.
algorithms:   (1) segments, retention and compaction; (2) replication, the high watermark and
              what acks=0/1/all lose in a failover; (3) the retry reordering bug and the
              idempotent fix; (4) eager versus cooperative rebalancing and commit timing.
scaling:      (1) the virtual-clock load test; (2) lag per second with a hot key, unsalted and
              salted; (3) partitions moved by adding partitions; (4) capacity planning.

Every number drawn is read from messaging/kafka-partitions-consumer-groups/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "messaging/kafka-partitions-consumer-groups"


def _lines(c, x, y, texts, size=16, step=23, color=QUIET, width=800, mono=False):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        parts = [s] if mono else wrap(s, size, width, bold)
        for part in parts:
            c.text(x, y, part, size, bold=bold, color=col, mono=mono)
            y += step
    return y


def _num(n) -> str:
    return f"{n:,}"


def _row(rows, key, value):
    return next(r for r in rows if r[key] == value)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    rep = golden(PATTERN, "replication_acks_and_elections.json")
    cg = golden(PATTERN, "consumer_groups_and_rebalancing.json")
    load = golden(PATTERN, "load_test.json")
    snap = rep["acksThroughFailover"]["beforeCrash"]
    c = Canvas(1160, "A Kafka-like log in one process: partitions, replicas, consumer groups",
               "messaging/kafka-partitions-consumer-groups/ (Java 21). Producers append to partition leaders; "
               "followers copy; consumers in a group split the partitions.")

    # producers
    zone(c, 30, 130, 520, 560, "Producers (idempotent, acks=all)", "blue")
    box(c, 55, 180, 495, 300, "Partitioner", ["key: murmur2(key) % partitions", "no key: sticky until the batch fills"],
        "blue", title_size=20, line_size=16)
    box(c, 55, 320, 495, 440, "Record accumulator", ["one batch per partition", "linger.ms 5, batch.size 16 KB, LZ"],
        "blue", title_size=20, line_size=16)
    box(c, 55, 460, 495, 540, "Sender", ["max.in.flight 5, retries with sequence numbers"], "blue", title_size=20,
        line_size=16)

    # brokers
    zone(c, 560, 130, 1250, 560, "Brokers: topic events, 12 partitions, replication factor 3", "teal")
    leaders = {1: "p0 p3 p6 p9", 2: "p1 p4 p7 p10", 3: "p2 p5 p8 p11"}
    x = 585
    for b in (1, 2, 3):
        box(c, x, 180, x + 205, 330, f"Broker {b}", ["leads", leaders[b], "follows 8 more"], "teal",
            title_size=20, line_size=16)
        x += 220
    c.text(585, 352, "One partition's replicas, just before the leader crashes (replication example):", 16,
           bold=True)
    y = 384
    for label, leo in (("leader b1", snap["leaderLogEnd"]), ("follower b2", snap["follower2LogEnd"]),
                       ("follower b3", snap["follower3LogEnd"])):
        c.text(585, y + 4, label, 16)
        width = 400 * leo / snap["leaderLogEnd"]
        c.rect(720, y, 720 + width, y + 26, 6, PAL["teal"][1], PAL["teal"][0], 2)
        c.text(720 + width + 10, y + 4, f"LEO {leo}", 15, color=QUIET)
        y += 38
    hw_x = 720 + 400 * snap["highWatermark"] / snap["leaderLogEnd"]
    c.line([(hw_x, 376), (hw_x, 494)], PAL["amber"][0], 3, dash=True)
    c.text(hw_x - 8, 500, f"high watermark {snap['highWatermark']}: consumers read below it", 15,
           color=PAL["amber"][0], anchor="m")

    # coordinator and offsets
    zone(c, 1290, 130, 1770, 560, "Group coordinator", "purple")
    box(c, 1315, 180, 1745, 320, "Membership", ["join, heartbeat, session timeout", "range, round robin,",
                                                 "cooperative sticky; generations"], "purple", title_size=20,
        line_size=16)
    box(c, 1315, 340, 1745, 470, "Offsets log (compacted)", ["key group/topic-partition", "value: next offset",
                                                            "zombie commits refused"], "purple", title_size=20,
        line_size=16)
    c.text(1330, 495, "lag = high watermark - committed offset", 16, bold=True, color=PAL["purple"][0])

    # consumers
    zone(c, 30, 610, 1250, 900, "Consumer group analytics: each partition has exactly one owner", "green")
    owners = cg["assignors"]["cooperative-sticky"]["twelvePartitionsSixMembers"]
    x = 55
    for member, parts in owners.items():
        box(c, x, 660, x + 185, 790, member, [parts.replace("events-", "p").split(" ")[0] + ", "
                                              + parts.replace("events-", "p").split(" ")[1], "poll, process,",
                                              "then commit"], "green", title_size=19, line_size=15)
        x += 198
    _lines(c, 55, 815, ["12 partitions over 6 consumers: a 13th consumer would sit idle. Records of one key stay "
                        "in one partition, so one consumer sees them in order."], size=16, width=1160)

    box(c, 1290, 610, 1770, 900, "GET /metrics", ["kafka_consumer_lag per partition", "kafka_partition_isr_size",
                                                  "under-replicated, offline", "produce and end-to-end latency",
                                                  "rebalances, refused commits"], "amber", title_size=20,
        line_size=16)

    # arrows
    c.arrow([(495, 500), (540, 500), (540, 290), (585, 290)], label="produce", at=(540, 400), label_size=15)
    c.arrow([(860, 560), (860, 660)], label="fetch up to HW", at=(860, 600), label_size=15)
    c.arrow([(1215, 690), (1315, 420)], label="commit", at=(1268, 540), label_size=15)
    c.arrow([(1250, 255), (1315, 255)], dash=True)

    base = _row(load["results"], "config", "linger 5 ms")
    _lines(c, 40, 935, [
        ("Load test (virtual clock, linger 5 ms): " + _num(base["acked"]) + " records acknowledged in 15 s, "
         f"lost {base['lost']}, written twice {base['writtenTwice']}, produce p99 {base['produceP99Ms']} ms, "
         f"end to end p99 {base['e2eP99Ms']} ms, through a broker crash and a consumer crash.", PAL["green"][0],
         True),
        "Replication is pull based: followers fetch from the leader like consumers. The leader learns how far "
        "each follower got from the offset in its next fetch, and the high watermark is the smallest log end "
        "offset in the in-sync replica set (ISR).",
        "A follower that has not caught up for replica.lag.time.max.ms leaves the ISR. acks=all waits for the "
        "ISR, and min.insync.replicas refuses writes when the ISR is too small.",
    ], size=17, step=26, width=1700)
    legend(c, [("blue", "producer"), ("teal", "broker, replica"), ("purple", "coordinator"),
               ("green", "consumers, safe"), ("amber", "high watermark, metrics"), ("arrow", "request"),
               ("dash", "group requests")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _log_panel(c, log):
    zone(c, 30, 130, 880, 640, "1. The log: segments, retention, compaction", "teal")
    y = 175
    c.text(55, y, log["segments"]["config"], 15, color=QUIET)
    y += 32
    start = log["timeRetention"]["logStartOffset"]
    for s in log["segments"]["segments"]:
        base = int(s.split(",")[0].split(" ")[1])
        deleted = base < start
        kind = "red" if deleted else ("teal" if "sealed" in s else "green")
        chip(c, 55, y, s + ("  (deleted at t=60 s)" if deleted else ""), kind, size=15, h=30)
        y += 38
    y += 6
    rr = log["consumerFellOffTheLog"]
    y = _lines(c, 55, y, [
        (f"A consumer committed at offset {rr['committedOffset']} gets {rr['error']}:", PAL["red"][0], True),
        f"earliest: {rr['autoOffsetResetEarliest']}; latest: {rr['autoOffsetResetLatest']}.",
    ], size=15, step=22, width=800)
    y += 10
    comp = log["compaction"]
    c.text(55, y, f"Compaction ({comp['written']} writes, 5 keys, then a tombstone for user-3):", 15, bold=True)
    y += 26
    c.text(55, y, "after pass 1: " + " | ".join(r.split(" = ")[0] for r in comp["afterFirstPass"]), 15,
           mono=True)
    y += 24
    c.text(55, y, "after pass 2: " + " | ".join(r.split(" = ")[0] for r in comp["afterSecondPass"]), 15,
           mono=True)
    y += 28
    _lines(c, 55, y, ["Offsets never change: compaction leaves gaps. The tombstone survives "
                      "delete.retention.ms so consumers see the delete, then goes."], size=15, step=22, width=800)


def _replication_panel(c, rep):
    zone(c, 920, 130, 1770, 640, "2. acks through a leader failover", "blue")
    a = rep["acksThroughFailover"]
    _lines(c, 945, 175, [a["setup"]], size=15, step=21, width=800)
    y = 250
    cols = [945, 1040, 1200, 1330, 1470, 1620]
    for x, h in zip(cols, ["acks", "acknowledged", "new leader", "in log", "acked, lost", "retried"]):
        c.text(x, y, h, 15, bold=True)
    y += 30
    for r in a["results"]:
        lost = r["acknowledgedButLost"]
        color = PAL["red"][0] if lost else PAL["green"][0]
        vals = [r["acks"], _num(r["acknowledged"]), f"broker {r['newLeader']}", _num(r["inLogAtEnd"]), _num(lost),
                _num(r["retriedAfterTimeout"])]
        for i, (x, v) in enumerate(zip(cols, vals)):
            c.text(x, y, v, 15, color=color if i == 4 else QUIET, bold=i == 4)
        y += 28
    y += 12
    m = rep["minInsyncReplicas"]
    y = _lines(c, 945, y, [
        (f"min.insync.replicas 2, ISR shrinks to {m['isrAfterStall']}: acks=all gets {m['produceAcksAll']}, "
         f"acks=1 gets {m['produceAcksOne']}.", PAL["blue"][0], True)], size=15, step=22, width=800)
    y += 8
    for r in rep["uncleanLeaderElection"]["results"]:
        flag = "unclean on" if r["uncleanLeaderElectionEnable"] else "unclean off"
        color = PAL["red"][0] if r["committedRecordsLost"] else PAL["green"][0]
        y = _lines(c, 945, y, [(f"{flag}: leader after crash {r['leaderAfterCrash']}; committed records lost "
                                f"{r['committedRecordsLost']}", color, True)], size=15, step=22, width=800)
    _lines(c, 945, y + 6, ["(min.insync.replicas 1, so records were committed by one copy)"], size=15, step=22,
           width=800)


def _ordering_panel(c, prod):
    zone(c, 30, 670, 880, 1070, "3. Retries reorder a key; idempotence fixes it", "amber")
    bug, fix = prod["retriesReorderKey"]
    _lines(c, 55, 715, [bug["script"]], size=15, step=21, width=800)
    y = 790
    for r, kind in ((bug, "red"), (fix, "green")):
        c.text(55, y, r["producer"], 16, bold=True, color=PAL[kind][0])
        y += 30
        x = 55
        for entry in r["partitionLog"]:
            x = chip(c, x, y, entry, kind, size=15, h=30).x1 + 10
        y += 40
        if r["brokerAnswers"]:
            c.text(55, y, "broker: " + "; ".join(r["brokerAnswers"]), 15, color=QUIET)
            y += 28
    dup_bug, dup_fix = prod["lostResponseRetry"]
    y += 8
    _lines(c, 55, y, [
        (f"Lost reply, then retry: log holds {len(dup_bug['partitionLog'])} copies without idempotence, "
         f"{len(dup_fix['partitionLog'])} with it (DUPLICATE_SEQUENCE).", QUIET, True),
        "The broker keeps the last 5 batches per producer and partition, so max.in.flight must stay at 5 or "
        "less."], size=15, step=22, width=800)


def _group_panel(c, cg):
    zone(c, 920, 670, 1770, 1070, "4. Rebalancing and commit timing", "green")
    p = cg["scaleOutPause"]
    _lines(c, 945, 715, ["A 7th consumer joins 6 (12 partitions):"], size=15, step=21, width=800)
    y = 750
    cols = [945, 1255, 1400, 1530, 1650]
    for x, h in zip(cols, ["protocol / assignor", "stopped", "moved", "paused s", "longest"]):
        c.text(x, y, h, 15, bold=True)
    y += 30
    for r in p["results"]:
        coop = r["protocol"].startswith("cooperative")
        color = PAL["green"][0] if coop else PAL["red"][0]
        vals = [r["protocol"], str(r["partitionsStopped"]), str(r["partitionsMoved"]),
                f"{r['pausedPartitionSec']:.2f}", f"{r['longestPauseMs']:.0f} ms"]
        for i, (x, v) in enumerate(zip(cols, vals)):
            c.text(x, y, v, 15, color=color if i == 1 else QUIET, bold=i == 1)
        y += 28
    y += 10
    y = _lines(c, 945, y, ["Eager stops all 12 partitions for one round; cooperative stops only the one that "
                           "moves, for two rounds."], size=15, step=22, width=800)
    y += 12
    for r in cg["commitTiming"]["results"]:
        before = r["commit"].startswith("before")
        color = PAL["red"][0] if before else PAL["amber"][0]
        y = _lines(c, 945, y, [(f"commit {r['commit']}: never processed {r['neverProcessed']}, processed twice "
                                f"{r['processedTwice']}", color, True)], size=15, step=22, width=800)
    st = cg["sessionTimeout"]["results"]
    _lines(c, 945, y + 8, ["A crashed consumer's partitions wait for the session timeout: " + ", ".join(
        f"{r['sessionTimeoutMs'] / 1000:.0f} s gives {r['longestPauseMs'] / 1000:.1f} s" for r in st) + "."],
        size=15, step=22, width=800)


def algorithms() -> Canvas:
    c = Canvas(1170, "How it works: the log, replication, ordering, consumer groups",
               "Every value is from the worked examples in tests/regression/golden/ (make golden).")
    _log_panel(c, golden(PATTERN, "log_segments_retention_compaction.json"))
    _replication_panel(c, golden(PATTERN, "replication_acks_and_elections.json"))
    _ordering_panel(c, golden(PATTERN, "producer_batching_and_ordering.json"))
    _group_panel(c, golden(PATTERN, "consumer_groups_and_rebalancing.json"))
    legend(c, [("teal", "kept"), ("green", "correct"), ("red", "bug, loss, deleted"), ("amber", "costly but safe"),
               ("blue", "replication")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _load_table(c, load):
    zone(c, 30, 130, 1770, 420, "1. Load test: 20,000 records/s for 15 s, broker 2 and consumer c2 crash "
         "(virtual clock)", "blue")
    cols = [55, 300, 420, 510, 640, 780, 920, 1060, 1170, 1290, 1440, 1600]
    heads = ["configuration", "acked", "lost", "dups", "prod p99", "e2e p50", "e2e p99", "batch", "ratio",
             "broker util", "max p. lag", "hottest p."]
    for x, h in zip(cols, heads):
        c.text(x, 180, h, 16, bold=True)
    y = 215
    for r in load["results"]:
        hot = r["config"] == "hot key 30%"
        color = PAL["red"][0] if hot else QUIET
        vals = [r["config"], _num(r["acked"]), str(r["lost"]), str(r["writtenTwice"]), f"{r['produceP99Ms']:.0f} ms",
                f"{r['e2eP50Ms']:.1f} ms", f"{r['e2eP99Ms']:,.0f} ms", f"{r['recordsPerBatch']:.2f}",
                f"{r['compressionRatio']:.3f}", f"{r['brokerUtilization']:.3f}", _num(r["maxPartitionLag"]),
                f"{r['hottestPartitionShare']:.3f}"]
        for x, v in zip(cols, vals):
            c.text(x, y, v, 16, color=color)
        y += 32
    l0 = _row(load["results"], "config", "linger 0 ms")
    l5 = _row(load["results"], "config", "linger 5 ms")
    _lines(c, 55, y + 12, [
        f"linger 5 ms sends {_num(l5['requests'])} requests instead of {_num(l0['requests'])} and cuts broker time "
        f"from {l0['brokerUtilization']:.0%} to {l5['brokerUtilization']:.0%}, at the price of a few ms on the "
        "median.",
        "Every row: 4 leader elections, 8 ISR shrinks, 4 rebalance rounds, about 2.5 partition-seconds "
        "unconsumed after the consumer crash, no record lost.",
    ], size=16, step=24, width=1680)


def _lag_chart(c, load):
    zone(c, 30, 450, 1100, 960, "2. Lag of the busiest partition, each second (hot key vs salted)", "amber")
    hot = _row(load["results"], "config", "hot key 30%")["lagEverySecond"]
    salted = _row(load["results"], "config", "hot key salted x8")["lagEverySecond"]
    top = max(p[2] for p in hot)
    x0, y0, h = 110, 880, 340
    c.line([(x0, y0), (x0 + 960, y0)], QUIET, 2)
    for i, (a, b) in enumerate(zip(hot, salted)):
        x = x0 + 10 + i * 47
        ha = h * a[2] / top
        hb = h * b[2] / top
        c.rect(x, y0 - ha, x + 20, y0, 3, PAL["red"][1], PAL["red"][0], 1.5)
        c.rect(x + 21, y0 - max(hb, 1), x + 41, y0, 3, PAL["green"][1], PAL["green"][0], 1.5)
        if i % 2 == 0:
            c.text(x + 20, y0 + 8, f"{a[0]} s", 14, anchor="m", color=QUIET)
    c.text(x0, y0 - h - 40, f"max {_num(top)} records behind (hot key, red); salted over 8 sub-keys "
           f"(green) peaks at {_num(max(p[2] for p in salted))}", 15, color=QUIET)
    c.text(x0, y0 + 40, "The producers stop at 15 s; the hot partition is still draining at 20 s.", 15, color=QUIET)


def _repartition(c, hot):
    zone(c, 1130, 450, 1770, 960, "3. Hot keys and repartitioning", "red")
    y = 500
    for r in hot["hotKey"]["results"]:
        color = PAL["red"][0] if r["maxPartitionLag"] > 2000 else PAL["green"][0]
        y = _lines(c, 1155, y, [(r["workload"], color, True),
                                f"busiest partition {r['hottestPartitionShare']:.0%} of records, max lag "
                                f"{_num(r['maxPartitionLag'])}, e2e p99 {r['e2eP99Ms']:,.0f} ms"],
                   size=15, step=22, width=590)
        y += 6
    y += 6
    y = _lines(c, 1155, y, [("Adding partitions moves keys (murmur2 % n):", QUIET, True)], size=15, step=22,
               width=590)
    for k, v in hot["keysMovedByAddingPartitions"].items():
        y = _lines(c, 1155, y, [f"{k}: {v}"], size=15, step=22, width=590)
    _lines(c, 1155, y + 6, [("Salting costs per-key order: " + _num(hot["hotKey"]["results"][2]
                                                                        ["outOfOrderPerOriginalKey"])
                             + " out-of-order records for user-0, so add a merge step.", PAL["amber"][0], True)],
           size=15, step=22, width=590)


def _capacity(c, load):
    zone(c, 30, 990, 1770, 1170, "4. Capacity planning (worked numbers in the README)", "purple")
    w = load["workload"]
    rate = w["ratePerSec"]
    mbps = rate * 110 / 1e6
    tb = mbps * 7 * 86_400 * w["replicationFactor"] / 1e6
    per_consumer = 1_000_000 // 150
    _lines(c, 55, 1038, [
        "partitions = max(target rate / per-partition write rate, target rate / per-consumer rate), "
        "plus headroom: adding partitions later moves keys.",
        "disk = write rate x record size x retention x replication factor (plus segment slack).",
        f"This load test: {_num(rate)} records/s x 110 bytes = {mbps:.1f} MB/s; 7 days x "
        f"{w['replicationFactor']} replicas is about {tb:.1f} TB.",
        f"{w['consumers']} consumers at 150 us per record handle {_num(w['consumers'] * per_consumer)} records/s; "
        f"{w['partitions']} partitions leave room for {w['partitions'] // w['consumers']}x the consumers.",
    ], size=16, step=27, width=1690)


def scaling() -> Canvas:
    c = Canvas(1250, "Running it at scale: throughput, lag, hot partitions, capacity",
               "Numbers from the deterministic simulation in tests/regression/golden/load_test.json and the "
               "hot partition example.")
    load = golden(PATTERN, "load_test.json")
    _load_table(c, load)
    _lag_chart(c, load)
    _repartition(c, golden(PATTERN, "hot_partitions_and_repartitioning.json"))
    _capacity(c, load)
    legend(c, [("red", "hot key, overloaded"), ("green", "salted, healthy"), ("blue", "load test"),
               ("amber", "costs"), ("purple", "planning")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

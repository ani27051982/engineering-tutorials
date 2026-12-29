"""Third diagram of system-design/leader-election (Go): running it at scale.

Adds ``docs/scaling.png`` (and ``.svg``) to the leader-election lesson, next to
the architecture and algorithms images drawn by ``leader-election.py``. Every
number is read from leader-election/tests/regression/golden/*.json: the
virtual-clock load test of Raft log replication, the four read modes, PreVote
against a rejoining node, and Multi-Raft leader rebalancing with a hot group.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, golden, legend, line_height, wrap, zone

PATTERN = "leader-election"

NODE_KIND = {"1": "blue", "2": "amber", "3": "teal"}


def _bar(c: Canvas, x, y, w, h, kind, label, size=16):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _paragraph(c: Canvas, x, y, s, size=17, width=830):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=QUIET)
        y += size + 7
    return y


def _load_panel(c: Canvas) -> None:
    data = golden(PATTERN, "load_test_simulation.json")
    rows = data["results"]
    cfg = data["configs"][0]
    raft = data["raft"]
    zone(c, 20, 140, 890, 760, "1. Replicated writes: 3, 5, 7 nodes (load_test_simulation.json)", "blue")
    _paragraph(c, 40, 176, f"{cfg['writes_per_second']:,} writes/s for {cfg['seconds']} s, election timeout "
               f"{raft['election_timeout_min']}-{raft['election_timeout_max']} ms, network 1-3 ms. The bottom three "
               "rows drop 5% of messages and crash the leader at 10 s. Virtual clock: same numbers every run.")
    c.text(40, 262, "p99 commit latency", 18, bold=True)
    c.text(480, 262, "msgs per commit, write downtime", 18, bold=True)
    max_p99 = max(r["p99_ms"] for r in rows)
    max_msgs = max(r["messages_per_commit"] for r in rows)
    for i, r in enumerate(rows):
        yy = 298 + i * 58
        crash = r["leader_changes"] > 0
        kind = "red" if crash else "green"
        c.text(40, yy, r["name"], 16, bold=True)
        _bar(c, 40, yy + 24, 280 * r["p99_ms"] / max_p99, 26, kind, f"{r['p99_ms']:.1f} ms")
        down = f", down {r['write_downtime_ms']} ms" if crash else ""
        _bar(c, 480, yy + 24, 200 * r["messages_per_commit"] / max_msgs, 26, "purple",
             f"{r['messages_per_commit']:.2f}{down}")
    errors = sum(r["failed"] for r in rows)
    violations = sum(r["safety_violations"] for r in rows)
    slowest = [r["max_ms"] for r in rows if r["leader_changes"] > 0]
    _paragraph(c, 40, 662, f"Every config commits about {rows[0]['commits_per_sec']:.0f}/s with {errors} failed writes "
               f"and {violations} safety violations. A crash costs about one election timeout without a commit. The "
               f"writes caught in it are under 1% of all, so not in the p99: the slowest took {min(slowest):.0f} "
               f"to {max(slowest):.0f} ms.", 16)


def _reads_panel(c: Canvas) -> None:
    data = golden(PATTERN, "raft_reads.json")
    rows = data["rows"]
    zone(c, 910, 140, 1780, 760, "2. Four ways to read: which can be stale? (raft_reads.json)", "amber")
    _paragraph(c, 930, 176, "x starts at 1; a read is stale when it returns less than the latest committed "
               "value. Red: stale. Green: correct. Gray: refused with an error (safe).", 17)
    y = 250
    for r in rows:
        if r["stale"]:
            kind, verdict = "red", f"returned {r['value']}, latest committed is {r['latest_committed']}"
        elif r["error"]:
            kind, verdict = "gray", "refused: " + r["error"].replace("election: ", "")
        else:
            kind, verdict = "green", f"returned {r['value']}, latest committed is {r['latest_committed']}"
        stroke, fill = PAL[kind]
        c.rect(930, y, 1760, y + 56, 8, fill, stroke, 2)
        c.text(944, y + 6, r["mode"], 17, bold=True, color=stroke)
        c.text(1110, y + 6, verdict, 16, bold=True, color=stroke)
        situation = r["situation"]
        if len(wrap(situation, 14, 800)) > 1:
            situation = wrap(situation, 14, 790)[0] + " ..."
        c.text(944, y + 32, situation, 14, color=QUIET)
        y += 62
    _paragraph(c, 930, y + 6, "Only ReadIndex (linearizable) is never stale. A lease read is safe only with "
               "PreVote and a bounded clock drift: the last row is the same race with PreVote on.", 16)


def _prevote_panel(c: Canvas) -> None:
    data = golden(PATTERN, "raft_prevote.json")
    zone(c, 20, 780, 890, 1280, "3. A node rejoins after a partition (raft_prevote.json)", "red")
    w, p = data["without_prevote"], data["with_prevote"]
    _paragraph(c, 40, 816, f"Node {w['isolated']} is cut off for 300 ticks while leader {w['leader_before']} keeps "
               "serving term 1, then the partition heals.", 17)
    rows = [("without PreVote", w, "red"), ("with PreVote", p, "green")]
    max_term = max(w["isolated_term_after_300_ticks"], p["isolated_term_after_300_ticks"])
    for i, (label, r, kind) in enumerate(rows):
        y = 890 + i * 170
        c.text(40, y, label, 19, bold=True, color=PAL[kind][0])
        cnt = r["counters_of_isolated"]
        _bar(c, 40, y + 34, 420 * r["isolated_term_after_300_ticks"] / max_term, 30, kind,
             f"isolated node's term: {r['isolated_term_after_300_ticks']}")
        c.text(40, y + 76, f"elections started {cnt['elections_started']}, pre-votes {cnt['prevotes_started']}, "
               f"role while cut off: {r['isolated_role']}", 16, color=QUIET)
        c.text(40, y + 104, f"after the heal: term {r['term_after_heal']}, leader {r['leader_after_heal']}, "
               f"{r['elections_after_heal']} election(s)", 16, bold=True, color=PAL[kind][0])
    _paragraph(c, 40, 1236, "PreVote asks 'could I win?' before raising the term, so the healthy leader keeps "
               "its term.", 16)


def _multi_raft_panel(c: Canvas) -> None:
    data = golden(PATTERN, "multi_raft.json")
    phases = data["phases"]
    zone(c, 910, 780, 1780, 1280, "4. Multi-Raft: moving leaders off a hot node (multi_raft.json)", "teal")
    hot = phases[0]["hot_group"]
    _paragraph(c, 930, 816, f"{data['groups']} Raft groups on {data['nodes']} nodes, keys hashed to groups, "
               f"{data['writes_per_phase']:,} writes per phase with {data['hot_key_share']:.0%} on one hot key "
               f"(group {hot} gets {phases[0]['writes_per_group'][hot]:,}). Leaders do all the write work.", 17)
    bx0, bw = 1140, 600
    total = data["writes_per_phase"]
    for i, ph in enumerate(phases):
        y = 910 + i * 108
        label = ph["phase"].replace(" (as elected)", "")
        c.text(930, y + 4, label.split(" by ")[0], 17, bold=True)
        if " by " in label:
            c.text(930, y + 28, "by " + label.split(" by ")[1], 16, color=QUIET)
        x = bx0
        for node in sorted(ph["writes_per_node"]):
            v = ph["writes_per_node"][node]
            wdt = bw * v / total
            stroke, fill = PAL[NODE_KIND[node]]
            if v:
                c.rect(x, y, x + wdt, y + 34, 5, fill, stroke, 2)
                if wdt > 90:
                    c.text_c(x + wdt / 2, y + 17, f"n{node} {v:,}", 15, bold=True, color=stroke)
            x += wdt
        moved = f", {ph['transfers']} transfers in {ph['ticks_to_transfer']} ticks" if "transfers" in ph else ""
        c.text(bx0, y + 42, f"busiest node {ph['busiest_node_share']:.1%} of writes{moved}", 15, color=QUIET)
    _paragraph(c, 930, 1236, "Equal leader counts are not equal load: only measured load isolates the hot group.",
               16)


def scaling() -> Canvas:
    c = Canvas(1370, "Leader election at scale: replication, reads, PreVote, Multi-Raft",
               "Numbers read from leader-election/tests/regression/golden/: the virtual-clock load test, the read "
               "modes, a rejoining node and leader rebalancing.")
    _load_panel(c)
    _reads_panel(c)
    _prevote_panel(c)
    _multi_raft_panel(c)
    legend(c, [("green", "healthy / correct"), ("red", "crash or stale"), ("gray", "refused"),
               ("purple", "messages"), ("blue", "node 1"), ("amber", "node 2"), ("teal", "node 3")])
    return c


DIAGRAMS = {"scaling": scaling}

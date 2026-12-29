"""Diagrams for system-design/leader-election (Go).

Every number in the second image is read from the folder's golden files:
the first Raft election (raft_first_election.json), the effect of the
timeout spread and of message loss (raft_timeout_spread.json,
raft_message_loss.json), the lease timeline with and without fencing
(lease_fencing.json) and the partition runs (raft_partition.json, bully.json).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from render_diagrams import INK, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "leader-election"


def paragraph(c: Canvas, x, y, s, width, size=17, color=QUIET, step=24):
    """Wrapped grey text; returns the y below it."""
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def architecture() -> Canvas:
    c = Canvas(1300, "Leader election: Raft terms, leases with fencing tokens, and bully",
               "leader-election/ (Go). Three ways to pick one leader. Every Raft node and lease node serves its own "
               "view at GET /status (status.go).")
    green, red, purple = PAL["green"][0], PAL["red"][0], PAL["purple"][0]
    split = golden(PATTERN, "raft_partition.json")["with_check_quorum"]
    maj, mino = split["majority"], split["minority"]
    status = {s["id"]: s for s in split["statuses_during_split"]}
    old = split["old_leader"]
    info = {i: f"{s['role']}, term {s['term']}" for i, s in status.items()}
    info[old] = f"ex-leader: {info[old]}"
    kinds = {i: "green" if s["role"] == "leader" else ("amber" if i == old else "blue") for i, s in status.items()}

    # Status endpoint -----------------------------------------------------------
    ops = box(c, 20, 136, 250, 236, "Operator", ["curl, load balancer"], "gray", title_size=21, line_size=17)
    api = box(c, 420, 136, 900, 236, "StatusHandler (status.go)", ["one per node, answers with that node's own view",
                                                                 "Raft nodes also serve GET /metrics"],
              "purple", title_size=21, line_size=17)
    c.arrow([(ops.x1, ops.cy), (api.x0, ops.cy)], "GET /status", label_size=17)

    # Raft --------------------------------------------------------------------
    zone(c, 20, 276, 920, 1000, "Raft cluster  (raft.go)", "blue")
    pos = {maj[0]: (70, 364), maj[1]: (360, 364), maj[2]: (650, 364), mino[0]: (160, 794), mino[1]: (540, 794)}
    nb = {i: box(c, x, y, x + (260 if i in mino else 240), y + 100, f"Node {i}", [info[i]], kinds[i], title_size=21, line_size=17)
          for i, (x, y) in pos.items()}
    stroke, fill = PAL["gray"]
    c.rect(70, 546, 890, 712, 14, fill, stroke, 2.5)
    c.text_c(480, 568, "Network  (network.go)", 21, bold=True)
    c.text_c(480, 598, f"delay 1-3 ticks, random drops; still delivers among {{{', '.join(map(str, maj))}}}", 17,
             color=QUIET)
    c.line([(84, 624), (876, 624)], red, 3, dash=True)
    c.text_c(480, 648, f"partition: {{{', '.join(map(str, mino))}}} cannot reach {{{', '.join(map(str, maj))}}}", 18,
             color=red)
    c.text_c(480, 682, f"still delivers between {mino[0]} and {mino[1]}; messages across the split are blocked", 17,
             color=QUIET)

    lead = next(i for i in maj if status[i]["role"] == "leader")
    cand = next((i for i in mino if status[i]["role"] == "candidate"), mino[1])
    other = mino[0] if cand == mino[1] else mino[1]
    c.arrow([(nb[lead].cx, 464), (nb[lead].cx, 546)])
    c.text(nb[lead].cx + 14, 494, "AppendEntries", 17, color=QUIET)
    for f in maj:
        if f != lead:
            c.arrow([(nb[f].cx, 546), (nb[f].cx, 464)])
            c.text(nb[f].cx + 14, 494, "delivered", 17, color=QUIET)
    c.arrow([(nb[cand].cx, 794), (nb[cand].cx, 712)])
    c.text(nb[cand].cx + 14, 742, f"RequestVote (term {status[cand]['term']})", 17, color=QUIET)
    c.arrow([(nb[other].cx, 712), (nb[other].cx, 794)])
    c.text(nb[other].cx + 14, 742, "delivered", 17, color=QUIET)

    c.line([(660, api.y1), (660, 334), (44, 334), (44, 916), (nb[mino[1]].cx, 916)], purple)
    c.line([(660, 334), (nb[maj[2]].cx, 334)], purple)
    for i in maj:
        c.arrow([(nb[i].cx, 334), (nb[i].cx, 364)], color=purple)
    for i in mino:
        c.arrow([(nb[i].cx, 916), (nb[i].cx, 894)], color=purple)
    c.text(674, 246, "Status(id)", 17, color=purple)
    leader = next(i for i, s in status.items() if s["role"] == "leader")
    paragraph(c, 60, 930, f"The majority side elected node {leader} in term {status[leader]['term']}. With "
              f"CheckQuorum the old leader {old} stepped down; the minority keeps timing out and raising its "
              "term, but can never collect 3 votes.", 840)

    # Leases ------------------------------------------------------------------
    zone(c, 1070, 276, 1780, 800, "Leases + fencing  (lease.go)", "teal")
    a = box(c, 1095, 364, 1305, 454, "LeaseNode A", ["paused (GC), token 1"], "amber", title_size=20, line_size=16)
    b = box(c, 1545, 364, 1755, 454, "LeaseNode B", ["holds lease, token 2"], "green", title_size=20, line_size=16)
    ls = box(c, 1280, 506, 1570, 622, "LockService", ["Acquire / Renew / Release", "TTL 10 s, token += 1 per",
                                                     "new lease"], "teal", title_size=20, line_size=16)
    fs = box(c, 1280, 650, 1570, 786, "FencedStorage", ["remembers highest token", "token 2 write: accepted",
                                                       "token 1 write: rejected", "(UnfencedStorage accepts both)"],
             "teal", title_size=20, line_size=16)
    c.line([(api.x1, api.cy), (1425, api.cy), (1425, 334)], purple)
    c.arrow([(1425, 334), (a.cx, 334), (a.cx, a.y0)], color=purple)
    c.arrow([(1425, 334), (b.cx, 334), (b.cx, b.y0)], color=purple)
    c.text(1066, 158, "Status() of A and of B", 17, color=purple)
    c.arrow([(1235, a.y1), (1235, 564), (ls.x0, 564)], color=red, dash=True)
    c.text(1246, 472, "renew fails", 17, color=red)
    c.arrow([(1615, b.y1), (1615, 564), (ls.x1, 564)])
    c.text(1602, 472, "renew", 17, color=QUIET, anchor="r")
    c.arrow([(1115, a.y1), (1115, 718), (fs.x0, 718)], color=red)
    c.text(1128, 662, "late write,", 17, color=red)
    c.text(1128, 686, "token 1", 17, color=red)
    c.arrow([(1735, b.y1), (1735, 718), (fs.x1, 718)], color=green)
    c.text(1722, 662, "write,", 17, color=green, anchor="r")
    c.text(1722, 686, "token 2", 17, color=green, anchor="r")

    # Bully -------------------------------------------------------------------
    zone(c, 1070, 832, 1780, 1000, "Bully  (bully.go)", "gray")
    paragraph(c, 1090, 870, "ELECTION to every higher ID; no ANSWER before the timeout means 'I win'; then "
              "COORDINATOR to all. The highest live ID leads.", 670, color=INK)
    two = golden(PATTERN, "bully.json")["leaders_during_split"]
    paragraph(c, 1090, 938, f"No terms: during a partition each side elects its own leader ({two[0]} and "
              f"{two[1]}).", 680, color=red)

    # What the three share ----------------------------------------------------
    ex = box(c, 340, 1060, 1500, 1144, "Experiments (internal/scenarios)",
             ["run all three designs with fixed seeds and a fake clock; cmd/golden saves the results that this picture shows"],
             "gray", title_size=21, line_size=17)
    c.arrow([(480, ex.y0), (480, 1000)], dash=True)
    c.text(494, 1018, "RaftPartition()", 17, color=QUIET)
    c.arrow([(1425, ex.y0), (1425, 1000)], dash=True)
    c.text(1439, 1018, "Bully()", 17, color=QUIET)
    c.arrow([(995, ex.y0), (995, 760), (1070, 760)], dash=True)
    c.text_c(995, 736, "LeaseFencing()", 17, color=QUIET)
    legend(c, [("green", "current leader / lease holder"), ("amber", "stale leader"),
               ("blue", "Raft cluster, follower, candidate"), ("teal", "leases: lock service, storage"),
               ("purple", "status endpoint"), ("gray", "operator, network, bully, experiments"),
               ("arrow", "message"), ("arrow-purple", "reads status"), ("arrow-green", "accepted write"),
               ("arrow-red", "rejected write"), ("dash-red", "failed renewal, partition"),
               ("dash", "experiment runs it")])
    return c


def algorithms() -> Canvas:
    c = Canvas(1330, "Leader election: a Raft election, why timeouts are random, and fencing",
               "Every number is read from leader-election/tests/regression/golden/*.json (one tick = 10 ms "
               "with the default timing).")

    # 1. First election -------------------------------------------------------------
    fe = golden(PATTERN, "raft_first_election.json")
    zone(c, 20, 140, 880, 740, "1. Raft's first election (5 nodes, seed 1)", "blue")
    cfg = fe["config"]
    c.text(40, 176, f"timeout {cfg['election_timeout_min']}-{cfg['election_timeout_max']} ticks, "
           f"heartbeat every {cfg['heartbeat_interval']}, network delay 1-3 ticks", 17, color=QUIET)
    events = fe["first_election_events"]
    t0 = min(e["tick"] for e in events) - 2
    t1 = max(e["tick"] for e in events) + 1
    x0, step = 190, (820 - 190) / (t1 - t0)
    tx = lambda t: x0 + (t - t0) * step  # noqa: E731
    rows = {n: 240 + (n - 1) * 70 for n in range(1, 6)}
    for t in range(t0, t1 + 1):
        c.line([(tx(t), 220), (tx(t), 560)], (226, 232, 240), 1.5)
        c.text_c(tx(t), 576, str(t), 16, color=QUIET)
    c.text_c((x0 + 820) / 2, 604, "tick", 16, color=QUIET)
    for n, y in rows.items():
        c.text(40, y - 12, f"node {n}", 18, bold=True)
        c.line([(x0 - 10, y), (820, y)], (203, 208, 216), 2)
    cand = next(e for e in events if e["kind"] == "candidate")
    leader = next(e for e in events if e["kind"] == "leader")
    for e in events:
        if e["kind"] == "vote":
            c.arrow([(tx(cand["tick"]), rows[cand["node"]]), (tx(e["tick"]), rows[e["node"]])],
                    color=PAL["amber"][0], sw=2)
            c.circle(tx(e["tick"]), rows[e["node"]], 9, PAL["green"][0])
    c.circle(tx(cand["tick"]), rows[cand["node"]], 10, PAL["amber"][0])
    c.circle(tx(leader["tick"]), rows[leader["node"]], 13, WHITE, PAL["green"][0], 4)
    c.text(tx(cand["tick"]) - 12, rows[cand["node"]] + 16, "timeout: candidate", 16, anchor="r",
           color=PAL["amber"][0])
    c.text(tx(leader["tick"]) + 20, rows[leader["node"]] - 12, f"leader, term {leader['term']}", 16,
           color=PAL["green"][0], bold=True)
    y = paragraph(c, 40, 630,
                  f"Node {cand['node']}'s random timeout fired first (tick {cand['tick']}); the others were still "
                  f"waiting, so each granted its one vote for term {cand['term']} and node {leader['node']} won "
                  f"at tick {leader['tick']}.", 820)
    paragraph(c, 40, y + 4,
              f"After node {fe['first_leader']} crashed, node {fe['second_leader']} won term "
              f"{fe['second_term']} {fe['reelection_ticks']} ticks later.", 820)

    # 2. Timeout spread and message loss -------------------------------------------
    ts = golden(PATTERN, "raft_timeout_spread.json")
    ml = golden(PATTERN, "raft_message_loss.json")
    zone(c, 900, 140, 1780, 740, "2. Randomness ends split votes; loss only slows", "amber")
    c.text(920, 176, f"mean ticks to the first leader over {ts['rows'][0]['seeds']} seeds", 17, color=QUIET)
    c.text(920, 212, "Election timeout range", 18, bold=True)
    worst = max(max(r["mean_ticks_to_leader_x10"] for r in ts["rows"]),
                max(r["mean_ticks_to_leader_x10"] for r in ml["rows"]))
    bw = 430

    def hbar(y, label, value_x10, note, kind):
        c.text(940, y + 4, label, 17)
        color = QUIET if value_x10 else PAL["red"][0]
        if value_x10:
            stroke, fill = PAL[kind]
            c.rect(1110, y, 1110 + bw * value_x10 / worst, y + 28, 5, fill, stroke, 2)
        c.text(1120 + (bw * value_x10 / worst if value_x10 else 0), y + 4, note, 17, color=color)

    y = 250
    for r in ts["rows"]:
        label = f"{r['timeout_min']}-{r['timeout_max']} ticks"
        if r["elected_within_2000_ticks"] == 0:
            hbar(y, label, 0, f"no leader in {r['seeds']} runs: split vote forever", "red")
        else:
            hbar(y, label, r["mean_ticks_to_leader_x10"],
                 f"{r['mean_ticks_to_leader_x10'] / 10:.1f} ticks, term {r['mean_term_of_first_leader_x10'] / 10:.1f}",
                 "green" if r["mean_term_of_first_leader_x10"] <= 12 else "amber")
        y += 46
    c.text(920, y + 14, "Random message loss (timeout 15-30)", 18, bold=True)
    y += 52
    for r in ml["rows"]:
        hbar(y, f"{r['drop_permille'] / 10:.0f}% dropped", r["mean_ticks_to_leader_x10"],
             f"{r['mean_ticks_to_leader_x10'] / 10:.1f} ticks", "blue")
        y += 46
    twice = sum(r["terms_with_two_leaders"] for r in ml["rows"])
    paragraph(c, 920, y + 8, f"Terms with two leaders across all {len(ml['rows']) * ml['rows'][0]['seeds']} "
              f"runs: {twice}. Loss delays elections; one vote per term keeps them safe.", 840)

    # 3. Lease + fencing timeline ---------------------------------------------------
    lf = golden(PATTERN, "lease_fencing.json")
    zone(c, 20, 760, 1180, 1240, "3. A paused leader's late write, with and without fencing", "purple")
    ttl = lf["ttl_s"]
    c.text(40, 796, f"lease TTL {ttl} s; lease_fencing.json", 17, color=QUIET)
    tl = lf["fenced"]["timeline"]
    end = max(e["t_s"] for e in tl) + 2
    gx0, gx1 = 170, 1150
    sx = lambda t: gx0 + (gx1 - gx0) * t / end  # noqa: E731
    for t in range(0, end + 1, 2):
        c.line([(sx(t), 830), (sx(t), 1010)], (226, 232, 240), 1.5)
        c.text_c(sx(t), 1022, f"{t}s", 15, color=QUIET)
    renew = next(e["t_s"] for e in tl if e["what"].startswith("A renews"))
    pause = next(e["t_s"] for e in tl if "pauses" in e["what"])
    b_gets = next(e["t_s"] for e in tl if e["what"].startswith("B acquires"))
    wake = next(e["t_s"] for e in tl if "late" in e["what"])
    rows = {"A": 860, "B": 950}
    for who, y in rows.items():
        c.text(40, y + 4, f"node {who}", 18, bold=True)
    stroke, fill = PAL["green"]
    c.rect(sx(0), rows["A"], sx(renew + ttl), rows["A"] + 30, 6, fill, stroke, 2)
    c.text(sx(0) + 8, rows["A"] + 4, f"lease, token {lf['fenced']['a_token']}", 16)
    stroke, fill = PAL["red"]
    c.rect(sx(pause), rows["A"] + 36, sx(wake), rows["A"] + 62, 6, fill, stroke, 2)
    c.text_c((sx(pause) + sx(wake)) / 2, rows["A"] + 49, "GC pause: A is frozen", 15, color=PAL["red"][0])
    stroke, fill = PAL["green"]
    c.rect(sx(b_gets), rows["B"], sx(end), rows["B"] + 30, 6, fill, stroke, 2)
    c.text(sx(b_gets) + 8, rows["B"] + 4, f"lease, token {lf['fenced']['b_token']}", 16)
    c.line([(sx(renew + ttl), 830), (sx(renew + ttl), 1010)], PAL["red"][0], 2, dash=True)
    c.text(sx(renew + ttl) - 6, 990, "A's lease ends", 15, anchor="r", color=PAL["red"][0], bg=WHITE)

    y = 1062
    for label, run in (("Unfenced storage", lf["unfenced"]), ("Fenced storage", lf["fenced"])):
        c.text(40, y + 6, label, 18, bold=True)
        x = 230
        for w in run["writes"]:
            ok = w["accepted"]
            late = "late" in w["value"]
            kind = ("red" if late else "green") if ok else "teal"
            text = f"{w['writer']} t{w['token']}: {w['value'].split(' ')[0]} {'kept' if ok else 'REJECTED'}"
            b = chip(c, x, y, text, kind, 16, h=32)
            x = b.x1 + 12
        c.text(x + 6, y + 6, f"final: {run['final_value']}", 17, bold=True,
               color=PAL["red"][0] if "late" in run["final_value"] else PAL["green"][0])
        y += 52
    paragraph(c, 40, y + 4, f"A decided to write at {pause} s while it still held the lease; the write lands at "
              f"{wake} s, after B took over. Only the storage can see that token 1 is older than token 2.", 1120)

    # 4. Partitions -----------------------------------------------------------------
    rp = golden(PATTERN, "raft_partition.json")
    bully = golden(PATTERN, "bully.json")
    zone(c, 1200, 760, 1780, 1240, "4. The same split, three outcomes", "red")
    w, wo = rp["with_check_quorum"], rp["without_check_quorum"]
    c.text(1220, 796, f"leader {w['old_leader']} and one follower cut off from the other three", 17,
           color=QUIET)
    y = 840

    def leaders_line(title, leaders, kind):
        nonlocal y
        c.text(1220, y, title, 18, bold=True)
        y += 34
        x = 1240
        for node, term in sorted(leaders.items(), key=lambda kv: -kv[1]):
            b = chip(c, x, y, f"node {node}, term {term}", kind if len(leaders) == 1 else "amber", 16, h=30)
            x = b.x1 + 12
        y += 52

    leaders_line("Raft with CheckQuorum", w["leaders_during_split"], "green")
    leaders_line("Raft without CheckQuorum", wo["leaders_during_split"], "green")
    c.text(1220, y, "Bully (no terms)", 18, bold=True)
    y += 34
    x = 1240
    for node in bully["leaders_during_split"]:
        b = chip(c, x, y, f"node {node}", "red", 16, h=30)
        x = b.x1 + 12
    y += 52
    y = paragraph(c, 1220, y, "A stale Raft leader can still believe it leads, but without a majority it "
                  "commits nothing, and after the heal the higher term deposes it. Bully has nothing to compare.", 540)
    terms = sorted(w["leaders_by_term"], key=int)
    paragraph(c, 1220, y + 4, f"With CheckQuorum, terms {', '.join(terms[:-1])} and {terms[-1]} each had exactly "
              "one leader across split and heal.", 540)
    legend(c, [("green", "leader / accepted"), ("amber", "candidate / stale"), ("blue", "lossy network"),
               ("red", "problem"), ("teal", "fenced off (good)"), ("arrow", "RequestVote")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

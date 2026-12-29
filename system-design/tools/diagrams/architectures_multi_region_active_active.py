"""Diagrams of system-design/architectures/multi-region-active-active (Rust): architecture, algorithms, scaling.

architecture: three regions (ap-south, eu-west, us-east) that each take reads and writes, the geo
              router in front of them, asynchronous replication between them, and the layer that
              keeps answers correct: conflict handling, session tokens, home regions, usernames.
algorithms:   (1) LWW on HLC, CRDTs and home regions compared; (2) read-your-writes with a session
              token while requests bounce between regions; (3) globally unique usernames;
              (4) replication lag, backlog and Merkle anti-entropy.
scaling:      (1) availability through a 20 s us-east outage; (2) local vs cross-region latency;
              (3) detection, failover, RPO and RTO; (4) N+1 capacity, bandwidth cost, rebalancing.

Every number drawn is read from architectures/multi-region-active-active/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "architectures/multi-region-active-active"

GRID = (226, 230, 236)
REGIONS = ["ap-south", "eu-west", "us-east"]
REGION_KIND = {"ap-south": "amber", "eu-west": "teal", "us-east": "blue"}
LOCATIONS = ["india", "europe", "us"]
STRATEGY_KIND = {"lww": "red", "crdt": "green", "home": "purple"}
STRATEGY_NAME = {"lww": "LWW on HLC", "crdt": "CRDT", "home": "home region"}


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 1.8)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _log(a0, a1, p0, p1):
    return lambda v: p0 + (p1 - p0) * (math.log10(v) - math.log10(a0)) / (math.log10(a1) - math.log10(a0))


def _n(v):
    if isinstance(v, float) and v.is_integer():
        v = int(v)
    return f"{v:,}"


def _ms(v):
    return f"{v:,.0f} ms" if v >= 100 else f"{v:g} ms"


def _cfg(lt, prefix):
    return [x for x in lt["configs"] if x["name"].startswith(prefix)][0]


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    r = _g("routing")
    rtt = {(x["a"], x["b"]): x["rtt_ms"] for x in r["region_rtt"]}
    crash = r["us_east_crash_seen_from_us"]
    c = Canvas(1418, "Multi-region active-active: every region takes reads and writes",
               "architectures/multi-region-active-active/ (Rust, standard library). Writes are acknowledged "
               "locally and replicated asynchronously.")
    zx = [20, 640, 1260]
    zw = 520
    # Clients and the router strip.
    router = box(c, 20, 265, 1780, 385, "Geo router: one DNS answer per client (router.rs)",
                 ["policy latency (nearest healthy region) or failover (fixed primary); drain; readiness gate after "
                  "catch-up",
                  f"health probe every {crash['probe_interval_ms'] // 1000} s, {crash['fail_after_probes']} failures "
                  f"mark a region down, {crash['ok_after_probes']} successes mark it up; "
                  f"DNS TTL {crash['dns_ttl_ms'] / 1000:g} s"], "purple", title_size=20, line_size=17)
    for i, loc in enumerate(LOCATIONS):
        cr = r["client_rtt"][i]["rtt_ms"]
        b = box(c, zx[i] + 40, 130, zx[i] + zw - 40, 215, f"clients in {loc}",
                [" / ".join(f"{reg} {cr[reg]:g}" for reg in REGIONS) + " ms RTT"], "gray", title_size=19,
                line_size=16)
        c.arrow([(b.cx, b.y1), (b.cx, router.y0)])

    # Regions: a request goes down the column, the log ships sideways.
    logs = []
    for i, reg in enumerate(REGIONS):
        kind, x0, x1 = REGION_KIND[reg], zx[i] + 20, zx[i] + zw - 20
        zone(c, zx[i], 470, zx[i] + zw, 972, f"{reg}: reads and writes", kind, size=19)
        http = box(c, x0, 515, x1, 625, "HTTP service", ["/kv, /counters, /sets, /usernames, /metrics",
                                                         "session token in and out, JSON log"], kind, title_size=19, line_size=16)
        store = box(c, x0, 685, x0 + 215, 805, "Store", ["LWW register on HLC", "PN-counter, OR-set",
                                                         "version vector applied"], kind, title_size=19, line_size=16)
        tree = box(c, x1 - 185, 685, x1, 805, "Merkle tree", ["1,024 leaf buckets", "after a truncated",
                                                              "log or a failover"], kind, title_size=19,
                   line_size=16)
        log = box(c, x0, 865, x1, 952, "Replication log", ["one log per origin, seqs; 5 ms batches, window,",
                                                           "go-back-N retransmit"], kind, title_size=19, line_size=16)
        near = r["client_rtt"][i]["rtt_ms"][reg]
        c.arrow([(zx[i] + 400, router.y1), (zx[i] + 400, http.y0)], f"nearest: {near:g} ms RTT",
                at=(zx[i] + 400, 427), label_size=17)
        c.arrow([(store.cx, http.y1), (store.cx, store.y0)])
        c.arrow([(store.x1, store.cy), (tree.x0, store.cy)])
        c.text_c((store.x1 + tree.x0) / 2, store.cy - 18, "hash", 17, color=QUIET)
        c.arrow([(store.cx, store.y1), (store.cx, log.y0)], both=True)
        c.text(store.cx + 16, 825, "append own writes, apply peers' writes", 17, color=QUIET)
        logs.append(log)

    # The rules that run in every region.
    zone(c, 85, 1035, 1715, 1270, "What keeps answers right when every region writes (geo.rs, session.rs, "
                                  "directory.rs)", "green", size=19)
    mech = [
        ("Conflicts", ["LWW on a hybrid logical", "clock, or CRDT counters", "and OR-sets, or a home",
                       "region per key"]),
        ("Session token", ["a version vector the", "client sends back; a read", "waits up to 250 ms,",
                           "then forwards"]),
        ("Home directory", ["groups user:, uname:,", "shard:; safe move =", "fence, drain, flip;", "failover: 2 of 3 agree"]),
        ("Usernames", ["local claim, a single", "home, or a majority of", "the 3 regions", "(no double owners)"]),
        ("Failure handling", ["evacuate and fail back;", "crash, partition, split", "brain; backlog and",
                              "catch-up"]),
    ]
    for i, (title, lines) in enumerate(mech):
        x0 = 105 + i * 322
        box(c, x0, 1080, x0 + 302, 1225, title, lines, "green", title_size=19, line_size=16)
    c.text(105, 1236, "Virtual clock and seeded RNG (sim.rs, rng.rs): every scenario and the load test replay "
                      "exactly; the HTTP service drives the same engine, without the simulation's worker queues and "
                      "shedding.", 16, color=QUIET)
    for i in range(3):
        cx = zx[i] + zw / 2
        c.arrow([(cx, 1035), (cx, 972)], color=PAL["green"][0], dash=True)

    # Replication links, log to log.
    for a, b in [(0, 1), (1, 2)]:
        x = (logs[a].x1 + logs[b].x0) / 2
        c.arrow([(logs[a].x1, 908), (logs[b].x0, 908)], dash=True, both=True)
        c.text_c(x, 858, "RTT", 17, color=QUIET)
        c.text_c(x, 881, _ms(rtt[(REGIONS[a], REGIONS[b])]), 17, bold=True)
    c.arrow([(56, logs[0].y1), (56, 1303), (1744, 1303), (1744, logs[2].y1)],
            f"ap-south to us-east: {_ms(rtt[('ap-south', 'us-east')])} RTT, async log shipping "
            "(FIFO links, configurable latency, loss and partitions)", at=(900, 1303), dash=True, both=True,
            label_size=17)
    legend(c, [("amber", "ap-south"), ("teal", "eu-west"), ("blue", "us-east"), ("purple", "geo router"),
               ("green", "rule in every region"), ("gray", "client"), ("arrow", "request or call"),
               ("dash", "replication"), ("dash-green", "applies to")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _conflict_panel(c: Canvas) -> None:
    g = _g("conflicts")
    zone(c, 20, 130, 890, 700, "1. Conflict handling compared (conflicts.json)", "red")
    _para(c, 40, 166, "150 concurrent likes from 3 regions; an OR-set edited on 3 sides; then us-east cut off "
                      "for 5 s while both sides keep writing.", 830, 15, step=21)
    y = 230
    cols = [(40, "strategy", "l"), (380, "likes lost", "r"), (530, "split-brain lost", "r"),
            (680, "set adds lost", "r"), (870, "cut-off side up", "r")]
    for x, h, anchor in cols:
        c.text(x, y, h, 14, bold=True, anchor=anchor)
    for row in g["comparison"]:
        y += 32
        kind = STRATEGY_KIND[row["strategy"]]
        c.line([(40, y + 9), (62, y + 9)], PAL[kind][0], 4)
        c.text(70, y, STRATEGY_NAME[row["strategy"]], 14)
        vals = [row["lost_increments_concurrent"], row["lost_increments_split_brain"], row["set_adds_missing"]]
        for (x, _, _), v in zip(cols[1:], vals):
            c.text(x, y, f"{v}", 14, anchor="r", color=PAL["red"][0] if v else QUIET)
        avail = row["minority_side_availability_pct"]
        c.text(870, y, f"{avail:g}%", 14, anchor="r", color=PAL["red"][0] if avail < 50 else QUIET)
    y += 50
    c.text(40, y, "Write p50 by client location (home region of the counter: ap-south)", 14, bold=True)
    y += 28
    for row in g["comparison"]:
        if row["strategy"] == "crdt":
            continue
        name = "LWW or CRDT" if row["strategy"] == "lww" else "home region"
        kind = "green" if row["strategy"] == "lww" else "purple"
        c.text(40, y, name, 14, bold=True)
        for loc, v in zip(LOCATIONS, row["write_p50_ms_by_location"]):
            c.text(240, y + 1, loc, 13, color=QUIET, anchor="r")
            _bar(c, 250, y, 2.4 * v, 18, kind, f"{v:g} ms", 13)
            y += 24
        y += 8
    sk = g["clock_skew"]
    sets = {s["strategy"]: s for s in g["sets"]}
    y += 6
    _para(c, 40, y, f"Clock skew: with us-east {sk[0]['us_east_clock_ahead_ms']} ms ahead on physical clocks, a "
                    f"write made in ap-south after reading v1 loses to v1 in every region; on the HLC it wins. "
                    f"OR-set: LWW ends as \"{sets['lww']['final']}\" ({len(sets['lww']['acknowledged_adds_missing'])} "
                    f"acknowledged adds gone), the CRDT and the home region end as \"{sets['crdt']['final']}\".",
          830, 14, step=19)


def _session_panel(c: Canvas) -> None:
    s = _g("sessions")
    zone(c, 910, 130, 1780, 700, "2. Read-your-writes across regions (sessions.json)", "green")
    _para(c, 930, 166, f"The client keeps a session token: the version vector of what it wrote or read "
                       f"({s['token_bytes']} bytes, e.g. {s['bounce']['token_after_write']}). A region that is "
                       f"behind waits up to {s['session_wait_limit_ms']:g} ms, then forwards to a region that has "
                       "caught up.", 830, 15, step=21)
    y = 270
    c.text(930, y, "case", 14, bold=True)
    c.text(1190, y, "without a token", 14, bold=True)
    c.text(1450, y, "with the token", 14, bold=True)
    b = s["bounce"]
    m = s["monotonic_reads"]
    rows = [
        (["write in europe,", "read from the us"],
         (f"{b['read_from_us_without_token']['outcome'].replace('_', ' ')}, "
          f"{b['read_from_us_without_token']['latency_ms']:g} ms", "red"),
         (f"{b['read_from_us_with_token']['value']} after a {b['read_from_us_with_token']['session_wait_ms']:g} ms "
          "wait", "green")),
        (["read v2 in europe,", "then read in india"],
         (f"{m['then_india_without_token']['value']}: back in time", "red"),
         (f"{m['then_india_with_token']['value']} after a {m['then_india_with_token']['session_wait_ms']:g} ms "
          "wait", "green")),
        (["eu-west / us-east link", "cut, read from the us"],
         (f"{s['eu_west_us_east_link_cut_without_token']['outcome'].replace('_', ' ')}, "
          f"{s['eu_west_us_east_link_cut_without_token']['latency_ms']:g} ms", "red"),
         (f"forwarded to {s['eu_west_us_east_link_cut']['executed_at']}, "
          f"{s['eu_west_us_east_link_cut']['latency_ms']:g} ms", "green")),
        (["writer region cut off,", "read from the us"],
         (f"stale {s['writer_region_cut_off_without_token']['value']}, "
          f"{s['writer_region_cut_off_without_token']['latency_ms']:g} ms", "amber"),
         (f"timeout after {s['writer_region_cut_off_with_token']['latency_ms']:,.0f} ms", "amber")),
        (["after the link heals"],
         None,
         (f"{s['after_heal']['value']}, {s['after_heal']['latency_ms']:g} ms, local", "green")),
    ]
    y += 34
    for label, plain, tok in rows:
        for k, line in enumerate(label):
            c.text(930, y + k * 19, line, 13)
        if plain:
            chip(c, 1190, y, plain[0], plain[1], size=12, h=24, pad=7)
        else:
            c.text(1190, y + 4, "same as with the token", 12, color=QUIET)
        chip(c, 1450, y, tok[0], tok[1], size=12, h=24, pad=7)
        y += 19 * len(label) + 26
    y += 6
    _para(c, 930, y, "The token turns a silent stale read into a short wait, a cross-region forward, or an honest "
                     "timeout when the only region with the write is unreachable (consistency over availability "
                     "for that one session). Without it, reads are local and may go back in time.", 830, 14,
          step=19)


def _uniqueness_panel(c: Canvas) -> None:
    u = _g("uniqueness")
    zone(c, 20, 720, 890, 1170, "3. Globally unique usernames (uniqueness.json)", "amber")
    _para(c, 40, 756, "asha (india) and ben (us) claim \"neo\" at the same moment. Then 30 claims from "
                      "india with us-east down, and 30 from the us with us-east cut off from the others.", 830, 15, step=21)
    y = 820
    cols = [(40, "mode", "l"), (330, "p50 india / europe / us", "r"), (480, "told yes", "r"),
            (620, "lost it later", "r"), (750, "us-east down", "r"), (870, "us-east cut off", "r")]
    for x, h, anchor in cols:
        c.text(x, y, h, 13, bold=True, anchor=anchor)
    for m in u["modes"]:
        y += 34
        lat = " / ".join(f"{x['p50_ms']:.0f}" for x in m["claim_latency"]) + " ms"
        bad = m["users_told_yes_who_lost_the_name"]
        kind = "red" if bad else "green"
        c.line([(40, y + 9), (62, y + 9)], PAL[kind][0], 4)
        c.text(70, y, m["mode"], 14)
        vals = [lat, str(len(m["users_told_yes"])), str(bad), m["us_east_down_claims_from_india_ok"],
                m["us_east_cut_off_claims_from_us_ok"]]
        for (x, _, _), v in zip(cols[1:], vals):
            red = (x == 620 and v != "0")
            c.text(x, y, v, 14, anchor="r", color=PAL["red"][0] if red else QUIET)
    local, single, maj = u["modes"]
    y += 54
    _para(c, 40, y, f"A local claim answers in about {local['claim_latency'][0]['p50_ms']:.0f} ms and works when "
                    f"cut off, but both users were told yes and {local['users_told_yes_who_lost_the_name']} lost the "
                    f"name once the regions compared notes: uniqueness needs coordination. A single home per name "
                    f"(by hash) sends most claims across the ocean, and names homed on a down region cannot be "
                    f"claimed ({single['us_east_down_claims_from_india_ok']} from india with us-east down; "
                    f"{single['us_east_cut_off_claims_from_us_ok']} from the cut-off us side). A majority (2 of 3) "
                    f"survives any one region down "
                    f"({maj['us_east_down_claims_from_india_ok']}), and the cut-off minority correctly refuses "
                    f"({maj['us_east_cut_off_claims_from_us_ok']} after "
                    f"{maj['us_east_cut_off_claim_latency_ms']:,.0f} ms timeouts).", 830, 14, step=19)


def _replication_panel(c: Canvas) -> None:
    g = _g("replication")
    zone(c, 910, 720, 1780, 1170, "4. Replication lag, backlog and Merkle repair (replication.json)", "blue")
    _para(c, 930, 756, f"{_n(g['steady']['writes'])} writes over 3 regions. Lag = write acknowledged to applied "
                       "in the other region (log scale; bar p50, dot p99).", 830, 15, step=21)
    x0, x1 = 1230, 1650
    xp = _log(50, 3000, x0, x1)
    y = 820
    for v in [50, 100, 250, 500, 1000, 3000]:
        c.line([(xp(v), y), (xp(v), y + 4 * 32)], GRID, 1.2)
        c.text(xp(v), y + 4 * 32 + 4, f"{v:,}", 12, color=QUIET, anchor="m")
    rows = [("steady", g["steady"], "green"), ("5% loss, RTO 1 s", g["lossy_links_5pct"], "red"),
            ("5% loss, RTO 250 ms", g["lossy_links_5pct_rto_250ms"], "amber"),
            ("links reorder", g["non_fifo_links"], "blue")]
    for label, run, kind in rows:
        stroke, fill = PAL[kind]
        c.text(930, y + 1, label, 13)
        c.rect(x0, y + 2, xp(run["lag_p50_ms"]), y + 18, 3, fill, stroke, 1.4)
        c.line([(xp(run["lag_p50_ms"]), y + 10), (xp(run["lag_p99_ms"]), y + 10)], stroke, 2)
        c.circle(xp(run["lag_p99_ms"]), y + 10, 4, stroke)
        c.text(1660, y + 1, f"{run['lag_p50_ms']:.0f} / {run['lag_p99_ms']:,.0f}", 12, color=QUIET)
        y += 32
    y += 30
    p = g["partition_10s"]
    pc = g["partition_10s_log_cap_500"]
    y = _para(c, 930, y, f"A {p['partition_s']} s partition: the backlog grows to {p['backlog_at_heal']} entries each "
                         f"way and drains {p['catch_up_ms']:g} ms after this heal, up to 1 s later if the "
                         f"retransmit timer has just started. With the log capped at "
                         f"{pc['log_cap']} entries the gap cannot be replayed: {pc['anti_entropy_runs']} anti-entropy "
                         f"runs send {_n(pc['anti_entropy']['keys_sent'])} keys instead of "
                         f"{_n(pc['anti_entropy']['keys_a_full_copy_would_send'])}.", 830, 14, step=19)
    mk = g["merkle"]
    y += 6
    c.text(930, y, f"Merkle compare, {_n(mk['keys_per_region'])} keys per region, {mk['keys_differing']} differ:", 14,
           bold=True)
    y += 26
    xk = _log(1, 40000, 1130, 1600)
    for label, v, kind in [("full copy", mk["full_compare_would_send_keys"], "red"),
                           ("Merkle", mk["keys_sent"], "green"), ("differing", mk["keys_differing"], "gray")]:
        c.text(930, y + 1, label, 13)
        _bar(c, 1030, y, 20 + (xk(v) - 1130), 18, kind, f"{_n(v)} keys", 12)
        y += 24
    _para(c, 930, y + 4, f"{mk['node_comparisons']} hash comparisons in {mk['round_trips']} round trips "
                         f"({_n(round(mk['duration_ms']))} ms at {mk['rtt_ap_south_eu_west_ms']:g} ms RTT).", 830, 13,
          step=18)


def algorithms() -> Canvas:
    c = Canvas(1260, "Conflicts, sessions, usernames and repair, measured",
               "Every number is read from architectures/multi-region-active-active/tests/regression/golden/ "
               "(scripted operations on a virtual clock).")
    _conflict_panel(c)
    _session_panel(c)
    _uniqueness_panel(c)
    _replication_panel(c)
    legend(c, [("red", "LWW / data lost / slow or costly"), ("green", "CRDT / correct"), ("purple", "home region"),
               ("amber", "trade-off"), ("blue", "replication"), ("gray", "keys that differ")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
CONFIG_KIND = {"LWW": "red", "CRDT, N+1": "green", "Home": "purple", "CRDT, N ": "amber"}


def _config_kind(name):
    for k, v in CONFIG_KIND.items():
        if name.startswith(k):
            return v
    return "gray"


def _availability_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    w = lt["workload"]
    o = w["outage"]
    zone(c, 20, 130, 890, 730, "1. Availability through a us-east outage (loadtest.json)", "blue")
    _para(c, 40, 166, f"{w['rate_per_s']:g} requests/s for {w['duration_ms'] / 1000:g} s from india, europe and the "
                      f"us ({', '.join(f'{x * 100:.0f}%' for x in w['share'])}), {w['users']:,} users, "
                      f"us-east down from {o['start_ms'] / 1000:g} s to {o['end_ms'] / 1000:g} s. Share of "
                      "requests answered (axis starts at 85%).", 830, 15, step=21)
    x0 = 330

    def xp(v):
        return x0 + (v - 85) * 30

    y = 252
    for v in [85, 90, 95, 100]:
        c.line([(xp(v), y - 6), (xp(v), y + 4 * 116 - 20)], GRID, 1.2)
        c.text(xp(v), y + 4 * 116 - 16, f"{v}%", 12, color=QUIET, anchor="m")
    for cfg in lt["configs"]:
        kind = _config_kind(cfg["name"])
        c.text(40, y, cfg["name"], 14, bold=True)
        y += 22
        for key, label in [("during_outage", "during the outage"), ("during_outage_us_clients", "us clients, outage"),
                           ("after", "after recovery")]:
            v = cfg[key]["pct"]
            c.text(60, y + 1, label, 13, color=QUIET)
            _bar(c, x0, y, xp(v) - x0, 16, kind, f"{v:g}%", 12)
            y += 22
        y += 28


def _latency_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    lww = _cfg(lt, "LWW")
    zone(c, 910, 130, 1780, 730, "2. Latency: local vs cross-region (loadtest.json)", "teal")
    _para(c, 930, 166, "Simulated client latency, log scale; bar p50, tick p95, dot p99. Local = served by the "
                       "client's nearest region; remote = failed over, forwarded or routed elsewhere.", 830, 15,
          step=21)
    x0, x1 = 1220, 1640
    xp = _log(5, 1000, x0, x1)
    y = 260
    rows = [("local (LWW, N+1)", lww["local"], "red"), ("remote (LWW, N+1)", lww["remote"], "red")]
    rows += [(f"all: {cfg['name']}", cfg["latency"], _config_kind(cfg["name"])) for cfg in lt["configs"]]
    for v in [5, 10, 20, 50, 100, 200, 500, 1000]:
        c.line([(xp(v), y - 6), (xp(v), y + len(rows) * 40 - 8)], GRID, 1.2)
        c.text(xp(v), y + len(rows) * 40 - 4, f"{v:,}", 12, color=QUIET, anchor="m")
    for label, lat, kind in rows:
        stroke, fill = PAL[kind]
        for k, line in enumerate(wrap(label, 13, 280)):
            c.text(930, y - 2 + k * 17, line, 13)
        c.rect(x0, y, xp(lat["p50_ms"]), y + 16, 3, fill, stroke, 1.4)
        c.line([(xp(lat["p50_ms"]), y + 8), (xp(lat["p99_ms"]), y + 8)], stroke, 2)
        c.line([(xp(lat["p95_ms"]), y + 2), (xp(lat["p95_ms"]), y + 14)], stroke, 2)
        c.circle(xp(lat["p99_ms"]), y + 8, 4, stroke)
        c.text(1650, y, f"{lat['p50_ms']:.0f} / {lat['p95_ms']:.0f} / {lat['p99_ms']:.0f}", 12, color=QUIET)
        y += 40
    y += 26
    _para(c, 930, y, f"{_n(lww['local']['count'])} local and {_n(lww['remote']['count'])} remote requests. The "
                     "remote tail is the outage: requests that paid a connect timeout until the health check "
                     "pulled us-east and the cached DNS answer expired, then the 80 ms trip to eu-west. A home region pays the trip on every write "
                     "away from home; no headroom (N capacity) adds queueing.", 830, 14, step=19)


def _failover_panel(c: Canvas) -> None:
    r = _g("routing")["us_east_crash_seen_from_us"]
    f = _g("failover")
    lt = _g("loadtest")
    zone(c, 20, 750, 1210, 1150, "3. Detection, failover, RPO and RTO (routing.json, failover.json)", "purple")
    c.text(40, 786, "us-east crashes at 0 s; requests from the us over 20 s (where they ran, simulated latency):",
           15, bold=True)
    x0, x1 = 120, 1170

    def xp(t):
        return x0 + (x1 - x0) * t / 20000

    y = 830
    for t in range(0, 20001, 5000):
        c.line([(xp(t), y - 4), (xp(t), y + 70)], GRID, 1.2)
        c.text(xp(t), y + 74, f"{t // 1000} s", 12, color=QUIET, anchor="m")
    c.text(40, y + 8, "served", 13, color=QUIET)
    for seg in r["timeline"]:
        kind = REGION_KIND[seg["region"]]
        stroke, fill = PAL[kind]
        c.rect(xp(seg["from_ms"]), y, xp(seg["to_ms"]), y + 30, 4, fill, stroke, 1.6)
        lo, hi = seg["latency_ms"]
        txt = f"{seg['region']}, {lo:.0f} to {hi:.0f} ms"
        c.text((xp(seg["from_ms"]) + xp(seg["to_ms"])) / 2, y + 7, txt, 12, anchor="m")
    marks = [(0, "crash"), (r["health_check_marked_down_ms"], "marked down"), (r["recover_at_ms"], "recovers"),
             (r["health_check_marked_up_ms"], "marked up")]
    for t, label in marks:
        c.line([(xp(t), y + 30), (xp(t), y + 46)], PAL["red"][0], 2)
        c.text(xp(t) + (4 if t == 0 else 0), y + 48, label, 12, color=PAL["red"][0], anchor="l" if t == 0 else "m")
    y += 110
    y = _para(c, 40, y, f"Until the DNS answer cached before the crash expires, us requests try us-east, pay a "
                        f"{r['connect_timeout_ms']:g} ms connect timeout and retry on eu-west: routing RTO "
                        f"{_n(round(r['routing_rto_ms']))} ms. After recovery they return only once the region is "
                        f"marked up and the TTL runs out.", 1150, 14, step=19)
    up = f["unplanned_crash"]
    pe = f["planned_evacuation"]
    hf = f["home_failover"]
    lww = _cfg(lt, "LWW")
    y += 12
    cols = [(40, "event", "l"), (560, "detected", "r"), (700, "RTO", "r"), (840, "RPO", "r"), (1180, "notes", "r")]
    for x, h, anchor in cols:
        c.text(x, y, h, 13, bold=True, anchor=anchor)
    rows = [
        ("planned evacuation of us-east", "n/a", f"{_n(pe['rto_ms'])} ms", f"{pe['rpo_ms']:g} ms",
         f"{pe['writes']} writes, {pe['failed_writes']} failed, {_n(pe['evacuation_ms'])} ms"),
        ("partition 1 s, then crash", f"{_n(up['detected_after_ms'])} ms", f"{_n(up['routing_rto_ms'])} ms",
         f"{up['rpo_if_region_lost_ms']:,.0f} ms", f"{up['stranded_after_in_flight_landed']} writes stranded"),
        ("home region fails over", f"{_n(round(hf['failover_after_ms']))} ms", "same",
         f"{hf['rpo_ms']:,.0f} ms", f"{hf['acknowledged_writes_fenced']} acknowledged write fenced"),
        ("load test outage (LWW)", f"{_n(lww['detect_ms'])} ms", f"{_n(round(lww['routing_rto_ms']))} ms",
         f"{lww['failover_rpo_ms']:g} ms", f"catch-up {lww['catch_up_ms']:g} ms"),
    ]
    for row in rows:
        y += 26
        for (x, _, anchor), v in zip(cols, row):
            c.text(x, y, v, 13, anchor=anchor, color=QUIET if x > 40 else (31, 41, 55))


def _capacity_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    cap = lt["capacity"]
    part = _g("failover")["partitioning"]
    zone(c, 1230, 750, 1780, 1150, "4. Capacity and cost (loadtest.json)", "green")
    y = 786
    _para(c, 1250, y, f"{_n(int(cap['peak_rps']))} requests/s at peak, {_n(int(cap['node_rps']))} per node, "
                      f"{cap['target_utilisation'] * 100:.0f}% target utilisation. Nodes per region:", 510, 14,
          step=19)
    y = 840
    for reg in cap["regions"]:
        c.text(1250, y + 1, reg["region"], 13, bold=True)
        _bar(c, 1340, y, 1.6 * reg["nodes_sized_n"], 16, "gray", f"N: {reg['nodes_sized_n']}", 12)
        y += 20
        _bar(c, 1340, y, 1.6 * reg["nodes_sized_n_plus_1"], 16, "green", f"N+1: {reg['nodes_sized_n_plus_1']}", 12)
        y += 28
    y += 4
    y = _para(c, 1250, y, f"{cap['total_nodes_n']} nodes become {cap['total_nodes_n_plus_1']} "
                          f"(+{cap['extra_for_n_plus_1_pct']:g}%) so either big region can absorb the other. Without "
                          f"headroom the load test shed {_n(_cfg(lt, 'CRDT, N ')['shed'])} requests.", 510, 13,
              step=18)
    y += 8
    y = _para(c, 1250, y, f"Replication: {_n(int(cap['writes_per_s']))} writes/s x "
                          f"{cap['replication_bytes_per_s'] / cap['writes_per_s'] / 2:,.0f} bytes x 2 peers = "
                          f"{cap['replication_bytes_per_s'] / 1e6:g} MB/s at peak; at the average (peak / 3) "
                          f"{_n(int(cap['replication_gb_per_month']))} GB a month, about "
                          f"${cap['replication_dollars_per_month']:,.2f} at ${cap['dollars_per_gb']:g}/GB.", 510, 13,
              step=18)
    y += 8
    homed = part["users_homed"]
    _para(c, 1250, y, f"{_n(part['users'])} users homed {' / '.join(_n(homed[x]) for x in REGIONS)}; "
                      f"{part['rebalance']['moves_completed']} moved to eu-west, p50 "
                      f"{part['rebalance']['move_p50_ms']:g} ms each.", 510, 13, step=18)


def scaling() -> Canvas:
    lt = _g("loadtest")
    w = lt["workload"]
    c = Canvas(1230, "Three regions through an outage, and what N+1 costs",
               f"Virtual clock, seed {w['seed']}, 4 configurations of the same workload (loadtest.json, failover.json, "
               "routing.json).")
    _availability_panel(c)
    _latency_panel(c)
    _failover_panel(c)
    _capacity_panel(c)
    legend(c, [("red", "LWW / outage event"), ("green", "CRDT, N+1 / N+1 nodes"), ("purple", "home region"),
               ("amber", "CRDT, N (no headroom)"), ("gray", "N nodes"), ("teal", "eu-west"), ("blue", "us-east")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

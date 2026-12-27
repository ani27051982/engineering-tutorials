"""Diagrams of system-design/patterns/strangler-fig (Node.js): architecture, algorithms, scaling.

Every number drawn is read from
patterns/strangler-fig/tests/regression/golden/*.json, so the images show
what the lesson code produced: routing decisions and sticky buckets, the
shadow diff and its side effects, backfill and CDC races, dual writes
against CDC, the two cutover strategies, the staged rollout simulation
with burn-rate rollback, partitioned CDC and the capacity plan.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "patterns/strangler-fig"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=15, color=QUIET, step=21):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _fmt(n):
    return f"{n:,}" if isinstance(n, int) else f"{n:g}"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    lt = {r["config"]: r for r in _g("load_test")["results"]}
    burn = lt["burn-rate"]
    cut = {s["strategy"]: s for s in _g("cutover")["strategies"] if s["rollbackAfterCutover"]["withReverseSync"]}
    mig = _g("migration")
    c = Canvas(1095, "Strangler fig: a facade in front of the monolith and the new services",
               "patterns/strangler-fig/ (Node.js 22, standard library). Route by route, traffic and then data move "
               "from the monolith to the new orders and customers services.")
    blue, green, purple = PAL["blue"][0], PAL["green"][0], PAL["purple"][0]

    web = box(c, 20, 150, 270, 320, "Web and mobile", ["X-User-Id, X-Tenant-Id", "Idempotency-Key",
                                                       "after a write, the next", "reads carry its LSN in", "X-Min-Lsn"],
              "gray", title_size=20, line_size=17)
    ops = box(c, 20, 350, 270, 475, "On-call and CI", ["PUT /admin/rules/:scope", "POST /admin/rollback",
                                                       "POST /admin/kill-switch"], "gray", title_size=20, line_size=17)
    ctl = box(c, 20, 520, 270, 730, "Rollout controller", ["rollout.js: 1, 10, 50,", "100% of users; watches",
                                                           "the errors of new;", "burn-rate rollback",
                                                           f"{burn['totals']['bugToRollbackSec']} s after a bad",
                                                           "deploy (simulation)"], "blue", title_size=20, line_size=17)
    met = box(c, 20, 770, 270, 945, "Metrics and logs", ["GET /metrics, JSON logs", "added latency",
                                                         f"p50 {burn['facadeAddedMs']['p50']:g} ms,",
                                                         f"p99 {burn['facadeAddedMs']['p99']:g} ms", "(simulation)"],
              "blue", title_size=20, line_size=17)

    zone(c, 330, 130, 900, 965, "Strangler facade (stateless)", "blue")
    match = box(c, 355, 175, 875, 275, "1. Match the route",
                ["GET /orders/:id, POST /orders, POST /orders/:id/cancel,", "GET /customers/:id, PUT /customers/:id"],
                "blue", title_size=19, line_size=16)
    dec = box(c, 355, 320, 875, 475, "2. Decide, on one immutable rule version",
              ["kill switch, then mode (legacy, shadow, canary, new),", "then tenant pin, then bucket hash(user, salt) mod 10,000:",
               "same user, same bucket, so once on new it stays on new", "as stages grow; a rollback is a new version (v1, v2 ...)"],
              "blue", title_size=19, line_size=16)
    rw = box(c, 355, 520, 875, 615, "3. Read-your-writes",
             ["a read for new whose X-Min-Lsn is newer than what", "CDC applied goes to legacy (reason rw_token)"],
             "blue", title_size=19, line_size=16)
    fb = box(c, 355, 660, 875, 755, "4. Send, with fallback for reads only",
             ["a GET whose new backend times out or is down is re-sent", "to legacy; a write never is (it may have charged)"],
             "blue", title_size=19, line_size=16)
    sh = box(c, 355, 800, 875, 940, "5. Shadow (after the answer, bounded)",
             ["mirror to new, compare with the diff engine,", "writes as dry-run (X-Shadow), lag counted apart;",
              "mismatches and errors are the gate for a new version"], "purple", title_size=19, line_size=16)

    zone(c, 990, 130, 1780, 315, "Legacy monolith (shrinks route by route)", "amber")
    leg = box(c, 1010, 175, 1235, 295, "Monolith app", ["orders, customers", "charges cards,", "sends mail"],
              "amber", title_size=19, line_size=16)
    ldb = box(c, 1295, 175, 1510, 295, "Legacy database", ["ORD_HDR, CUST_MST", "money as text,", "local time"],
              "amber", title_size=19, line_size=16)
    clog = box(c, 1570, 175, 1760, 295, "Change log", ["every write gets", "an LSN and a", "record version"],
               "amber", title_size=19, line_size=16)

    zone(c, 990, 400, 1780, 630, "Data migration", "green")
    vf = box(c, 1010, 445, 1235, 610, "Verify, cut over", ["checksums per range,",
                                                           f"read-only {cut['read-only']['windowMs']} ms or",
                                                           f"zero-downtime {cut['zero-downtime']['windowMs']} ms,",
                                                           "start reverse sync,", "then flip the rules"],
             "green", title_size=19, line_size=16)
    bf = box(c, 1295, 445, 1510, 610, "Backfill", ["key ranges, workers,", "paced for legacy,", "ACL, upsertIfNewer",
                                                   f"(blind writes lose {mig['backfillRace'][0]['driftKeys']}",
                                                   "keys in the race)"], "green", title_size=19, line_size=16)
    cdc = box(c, 1570, 445, 1760, 610, "CDC + ACL", ["log order,", "checkpoint,", "translate the", "model, dead-letter",
                                                     "poison rows"], "green", title_size=19, line_size=16)

    zone(c, 990, 700, 1260, 965, "New services", "teal")
    osvc = box(c, 1010, 740, 1240, 840, "orders-svc", ["ids from 5,000,000", "X-Applied-Lsn"],
               "teal", title_size=19, line_size=16)
    csvc = box(c, 1010, 855, 1240, 945, "customers-svc", ["X-Applied-Lsn", "on every answer"],
               "teal", title_size=19, line_size=16)
    st = box(c, 1330, 740, 1760, 945, "New stores", ["orders and customers, one owner each", "domain model, UTC, integer cents",
                                                     "keep the CDC checkpoint"], "teal", title_size=20, line_size=17)

    c.arrow([(web.x1, 225), (match.x0, 225)])
    for a, b in ((match, dec), (dec, rw), (rw, fb), (fb, sh)):
        c.arrow([(a.cx, a.y1), (b.cx, b.y0)])
    c.arrow([(ops.x1, 400), (dec.x0, 400)], dash=True, color=blue)
    c.arrow([(ctl.x1, 545), (300, 545), (300, 450), (dec.x0, 450)], dash=True, color=blue)
    c.arrow([(fb.x0, 707), (ctl.x1, 707)], dash=True)
    c.arrow([(330, 858), (met.x1, 858)], dash=True)
    c.arrow([(fb.x1, 685), (945, 685), (945, leg.cy), (leg.x0, leg.cy)])
    c.text(957, 347, "legacy", 17, color=QUIET)
    c.arrow([(fb.x1, 735), (990, 735)])
    c.text_c(943, 755, "new", 17, color=QUIET)
    c.arrow([(sh.x1, 870), (990, 870)], dash=True, color=purple)
    c.text_c(945, 850, "mirror", 17, color=purple)
    c.arrow([(leg.x1, leg.cy), (ldb.x0, ldb.cy)])
    c.arrow([(ldb.x1, ldb.cy), (clog.x0, clog.cy)])
    for s in (osvc, csvc):
        c.arrow([(s.x1, s.cy), (st.x0, s.cy)])
    c.arrow([(1400, ldb.y1), (1400, bf.y0)], color=green)
    c.text(1388, 330, "rows", 17, color=green, anchor="r")
    c.arrow([(clog.cx, clog.y1), (clog.cx, cdc.y0)], color=green)
    c.text(clog.cx + 12, 347, "changes", 17, color=green)
    c.arrow([(1400, bf.y1), (1400, st.y0)], color=green)
    c.arrow([(cdc.cx, cdc.y1), (cdc.cx, st.y0)], color=green)
    c.arrow([(1540, st.y0), (1540, 357), (1475, 357), (1475, ldb.y1)], color=green)
    c.text(1528, 660, "reverse", 17, color=green, anchor="r")
    c.text(1528, 682, "sync", 17, color=green, anchor="r")
    c.arrow([(1210, vf.y0), (1210, 357), (1325, 357), (1325, ldb.y1)], dash=True, color=green)
    c.arrow([(1210, vf.y1), (1210, 665), (1350, 665), (1350, st.y0)], dash=True, color=green)
    c.text(1200, 336, "compare", 17, color=green, anchor="r")
    c.arrow([(vf.x0, 460), (dec.x1, 460)], dash=True, color=blue)
    legend(c, [("gray", "outside"), ("blue", "facade"), ("purple", "shadow path"), ("amber", "legacy"),
               ("teal", "new services, stores"), ("green", "data migration"), ("arrow", "request"),
               ("arrow-green", "data copied"), ("dash-green", "compare"), ("dash-blue", "rule change"),
               ("dash-purple", "shadow request"), ("dash", "counts, errors")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _routing_panel(c: Canvas) -> None:
    r = _g("routing")
    zone(c, 20, 130, 890, 600, "1. Routing: sticky buckets and skew (routing.json)", "blue")
    c.text(40, 175, "Users kept on new when the canary grows (10,000 users)", 16, bold=True)
    y = 210
    for st in r["stickiness"]["stages"][1:3]:
        c.text(40, y + 3, f"{st['percent']}%", 15, bold=True)
        _bar(c, 100, y, 3 * st["keptFromPreviousStagePct"], 22, "green", f"same salt {st['keptFromPreviousStagePct']:g}%")
        _bar(c, 100, y + 26, 3 * st["keptIfResaltedPct"], 22, "red", f"new salt per stage {st['keptIfResaltedPct']:g}%")
        y += 66
    rnd = r["stickiness"]["randomPerRequest"]
    _bar(c, 100, y, 3 * rnd["usersWhoSawBothBackendsPct"], 22, "red",
         f"Math.random per request: {rnd['usersWhoSawBothBackendsPct']:g}% saw both backends")
    y += 46
    c.text(40, y, "1% of users is not 1% of requests (Zipf activity):", 16, bold=True)
    y += 32
    x = 40
    for t in r["trafficShare"]:
        b = chip(c, x, y, f"{t['percent']}%: {t['requestsPct']:g}% of requests", "amber", size=14, h=28, pad=8)
        x = b.x1 + 12
    y += 44
    top = r["tenantShare"][0]
    rb = r["rollback"]
    _para(c, 40, y, f"One tenant ({top['tenant']}) places {top['ordersPct']:g}% of orders, so a tenant pin is a big step. "
                    f"Rollback at {rb['atMs']} ms: {rb['sentBeforeAnsweredByNew']} requests already on new finish there, "
                    f"the next {rb['sentAfterAnsweredByLegacy']} go to legacy (rules v{rb['ruleVersionBefore']} to "
                    f"v{rb['ruleVersionAfter']}).", 830, 15, step=21)


def _shadow_panel(c: Canvas) -> None:
    s = _g("shadow")
    zone(c, 910, 130, 1780, 600, f"2. Shadow traffic on {s['rows']:,} orders (shadow.json)", "purple")
    c.text(930, 175, "Mismatch rate reported by the diff engine", 16, bold=True)
    y = 210
    for label, v, kind in [("byte for byte", s["naiveDiff"]["mismatchPct"], "red"),
                           ("with ignore rules", s["withRules"]["mismatchPct"], "amber"),
                           ("after fixing the ACL", s["afterFix"]["mismatchPct"], "green")]:
        c.text(930, y + 3, label, 14)
        _bar(c, 1110, y, 4 * v, 22, kind, f"{v:g}%")
        y += 32
    d = s["withRules"]["sample"][0]
    y = _para(c, 930, y + 4, f"What was left was real: {d['path']} {d['legacy']} against {d['new']}, a float money "
                             f"parser in the first ACL. Checksums through the fixed ACL found "
                             f"{s['aclFix']['damagedKeysFoundByChecksum']} damaged orders (through the buggy one: "
                             f"{s['aclFix']['foundWithTheSameBuggyAcl']}).", 830, 15, step=21)
    lag = s["lag"]
    y += 6
    c.text(930, y, f"{lag['changesNotYetApplied']} changes CDC has not applied yet:", 16, bold=True)
    y += 30
    chip(c, 930, y, f"lag-aware: {lag['lagAware']['lag']} lag, {lag['lagAware']['mismatch']} mismatches", "green",
         size=14, h=28, pad=8)
    chip(c, 1290, y, f"lag-blind: {lag['lagBlind']['mismatch']} mismatches", "red", size=14, h=28, pad=8)
    y += 44
    c.text(930, y, "Shadowed POST /orders, 100 orders placed:", 16, bold=True)
    y += 30
    for e in s["sideEffects"]:
        kind = "red" if e["doubleCharges"] else "green"
        chip(c, 930, y, f"writes {e['writes']}", kind, size=14, h=28, pad=8)
        c.text(1080, y + 4, f"{e['realCharges']} charges, {e['doubleCharges']} double, "
                            f"{e['phantomOrdersInNewStore']} phantom orders, {e['compared']} compared", 14, color=QUIET)
        y += 34


def _migration_panel(c: Canvas) -> None:
    m = _g("migration")
    zone(c, 20, 630, 890, 1090, "3. Moving the data (migration.json)", "green")
    c.text(40, 675, "Backfill racing 300 live updates", 16, bold=True)
    y = 708
    for b in m["backfillRace"]:
        kind = "green" if b["guarded"] else "red"
        label = "upsertIfNewer" if b["guarded"] else "blind write"
        c.text(40, y + 3, label, 14)
        _bar(c, 190, y, 30 * b["driftKeys"], 22, kind,
             f"{b['driftKeys']} keys left stale, {b['skippedAsStale']} skipped as stale")
        y += 32
    r = m["cdcReplay"]
    y += 8
    c.text(40, y, f"CDC crash after {r['readBeforeCrash']} of {r['changes']:,} changes, checkpoint at "
                  f"{r['checkpointAtCrash']}", 16, bold=True)
    y += 32
    w = 600 / r["changes"]
    c.rect(40, y, 40 + w * r["checkpointAtCrash"], y + 24, 5, PAL["green"][1], PAL["green"][0], 2)
    c.rect(40 + w * r["checkpointAtCrash"], y, 40 + w * r["readBeforeCrash"], y + 24, 5, PAL["amber"][1],
           PAL["amber"][0], 2)
    c.rect(40 + w * r["readBeforeCrash"], y, 40 + w * r["changes"], y + 24, 5, PAL["gray"][1], PAL["gray"][0], 2)
    c.text(650, y + 3, f"{r['replayedAsDuplicates']} re-read, all duplicates", 14, color=QUIET)
    y += 36
    c.text(40, y, f"drift after the restart: {r['driftKeys']} keys (at-least-once plus idempotent apply)", 14,
           color=QUIET)
    y += 40
    dv = m["dualWriteVsCdc"]
    c.text(40, y, f"Dual writes against CDC, {dv['dual-write']['updates']:,} updates by 20 writers", 16, bold=True)
    y += 32
    for name, kind in [("dual-write", "red"), ("cdc", "green")]:
        v = dv[name]
        chip(c, 40, y, name, kind, size=14, h=28, pad=8)
        c.text(160, y + 4, f"{v['secondWritesLost']} second writes lost, {v['keysDiffering']} keys differ, "
                           f"{v['checksum']['mismatchedRanges']} of {v['checksum']['ranges']} ranges flagged", 14,
               color=QUIET)
        y += 36
    cs = dv["dual-write"]["checksum"]
    _para(c, 40, y + 4, f"Checksums hashed {cs['rowsHashed']:,} rows and compared only {cs['rowsComparedOneByOne']} "
                        f"one by one (bisection), then repair left {dv['dual-write']['keysDifferingAfterRepair']} "
                        "keys different.", 830, 15, step=21)


def _cutover_panel(c: Canvas) -> None:
    cu = _g("cutover")
    cs = _g("consistency")
    zone(c, 910, 630, 1780, 1090, "4. Cutover and consistency (cutover.json, consistency.json)", "amber")
    c.text(930, 675, "300 orders over 3 s; the cutover starts at 1 s", 16, bold=True)
    y = 708
    top = max(s["windowMs"] for s in cu["strategies"])
    for s in cu["strategies"][:2]:
        kind = "amber" if s["writesRejected503"] else "green"
        c.text(930, y + 3, s["strategy"], 14, bold=True)
        _bar(c, 1080, y, 380 * s["windowMs"] / top, 22, kind, f"window {s['windowMs']} ms")
        c.text(1080, y + 28, f"{s['writesRejected503']} writes got 503, slowest write {s['writeMaxMs']:g} ms, "
                             f"{s['writesToNewAfterCutover']} went to new", 14, color=QUIET)
        y += 66
    c.text(930, y, "Rollback after the cutover: new orders found on legacy", 16, bold=True)
    y += 30
    x = 930
    for s in cu["strategies"][1:]:
        rb = s["rollbackAfterCutover"]
        b = chip(c, x, y, f"reverse sync {'on' if rb['withReverseSync'] else 'off'}: {rb['foundOnLegacy']} of "
                          f"{rb['ordersCreatedOnNew']}", "green" if rb["foundOnLegacy"] else "red", size=14, h=28, pad=8)
        x = b.x1 + 14
    y += 46
    c.text(930, y, "Read-your-writes (customer c-00042)", 16, bold=True)
    y += 30
    for st in cs["readYourWrites"][1:]:
        stale = "stale" in st["step"]
        label = st["step"].split(" (")[0]
        chip(c, 930, y, st["backend"], "red" if stale else "green", size=13, h=26, pad=7)
        c.text(1010, y + 3, f"{st['atMs']} ms, {label}: {st['email']}", 14, color=QUIET)
        y += 32
    tw = cs["twoWriters"][0]
    c.text(930, y + 4, f"Per-user write routing: legacy {tw['legacyHas']}, new {tw['newHas']} (diverged)", 14,
           color=PAL["red"][0])


def algorithms() -> Canvas:
    c = Canvas(1180, "How traffic and data move from the monolith",
               "Sticky routing with instant rollback, shadow traffic without side effects, backfill plus CDC "
               "with idempotent applies, and a cutover that loses no write.")
    _routing_panel(c)
    _shadow_panel(c)
    _migration_panel(c)
    _cutover_panel(c)
    legend(c, [("green", "correct or safe"), ("amber", "costly but correct"), ("red", "bug or anomaly"),
               ("blue", "routing"), ("purple", "shadow"), ("gray", "not read before the crash")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _rollout_panel(c: Canvas) -> None:
    lt = _g("load_test")
    w = lt["workload"]
    zone(c, 20, 130, 1780, 520, "1. Staged rollout on a virtual clock (load_test.json)", "purple")
    _para(c, 40, 172, f"{w['requests']:,} requests in {w['durationSec']} s from {w['users']:,} users; orders reads go "
                      f"{', '.join(str(p) + '%' for p in w['stages'])} at {w['stageSec']} s a stage; a bad deploy of "
                      f"orders-svc at {w['bugAtSec'] // 60}:{w['bugAtSec'] % 60:02d} answers 500 for EUR orders; "
                      f"SLO {w['slo'] * 100:g}%, rollback when burn rate > {w['burnRateThreshold']:g} over "
                      f"{w['windowsSec']['long']} s and {w['windowsSec']['short']} s.", 1700, 15, step=21)
    heads = [(40, "config"), (210, "user 5xx"), (330, "rollback at"), (470, "orders reads end on"),
             (680, "shadow mismatch"), (850, "max CDC lag"), (990, "added p50"), (1110, "added p99"),
             (1230, "user errors from the bug")]
    y = 230
    for x, h in heads:
        c.text(x, y, h, 15, bold=True)
    top = max(r["totals"]["userErrors5xx"] for r in lt["results"])
    for r in lt["results"]:
        y += 36
        t = r["totals"]
        kind = {"no-guard": "red", "burn-rate": "amber", "shadow-gate": "green", "shadow-sync": "amber"}[r["config"]]
        chip(c, 40, y - 4, r["config"], kind, size=14, h=28, pad=8)
        vals = [str(t["userErrors5xx"]), t["rollbackAt"], t["ordersFinal"], f"{r['shadow']['mismatchPct']:g}%",
                f"{r['data']['maxLagMs'] / 1000:.1f} s", f"{r['facadeAddedMs']['p50']:g} ms",
                f"{r['facadeAddedMs']['p99']:g} ms"]
        for (x, _), v in zip(heads[1:], vals):
            c.text(x, y, v, 15)
        _bar(c, 1230, y - 2, max(3, 380 * t["bugErrors"] / top), 22, kind, str(t["bugErrors"]))
    y += 46
    ng = next(r for r in lt["results"] if r["config"] == "no-guard")
    c.text(40, y + 4, "no-guard, errors among requests on new per stage:", 15, bold=True)
    x = 540
    for st in ng["stages"]:
        b = chip(c, x, y, f"{st['stage']}: {st['newErrorPct']:g}% of {st['toNew']:,}", "red" if st["newErrorPct"] else "green",
                 size=14, h=28, pad=8)
        x = b.x1 + 12
    _para(c, 40, y + 44, "The burn-rate rule rolls back seconds after the bad deploy; the shadow gate rejects the "
                         "candidate before any user sees it; awaiting the mirror (shadow-sync) puts the new service's "
                         "latency on every shadowed request. The CDC lag peak is the crash at 12:00.", 1700, 15, step=21)


def _partition_panel(c: Canvas) -> None:
    s = _g("scaling")
    st = s["stream"]
    zone(c, 20, 550, 890, 1020, "2. Partitioned CDC (scaling.json)", "green")
    c.text(40, 592, f"{st['events']:,} changes at {st['ratePerSec']:,}/s, {st['applyMs']:g} ms each, "
                    f"{round(st['hotCustomerShare'] * 100)}% from one customer", 15, color=QUIET)
    c.text(40, 622, "max CDC lag (log scale)", 16, bold=True)
    y = 656
    for p in s["cdcPartitions"]:
        kind = "green" if p["keyBy"] == "order" and p["partitions"] > 1 else ("red" if p["partitions"] == 1 else "amber")
        c.text(40, y + 3, f"{p['partitions']} by {p['keyBy']}", 14)
        _bar(c, 200, y, 90 * math.log10(max(10, p["maxLagMs"])), 22, kind,
             f"{p['maxLagMs']:,} ms, busiest {p['busiestPartitionPct']:g}%")
        y += 32
    y += 12
    c.text(40, y, f"Going from 4 to 8 partitions with a backlog ({s['repartition'][0]['applyMs']:g} ms per event)", 16, bold=True)
    y += 30
    for r in s["repartition"]:
        bad = r["wrongFinal"] > 0
        label = ("barrier" if r["barrier"] else "no barrier") + (", versioned" if r["guarded"] else ", blind")
        chip(c, 40, y, label, "red" if bad else "green", size=14, h=28, pad=8)
        extra = f", paused {r['barrierPauseMs']:,} ms" if r["barrier"] else ""
        c.text(270, y + 4, f"{r['reordered']} reordered, {r['wrongFinal']} keys wrong{extra}", 14, color=QUIET)
        y += 36


def _backfill_panel(c: Canvas) -> None:
    b = _g("scaling")["backfillWorkers"]
    zone(c, 910, 550, 1300, 1020, "3. Backfill workers", "teal")
    c.text(930, 592, f"legacy paced at {b['legacyPaceRowsPerSec']:,} rows/s", 15, color=QUIET)
    y = 630
    top = max(r["seconds"] for r in b["runs"])
    for r in b["runs"]:
        c.text(930, y, f"{r['workers']} worker{'s' if r['workers'] > 1 else ''}", 15, bold=True)
        _bar(c, 930, y + 26, 200 * r["seconds"] / top, 22, "teal", f"{r['seconds']:g} s")
        y += 70
    _para(c, 930, y, f"Past the pace, more workers only queue: {b['runs'][-1]['workers']} workers take as long as "
                     f"{b['runs'][1]['workers']}.", 350, 15, step=21)


def _capacity_panel(c: Canvas) -> None:
    cap = _g("capacity")
    a = cap["assumptions"]
    zone(c, 1320, 550, 1780, 1020, "4. Capacity (capacity.json)", "blue")
    y = _para(c, 1340, 592, f"{a['avgRequestsPerSec']:,} req/s average, peak x{a['peakFactor']}, "
                            f"{a['legacyRows'] / 1e9:g} billion legacy rows, backfill {a['backfillRowsPerSec']:,} rows/s.",
              420, 15, step=21)
    y += 8
    for row in cap["at"]:
        c.text(1340, y, f"{row['multiplier']}x: {row['requestsPerSecPeak']:,} req/s at peak", 15, bold=True)
        c.text(1340, y + 25, f"{row['facadeInstances']} facade instances, {row['cdcPartitions']['forCatchUp']} CDC "
                             "partitions", 14, color=QUIET)
        c.text(1340, y + 47, f"backfill {_fmt(row['backfill']['hoursAtOnePace'])} h at one pace", 14, color=QUIET)
        y += 86


def scaling() -> Canvas:
    c = Canvas(1110, "Running the migration at scale",
               "Roll out with an SLO guard and a shadow gate, partition CDC by a key that spreads, repartition "
               "behind a barrier, pace the backfill, and size the fleet.")
    _rollout_panel(c)
    _partition_panel(c)
    _backfill_panel(c)
    _capacity_panel(c)
    legend(c, [("green", "safe or fast"), ("amber", "works with a cost"), ("red", "bug, outage or hot spot"),
               ("teal", "backfill"), ("purple", "rollout"), ("blue", "capacity")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

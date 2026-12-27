"""Diagrams of system-design/caching-layers/cache-consistency-checker (Python 3.12).

architecture: the system under test (application, database, change stream, relay, replicas) above
              the checker that follows the same stream, asks the replicas like a client, reads the
              database only at a reporting age and names the cause from the trace store.
algorithms:   (1) the core check and four replicas over ten minutes; (2) when to ask the database;
              (3) five planted bugs with the nines at each age; (4) one cause, line by line.
scaling:      (1) four sampling rates against the same 70 minutes; (2) the checker in trouble,
              minute by minute; (3) how many clean samples a number of nines needs.

Every number drawn is read from caching-layers/cache-consistency-checker/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, zone

PATTERN = "caching-layers/cache-consistency-checker"

LIGHT = (203, 208, 216)
BUG_TEXT = {"none": "no bug", "lost_delete": "delete lost", "stale_fill": "stale fill after delete",
            "wrong_compare": "versions compared as text", "skip_new_replica": "new replica skipped",
            "torn_fill": "old value, new version"}


def _nines(row):
    if row["nines"] is None:
        return "unknown"
    return f"{'>= ' if row['bound'] == 'at least' else ''}{row['nines']:.2f}"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1200, "Cache consistency checker: a monitor beside a live cache",
               "caching-layers/cache-consistency-checker/ (Python 3.12, standard library). It follows the writes, "
               "asks every replica like a client, and reports by age.")
    purple, amber = PAL["purple"][0], PAL["amber"][0]
    zone(c, 20, 130, 1780, 510, "The system under test", "gray")
    app = box(c, 40, 240, 230, 340, "Application", ["reads, writes"], "gray", title_size=19, line_size=15)
    db = box(c, 330, 240, 530, 340, "Database", ["value + version", "per key"], "gray", title_size=19, line_size=15)
    st = box(c, 640, 240, 860, 340, "Change stream", ["offset, key, version,", "digest; heartbeats"], "blue",
             title_size=19, line_size=15)
    rl = box(c, 960, 240, 1160, 340, "Relay", ["sends each delete", "after a lag"], "blue", title_size=19, line_size=15)
    zone(c, 1290, 230, 1760, 450, "Cache replicas", "green", size=17)
    reps = [box(c, x, y, x + 200, y + 72, name, [sub], kind, title_size=18, line_size=14)
            for x, y, name, sub, kind in ((1310, 270, "r1", "entries, versions", "green"),
                                          (1540, 270, "r2", "entries, versions", "green"),
                                          (1310, 362, "r3", "entries, versions", "green"),
                                          (1540, 362, "r4", "added by a resize", "green"))]
    tr = box(c, 40, 366, 250, 456, "Trace store", ["fills and deletes, 10 s", "after each write"], "purple",
             title_size=19, line_size=15)
    sd = box(c, 1076, 366, 1252, 456, "Service discovery", ["the serving", "replicas"], "gray", title_size=15,
             line_size=15)
    c.arrow([(app.x1, 290), (db.x0, 290)], "write", at=(280, 268), label_size=15)
    c.arrow([(db.x1, 290), (st.x0, 290)], "commit", at=(585, 268), label_size=15)
    c.arrow([(st.x1, 290), (rl.x0, 290)])
    c.arrow([(rl.x1, 290), (1290, 290)], "delete", at=(1225, 268), label_size=15)
    c.arrow([(app.cx, app.y0), (app.cx, 200), (1525, 200), (1525, 230)], "read; a miss loads the row and fills the cache "
            "later", at=(760, 200), label_size=15)

    zone(c, 20, 530, 1780, 1070, "", "teal")
    # The label sits between the arrows that cross the border of the zone.
    c.text(790, 540, "The checker", 19, bold=True, color=PAL["teal"][0])
    c.text(790, 566, "knows only the calls drawn here", 15, color=PAL["teal"][0])
    rd = box(c, 640, 590, 860, 690, "Follow the stream", ["sample keys, measure", "its own delay"], "teal",
             title_size=19, line_size=15)
    q = box(c, 960, 590, 1180, 690, "Sample queue", ["1 write on 1 replica;", "5, 10, 20, 40, 60 s ..."], "teal",
            title_size=19, line_size=15)
    lk = box(c, 1290, 590, 1510, 690, "Look", ["a client read; breaker", "for a silent replica"], "teal", title_size=19,
             line_size=15)
    jd = box(c, 1570, 590, 1760, 690, "Judge", ["older? another", "value?"], "teal", title_size=19, line_size=15)
    se = box(c, 330, 780, 530, 880, "Settle", ["only at 1, 5, 10 min:", "read the row"], "amber", title_size=19,
             line_size=15)
    di = box(c, 330, 950, 530, 1050, "Diagnose", ["names the step", "that went wrong"], "purple", title_size=19,
             line_size=15)
    rp = box(c, 640, 950, 860, 1050, "Report", ["ok, inconsistent or", "unknown; nines by age"], "teal", title_size=19,
             line_size=15)
    ep = box(c, 980, 950, 1290, 1050, "HTTP", ["GET /report, /findings,", "/metrics"], "blue", title_size=19,
             line_size=15)
    al = box(c, 1410, 950, 1760, 1050, "Alerts", ["CacheInconsistent: page", "CheckerBlind: page or ticket"], "red",
             title_size=19, line_size=15)
    c.arrow([(st.cx, st.y1), (st.cx, rd.y0)], "same events", at=(st.cx, 425), label_size=15)
    c.arrow([(1290, 411), (sd.x1, 411)])
    c.arrow([(1130, sd.y1), (1130, q.y0)], "list, every tick", at=(1130, 550), label_size=15)
    c.arrow([(rd.x1, 640), (q.x0, 640)])
    c.arrow([(q.x1, 640), (lk.x0, 640)], "due", at=(1235, 618), label_size=15)
    c.arrow([(lk.cx, lk.y0), (lk.cx, 450)], "get(key, offset)", at=(lk.cx, 560), label_size=15)
    c.arrow([(lk.x1, 640), (jd.x0, 640)])
    c.arrow([(1620, jd.y1), (1620, 740), (q.cx, 740), (q.cx, q.y1)], "suspect: look again later", at=(1345, 740),
            label_size=15)
    c.arrow([(1710, jd.y1), (1710, 830), (se.x1, 830)], "still wrong at a reporting age", at=(1300, 830), label_size=15,
            color=amber)
    c.arrow([(1660, jd.y1), (1660, 905), (800, 905), (800, rp.y0)], "fine: the sample is closed", at=(1300, 905),
            label_size=15, color=PAL["teal"][0])
    c.arrow([(se.cx, se.y0), (db.cx, db.y1)], "past the cache", at=(se.cx, 650), label_size=15, color=amber)
    c.arrow([(se.cx, se.y1), (di.cx, di.y0)], "wrong", at=(se.cx, 914), label_size=15)
    c.arrow([(1340, 450), (1340, 486), (tr.cx, 486), (tr.cx, tr.y1)], "trace records",
            at=(590, 486), label_size=15, color=purple, dash=True)
    c.line([(rl.cx, rl.y1), (rl.cx, 486)], purple, dash=True)
    c.arrow([(90, tr.y1), (90, 1000), (di.x0, 1000)], "trace(key)", at=(90, 740), label_size=15, color=purple, dash=True)
    c.arrow([(di.x1, 1000), (rp.x0, 1000)])
    c.arrow([(rd.cx, rd.y1), (rd.cx, rp.y0)], "delay", at=(rd.cx, 770), label_size=15, dash=True)
    c.arrow([(rp.x1, 1000), (ep.x0, 1000)])
    c.arrow([(ep.x1, 1000), (al.x0, 1000)])
    legend(c, [("gray", "application, database, discovery"), ("blue", "stream, HTTP"), ("green", "cache"), ("teal", "checker"),
               ("amber", "database read"), ("purple", "tracing"), ("red", "alert"), ("arrow", "call or data"),
               ("dash", "own delay"), ("arrow-amber", "ask the database"), ("arrow-teal", "sample closed"),
               ("dash-purple", "trace records")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _core(c, d, s):
    zone(c, 20, 140, 890, 690, "1. Ask every replica, and look again before reporting", "teal")
    c.text(40, 182, "The stream says: x is at version 4. A replica answers ...", 15, color=QUIET)
    x, y = 40, 212
    for r in d["verdicts"]:
        kind = "green" if r["by_value"] == "ok" else "red"
        b = chip(c, x, y, f"{r['answer']}: {'fine' if kind == 'green' else 'suspect'}", kind, size=14, h=30, pad=9)
        x = b.x1 + 10
        if x > 560:
            x, y = 40, y + 40
    x0, x1 = 170, 860
    lo, hi = math.log10(4), math.log10(700)

    def px(sec):
        return x0 + (math.log10(sec) - lo) / (hi - lo) * (x1 - x0)

    top = 382
    c.text(40, 340, "Looks at four replicas after one write (log scale)", 15, bold=True)
    for age, label in ((60, "1 min"), (300, "5 min"), (600, "10 min")):
        c.line([(px(age), top - 4), (px(age), top + 4 * 56)], PAL["amber"][0], 2, dash=True)
        c.text_c(px(age), top + 4 * 56 + 14, label, 14, color=PAL["amber"][0], bold=True)
    for age in (5, 10, 20):
        c.text_c(px(age), top + 4 * 56 + 14, f"{age} s", 14, color=QUIET)
    for i, r in enumerate(s["replicas"]):
        yy = top + 24 + i * 56
        c.text(40, yy - 10, r["replica"], 15, bold=True)
        c.line([(x0 - 6, yy), (x1, yy)], LIGHT, 2)
        for look in r["looks"]:
            wrong = look["state"] == "hit"
            c.circle(px(look["age_s"]), yy, 8, PAL["red" if wrong else "green"][0])
        ages = ", ".join(f"{a:g}" for a in r["wrong_at_min"])
        c.text(x0, yy + 12, f"reported at minute {ages}, {r['kind']}" if ages else "never reported", 13, color=QUIET)
    c.text(40, 650, "Late replicas clear by themselves. The offset flag tells late from lost at every look.", 14,
           color=QUIET)


def _cheap(c, d):
    zone(c, 910, 140, 1780, 690, "2. Read the database only at a reporting age", "amber")
    c.text(930, 182, f"{d['writes']:,} writes, 3 replicas, one of them 15 s late, 1 delete in 50 lost", 15, color=QUIET)
    names = {"always": "at every look", "on_suspect": "for every suspect", "at_age": "at a reporting age"}
    most = d["modes"][0]["database_reads"]
    for i, r in enumerate(d["modes"]):
        y = 226 + i * 84
        kind = "green" if r["ask_database"] == "at_age" else "red" if i == 0 else "amber"
        c.text(930, y, f"{names[r['ask_database']]}: {r['database_reads']:,} database reads", 16, bold=True)
        w = 640 * r["database_reads"] / most
        c.rect(930, y + 28, 930 + w, y + 52, 5, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(930 + w + 10, y + 31, f"{r['findings']} findings", 14, color=QUIET)
    best = d["modes"][2]
    c.text(930, 484, f"Same {best['findings']} findings with {most / best['database_reads']:.0f} times fewer database "
                     f"reads: most of the {best['suspects']:,} suspects clear first.", 15, bold=True)
    n, f = d["not_found"], d["not_found"]["findings"][0]
    c.text(930, 530, "Why read the row at all? A cached \"not found\" carries no version:", 15, bold=True)
    b1 = chip(c, 930, 564, "gone: deleted, \"not found\" is right", "green", size=14, h=32, pad=10)
    chip(c, b1.x1 + 14, 564, f"back: made again, r1 still says \"{f['seen']}\"", "red", size=14, h=32, pad=10)
    c.text(930, 616, f"{n['suspects']} suspects, {n['database_reads']} database reads, {len(n['findings'])} finding, "
                     f"{n['superseded']} superseded by a later write.", 15, color=QUIET)
    c.text(930, 650, "Both look the same from outside; only the row decides.", 14, color=QUIET)


def _bugs(c, d):
    zone(c, 20, 710, 1130, 1190, "3. Five planted bugs, ten minutes each", "red")
    cols = ((40, "planted"), (300, "findings"), (400, "missed"), (480, "false"), (556, "report"), (650, "1 min"),
            (745, "5 min"), (840, "10 min"), (935, "look at"), (1035, "version"))
    for x, h in cols:
        c.text(x, 756, h, 15, bold=True, color=PAL["red"][0])
    c.text(650, 734, "nines at", 14, color=QUIET)
    c.text(935, 776, "once", 15, bold=True, color=PAL["red"][0])
    c.text(1035, 776, "only", 15, bold=True, color=PAL["red"][0])
    for i, r in enumerate(d["runs"]):
        y = 808 + i * 42
        c.text(40, y, BUG_TEXT[r["bug"]], 15, bold=True)
        c.text(300, y, f"{r['findings']:,}", 15)
        c.text(400, y, str(r["missed"]), 15)
        c.text(480, y, str(r["false_alarms"]), 15)
        c.text(556, y, "-" if r["reported_after_s"] is None else f"{r['reported_after_s']:.1f} s", 15)
        for x, a in zip((650, 745, 840), r["ages"]):
            c.text(x, y, _nines(a), 15, bold=True, color=PAL["red" if a["wrong"] else "green"][0])
        for x, n in ((935, r["findings_when_looking_at_once"]), (1035, r["findings_by_version_only"])):
            low = n < 0.9 * r["findings"]
            c.text(x, y, f"{n:,}", 15, bold=low, color=PAL["red"][0] if low else INK)
    c.text(40, 1072, f"{d['runs'][0]['writes']:,} writes per run on 3 replicas (4 after the resize). \"Missed\" and "
                     "\"false\" are measured against the truth inside the fleet.", 14, color=QUIET)
    c.text(40, 1100, "Look at once: a first look without the 5 s wait closes the sample before a slow stale fill "
                     "lands.", 14, color=QUIET)
    c.text(40, 1128, "Version only: without the digest, an old value under the new version number looks right.", 14,
           color=QUIET)
    c.text(40, 1156, "Later ages can improve because a later write replaced some of the wrong entries.", 14, color=QUIET)


def _cause(c, d):
    zone(c, 1150, 710, 1780, 1190, "4. The trace names the cause", "purple")
    s, v, w = d["story"], d["volume"], d["short_window"]
    c.text(1170, 752, f"{s['key']} on {s['replica']}: {s['seen']} instead of version {s['version']}", 15, bold=True)
    words = {"commit": "database commits", "sent": "relay sends the delete", "received": "replica gets the delete",
             "set": "a fill stores"}
    y0 = 790
    c.line([(1270, y0 + 10), (1270, y0 + 10 + (len(s["records"]) - 1) * 40)], LIGHT, 3)
    for i, r in enumerate(s["records"]):
        y = y0 + i * 40
        bad = r["version"] < s["version"]
        c.text(1256, y, f"+{r['after_ms']:g} ms", 14, color=QUIET, anchor="r")
        c.circle(1270, y + 10, 7, PAL["red" if bad else "purple"][0])
        c.text(1288, y, f"{words[r['action']]}, version {r['version']}", 15, bold=bad,
               color=PAL["red"][0] if bad else INK)
    y = y0 + len(s["records"]) * 40 + 8
    c.text(1170, y, "Verdict: a stale fill landed after the delete.", 15, bold=True, color=PAL["purple"][0])
    c.text(1170, y + 40, f"Log size at {v['reads_per_write']} reads per write:", 15, bold=True)
    full, kept = v["records_if_everything_is_logged"], v["records_kept"]
    for j, (n, kind, label) in enumerate(((full, "gray", "log everything"), (kept, "purple", "10 s after a write"))):
        yy = y + 70 + j * 34
        width = max(4, 250 * n / full)
        c.rect(1170, yy, 1170 + width, yy + 22, 4, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(1170 + width + 10, yy + 2, f"{n:,}  {label}", 14)
    c.text(1170, y + 146, f"With a {w['window_ms']} ms window {w['causes']['lost_delete']} of "
                          f"{sum(w['causes'].values())} stale fills get the wrong name.", 14, color=QUIET)


def algorithms() -> Canvas:
    c = Canvas(1280, "Cache consistency checker: slow or wrong, how to check cheaply, which bug",
               "Every number is a worked example from caching-layers/cache-consistency-checker/tests/regression/golden/ "
               "(make golden).")
    _core(c, golden(PATTERN, "core_check.json"), golden(PATTERN, "slow_vs_wrong.json"))
    _cheap(c, golden(PATTERN, "cheap_checks.json"))
    _bugs(c, golden(PATTERN, "planted_bugs.json"))
    _cause(c, golden(PATTERN, "finding_cause.json"))
    legend(c, [("green", "right"), ("red", "wrong or suspect"), ("amber", "database read, reporting age"),
               ("purple", "tracing"), ("teal", "checker"), ("gray", "log everything")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _sampling(c, d):
    w = d["workload"]
    zone(c, 20, 140, 1780, 560, f"1. {w['minutes']} minutes on a virtual clock, {w['writes']:,} writes: four checkers "
                                "watch the same fleet", "teal")
    bugs = sorted(w["bug_starts_min"], key=w["bug_starts_min"].get)
    c.text(40, 186, "keys", 15, bold=True, color=PAL["teal"][0])
    c.text(130, 186, "time from planting a bug to its first report (number of findings)", 15, bold=True,
           color=PAL["teal"][0])
    xs = [130 + i * 215 for i in range(5)]
    for x, bug in zip(xs, bugs):
        c.text(x, 212, BUG_TEXT[bug], 14, color=QUIET)
    heads = ((1230, "cache", "reads/s"), (1330, "database", "reads"), (1440, "naive", "db reads"), (1550, "nines", "1 min"),
             (1630, "nines", "10 min"))
    for x, a, b in heads:
        c.text(x, 186, a, 15, bold=True, color=PAL["teal"][0])
        c.text(x, 208, b, 15, bold=True, color=PAL["teal"][0])
    for i, r in enumerate(d["checkers"]):
        y = 250 + i * 54
        c.text(40, y, f"{r['sample_rate']:.0%}", 17, bold=True)
        for x, bug in zip(xs, bugs):
            f = r["found"][bug]
            slow = f["reported_s"] > 120
            c.text(x, y, f"{f['reported_s']:.0f} s ({f['findings']:,})", 16, bold=slow,
                   color=PAL["amber"][0] if slow else INK)
        c.text(1230, y, f"{r['cache_reads_per_s']:g}", 16)
        c.text(1330, y, f"{r['database_reads']:,}", 16)
        c.text(1440, y, f"{r['naive_database_reads']:,}", 16)
        c.text(1550, y, _nines(r["ages"][0]), 16)
        c.text(1630, y, _nines(r["ages"][2]), 16)
    a, full, least = d["audit"], d["checkers"][0], d["checkers"][-1]
    c.text(40, 474, f"The 100% checker against the truth: {a['true_findings']:,} true findings, {a['false_alarms']} false "
                    f"alarms, {a['missed']} missed. {full['late_reported']} late deletes from a slow replica were "
                    "reported at 1 minute and gone at 5.", 15, color=QUIET)
    c.text(40, 502, f"At {least['sample_rate']:.0%} every bug is still found, for "
                    f"{full['cache_reads_per_s'] / least['cache_reads_per_s']:.0f} times fewer cache reads, but the rare "
                    "ones take minutes longer and rest on one or two findings.", 15, color=QUIET)
    c.text(40, 530, "Naive db reads: one per checked write, without waiting for a reporting age.", 15, color=QUIET)


def _blind(c, d):
    zone(c, 20, 580, 1180, 1130, "2. The checker in trouble: its state each minute", "purple")
    names = {"stream_lost": ("stream lost, minutes 4 to 10", "events kept, read later"),
             "stream_trimmed": ("stream lost and trimmed", "events gone for good"),
             "overload": ("ten times the writes, 2 min", "checker too slow"),
             "overload_shedding": ("the same, with shedding", "overdue samples closed unseen"),
             "replica_silent": ("r2 silent, minutes 4 to 10", "")}
    colors = {"ok": "green", "inconsistent": "red", "unknown": "gray"}
    x0, cw = 400, 27
    for m in (1, 5, 10, 15, 20):
        c.text_c(x0 + (m - 0.5) * cw, 634, str(m), 14, color=QUIET)
    c.text(970, 624, "worst delay", 14, bold=True, color=PAL["purple"][0])
    c.text(1075, 624, "never told", 14, bold=True, color=PAL["purple"][0])
    for i, (name, (title, sub)) in enumerate(names.items()):
        y, run = 654 + i * 82, d[name]
        c.text(40, y, title, 15, bold=True)
        c.text(40, y + 22, sub, 14, color=QUIET)
        c.text(390, y + 2, "checker", 13, anchor="r")
        c.text(390, y + 30, "naive", 13, color=QUIET, anchor="r")
        for j, m in enumerate(run["minutes"]):
            for dy, h, state in ((0, 24, m["state"]), (28, 24, m["naive_state"])):
                stroke, fill = PAL[colors[state]]
                xx = x0 + j * cw
                c.rect(xx, y + dy, xx + cw - 3, y + dy + h, 4, fill if state != "unknown" else LIGHT, stroke, 1.4)
                c.text_c(xx + (cw - 3) / 2, y + dy + h / 2, {"ok": "o", "inconsistent": "X", "unknown": "?"}[state], 13,
                         bold=state != "ok", color=stroke)
        c.text(970, y + 12, f"{max(m['delay_s'] for m in run['minutes']):.0f} s", 15)
        c.text(1075, y + 12, str(run["never_reported"]), 15, bold=run["never_reported"] > 0,
               color=PAL["red"][0] if run["never_reported"] else INK)
    c.text(40, 1070, "Minute 1: no write is 1 minute old yet. Naive = green while no wrong answer is counted: who reads "
                     "nothing, counts nothing.", 15, color=QUIET)
    c.text(40, 1096, "Never told: wrong entries at the end that no finding names. A bug was planted while the stream "
                     "was lost.", 15, color=QUIET)


def _proof(c, d):
    zone(c, 1200, 580, 1780, 1130, "3. Clean samples a number of nines needs", "amber")
    c.text(1220, 624, "0 wrong of n shows at most 3/n wrong (95%)", 15, color=QUIET)
    rows = d["proof"]
    for i, r in enumerate(rows):
        y = 664 + i * 72
        c.text(1220, y, f"{r['samples']:,} samples", 16, bold=True)
        width = 440 * r["nines"] / 10
        c.rect(1220, y + 26, 1220 + width, y + 48, 5, PAL["amber"][1], PAL["amber"][0], 1.6)
        c.text(1220 + width + 10, y + 27, f"{r['nines']:g}", 15, bold=True)
    clean = d["runs"][0]["ages"][0]
    c.text(1220, 966, f"The run without a bug: {clean['samples']:,} clean samples,", 15, color=INK)
    c.text(1220, 990, f"so \"at least {clean['nines']:.2f} nines\", not 100%.", 15, color=INK)
    c.text(1220, 1028, "Ten nines need 30 billion samples: check", 15, color=QUIET)
    c.text(1220, 1052, "more writes, or report over a longer window.", 15, color=QUIET)


def scaling() -> Canvas:
    c = Canvas(1220, "Cache consistency checker at scale: sampling, blindness and proof",
               "caching-layers/cache-consistency-checker/ (Python 3.12). Numbers from load_simulation, "
               "blind_checker and planted_bugs (golden files).")
    _sampling(c, golden(PATTERN, "load_simulation.json"))
    _blind(c, golden(PATTERN, "blind_checker.json"))
    _proof(c, golden(PATTERN, "planted_bugs.json"))
    legend(c, [("green", "ok"), ("red", "inconsistent"), ("gray", "unknown"), ("amber", "slow to find, proof"),
               ("teal", "load simulation"), ("purple", "failure timeline")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

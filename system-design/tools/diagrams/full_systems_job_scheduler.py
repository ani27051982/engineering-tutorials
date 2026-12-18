"""Diagrams of system-design/full-systems/job-scheduler (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
full-systems/job-scheduler/tests/regression/golden/*.json, so the images show
what the lesson code produced (the daylight-saving days, the double fire and
the fencing fix, the retry timelines, the due-index cost, the one-day
simulation, the midnight and catch-up timelines, tenant fairness and
partition movement).

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "full-systems/job-scheduler"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 2)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _vbar(c: Canvas, x, base, w, h, kind):
    stroke, fill = PAL[kind]
    if h < 1:
        c.line([(x, base), (x + w, base)], stroke, 2)
        return
    c.rect(x, base - h, x + w, base, 2, fill, stroke, 1.5)


def _axis(c: Canvas, x0, x1, base, top, vmax, ticks, unit=""):
    c.line([(x0, base), (x1, base)], QUIET, 1.5)
    for v in ticks:
        y = base - (base - top) * v / vmax
        c.line([(x0, y), (x1, y)], (226, 232, 240), 1)
        c.text(x0 - 8, y - line_height(13) / 2, f"{v:,}{unit}", 13, color=QUIET, anchor="r")


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1120, "Distributed job scheduler: services and the database they share",
               "full-systems/job-scheduler/ (Go, standard library). Cron, one-off and DAG jobs for many tenants; "
               "every due run starts once and takes effect once.")
    zone(c, 20, 140, 330, 940, "Clients", "gray")
    cl = box(c, 40, 190, 310, 420, "Tenants", ["POST /v1/jobs", "Idempotency-Key", "", "cron + time zone,", "run_at,",
                                                "or a DAG"], "gray", line_size=17)
    op = box(c, 40, 470, 310, 640, "Operators", ["pause, resume,", "cancel a run,", "read the DLQ"], "gray",
             line_size=17)
    _para(c, 40, 680, "Lateness (actual start minus planned time) is the SLI tenants feel. It is a histogram in "
                      "GET /metrics.", 270, 15, step=21)

    zone(c, 350, 140, 760, 940, "Job API (service.go)", "blue")
    api = box(c, 380, 190, 730, 420, "API nodes", ["validate cron and zone", "idempotent create",
                                                    "write the job and its", "first next_fire_at"], "blue",
              line_size=17)
    ob = box(c, 380, 470, 730, 640, "Observability", ["JSON logs: request_id,", "job_id, run_id", "GET /metrics"],
             "green", line_size=17)
    _para(c, 380, 680, "API nodes are stateless: any of them serves any tenant. The database is the only shared "
                       "state.", 340, 15, step=21)

    zone(c, 780, 140, 1340, 940, "Database (store.go): one transaction per step", "amber")
    y = 190
    for name, cols in [("jobs", "job_id, tenant, partition, spec, version"),
                       ("due_index", "(partition, due_minute, job_id)"),
                       ("leases", "partition, owner, token, expires"),
                       ("runs", "UNIQUE (job_id, scheduled_at)"),
                       ("executions", "idempotency key -> applied"),
                       ("queue + dead letters", "per tenant, per priority")]:
        chip(c, 800, y, name, "amber", size=17, h=34)
        c.text(800, y + 42, cols, 15, color=QUIET)
        y += 96
    _para(c, 800, 780, "A fire commits only with the partition's current lease token, and the unique run key turns "
                       "a second fire of the same time into a no-op.", 520, 15, step=21)

    zone(c, 1360, 140, 1780, 520, "Scheduler nodes (scheduler.go)", "purple")
    sc = box(c, 1380, 190, 1760, 400, "sched-1 ... sched-N", ["each owns partitions by lease", "(rendezvous hashing)",
                                                              "every tick: renew, read due,", "plan, commit with token"],
             "purple", line_size=17)
    _para(c, 1380, 420, "Misfire policy, spread windows and smearing are decided here, with the database's clock.",
          370, 15, step=21)
    zone(c, 1360, 540, 1780, 940, "Workers (runtime.go)", "teal")
    wk = box(c, 1380, 590, 1760, 800, "Worker pool", ["lease a run (visibility timeout)", "heartbeat, timeout, cancel",
                                                      "apply the effect once", "ack, or retry with backoff"],
             "teal", line_size=17)
    _para(c, 1380, 820, "After max attempts a run goes to the dead-letter queue.", 370, 15, step=21)

    c.arrow([(cl.x1, 300), (api.x0, 300)])
    c.arrow([(op.x1, 520), (340, 520), (340, 445), (450, 445), (450, api.y1)], dash=True)
    c.arrow([(api.x1, 300), (790, 300)])
    c.text_c(760, 270, "create", 15, color=QUIET, bg=WHITE)
    c.arrow([(sc.x0, 250), (1330, 250)], both=True)
    c.text_c(1350, 226, "renew, read due", 15, color=QUIET, bg=WHITE)
    c.arrow([(sc.x0, 350), (1330, 350)])
    c.text_c(1350, 380, "commit fire", 15, color=QUIET, bg=WHITE)
    c.arrow([(1330, 660), (wk.x0, 660)], both=True)
    c.text_c(1350, 636, "lease, ack", 15, color=QUIET, bg=WHITE)
    c.arrow([(wk.x0, 760), (1330, 760)])
    c.text_c(1350, 784, "effect", 15, color=QUIET, bg=WHITE)
    c.arrow([(wk.cx, wk.y1 + 70), (wk.cx, 980), (ob.cx, 980), (ob.cx, ob.y1)], dash=True)
    c.text_c(1060, 980, "run events, lateness, attempts", 15, color=QUIET, bg=WHITE)
    legend(c, [("blue", "API"), ("amber", "database"), ("purple", "scheduling"), ("teal", "execution"),
               ("green", "observability"), ("arrow", "call"), ("dash", "control / telemetry")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _dst_panel(c: Canvas) -> None:
    d = _g("cron_and_dst")
    zone(c, 20, 140, 890, 640, "1. Daylight saving days (cron_and_dst.json)", "blue")
    _para(c, 40, 176, "Each job's cron is read in its own time zone. A time that does not exist (spring forward) "
                      "runs at the end of the gap; a time that happens twice (fall back) runs at the first; interval "
                      "jobs follow real hours.", 830, 15, step=21)
    y = 262
    for x, h in [(40, "zone, day"), (330, "hours"), (420, "hourly job"), (560, "02:30 job"), (720, "01:30 job")]:
        c.text(x, y, h, 15, bold=True)
    for r in d["dst_days"]:
        y += 44
        zone_name = r["zone"].split("/")[1].replace("_", " ")
        c.text(40, y + 4, f"{zone_name} {r['date'][5:]}", 15)
        kind = "amber" if r["hours_in_day"] == 23 else "purple"
        chip(c, 330, y, f"{r['hours_in_day']} h", kind, size=14, h=28, pad=8)
        c.text(420, y + 4, f"{r['hourly_job_runs']} runs", 15, mono=True)
        c.text(560, y + 4, r["job_0230"], 15, mono=True)
        c.text(720, y + 4, r["job_0130"], 15, mono=True)
    _para(c, 40, 520, "New York, 8 March: 02:30 does not exist, so the 02:30 job runs once at 03:00 EDT. 1 November: "
                      "01:30 happens twice, the 01:30 job runs at 01:30 EDT only, and an hourly job runs 25 times.",
          830, 15, step=21)


def _fencing_panel(c: Canvas) -> None:
    d = _g("fencing_double_fire")
    zone(c, 910, 140, 1780, 640, "2. The double fire and its fix (fencing_double_fire.json)", "red")
    _para(c, 930, 176, "Lease TTL 10 s. The owner of the partition reads the 10:00:00 fire, then pauses for 30 s; "
                       "another node takes the partition with a higher token and fires.", 830, 15, step=21)
    lanes = {"sched-1": 1080, "db": 1350, "sched-2": 1620}
    for k, title, kind in [("sched-1", "sched-1 (zombie)", "red"), ("db", "database", "amber"),
                           ("sched-2", "sched-2", "purple")]:
        box(c, lanes[k] - 120, 236, lanes[k] + 120, 272, title, [], kind, title_size=16)
        c.line([(lanes[k], 272), (lanes[k], 470)], (203, 208, 216), 2, dash=True)
    msgs = [("sched-1", "db", "10:00:00 read due (token 1), pause", None),
            ("sched-2", "db", "10:00:10 lease, token 2", None),
            ("sched-2", "db", "10:00:10 fire 10:00 (token 2): run 1", "green"),
            ("sched-1", "db", "10:00:30 commit with token 1: rejected", "red")]
    for i, (a, b, label, kind) in enumerate(msgs):
        y = 312 + i * 44
        color = PAL[kind][0] if kind else (100, 110, 125)
        c.arrow([(lanes[a], y), (lanes[b], y)], label, at=((lanes[a] + lanes[b]) / 2, y - 14), color=color,
                label_color=color if kind else QUIET, label_size=14)
    y = 490
    for v in d["variants"]:
        kind = "green" if v["runs_for_10_00"] == 1 else ("amber" if v["effects_for_10_00"] == 1 else "red")
        name = v["variant"].replace(" (all three rules on)", "").replace(
            "no fencing, no unique run key, no execution record", "no fencing, no run key, no execution record")
        c.text(930, y, name, 14)
        chip(c, 1420, y - 4, f"runs {v['runs_for_10_00']}, effects {v['effects_for_10_00']}", kind,
             size=13, h=26, pad=8)
        y += 34


def _retry_panel(c: Canvas) -> None:
    d = _g("retries_and_exactly_once")
    zone(c, 20, 660, 890, 1260, "3. Retries, timeouts and exactly-once effects (retries_and_exactly_once.json)", "teal")
    _para(c, 40, 696, "Backoff 10 s doubling, full jitter; visibility timeout 30 s. Each bar is one attempt on a "
                      "10:00:00 to 10:01:00 axis.", 830, 15, step=21)
    x0, x1 = 230, 820
    scale = (x1 - x0) / 60.0
    c.text(866, 744, "effects", 13, bold=True, anchor="r")
    for s in (0, 15, 30, 45, 60):
        x = x0 + s * scale
        c.line([(x, 750), (x, 1060)], (226, 232, 240), 1)
        c.text(x, 1066, f":{s:02d}", 13, color=QUIET, anchor="m")

    def secs(t):
        h, m, s = (int(p) for p in t.split(":"))
        return (h - 10) * 3600 + m * 60 + s

    y = 770
    kinds = {"ok": "green", "error": "red", "timeout": "amber", "cancelled": "gray"}
    for j in d["jobs"]:
        c.text(40, y + 2, j["job"], 15)
        for a in j["attempts"]:
            s0, s1 = secs(a["start"]), min(secs(a["end"]), 60)
            kind = kinds.get(a["outcome"].split(",")[0], "purple")
            if a["outcome"].startswith("ok, then"):
                kind = "purple"
            _bar(c, x0 + s0 * scale, y, max((s1 - s0) * scale, 4), 22, kind)
        c.text(860, y + 2, f"{j['effects_applied']}", 15, mono=True, anchor="r")
        y += 54
    bug = d["bug_without_execution_record"]
    _para(c, 40, 1100, f"crash-before-ack (purple: effect applied, then the worker died) is redelivered after 30 s; the "
                       f"execution record keyed by job id + scheduled time applies the effect once. Without it the "
                       f"effect is applied {bug['effects_applied']} times. Poison and too-slow end in the dead-letter "
                       f"queue.", 830, 15, step=21)


def _index_panel(c: Canvas) -> None:
    d = _g("due_index")
    zone(c, 910, 660, 1780, 1260, "4. Finding due jobs (due_index.json)", "purple")
    _para(c, 930, 696, d["workload"] + ". Bars: entries examined per 1 s tick (log scale).", 830, 15, step=21)
    import math
    y = 790
    top = math.log10(100000)
    for r in d["results"]:
        c.text(930, y, r["index"], 15)
        w = 520 * max(math.log10(max(r["examined_per_tick"], 1)), 0.05) / top
        kind = "red" if r["examined_per_tick"] > 10000 else ("amber" if r["examined_per_tick"] > 1000 else "green")
        _bar(c, 930, y + 26, w, 22, kind, f"{r['examined_per_tick']:,.0f} per tick, "
                                          f"{r['examined_per_due_job']:g} per due job", 14)
        y += 80
    _para(c, 930, 1120, "A scan reads every job every tick. Minute buckets read only the current bucket (a table "
                        "keyed by partition and minute); the heap is cheapest but lives in one process's memory.",
          830, 15, step=21)


def algorithms() -> Canvas:
    c = Canvas(1340, "Job scheduler: time zones, fencing, retries, the due index",
               "Every number is read from full-systems/job-scheduler/tests/regression/golden/ (virtual clock, fixed "
               "seeds).")
    _dst_panel(c)
    _fencing_panel(c)
    _retry_panel(c)
    _index_panel(c)
    legend(c, [("green", "ok / once"), ("red", "error / twice"), ("amber", "timeout / 23 h day / dedup"),
               ("purple", "effect then crash / 25 h day"), ("gray", "cancelled"), ("arrow", "call")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
DAY_KIND = ["red", "blue", "green", "amber"]


def _day_panel(c: Canvas) -> None:
    d = _g("day_simulation")
    zone(c, 20, 140, 1780, 560, "1. One simulated day, 100,000 job definitions, 382,000 due runs (day_simulation.json)",
         "blue")
    _para(c, 40, 176, "4 scheduler nodes, 64 partitions, 200 workers. Incidents: a zombie scheduler at 09:00, every "
                      "scheduler down from 14:00 to 15:00, a tenant dumping 25,000 one-off jobs at 13:00.", 1720, 15,
          step=21)
    heads = [(40, "configuration"), (720, "once"), (850, "fired twice"), (990, "dropped"), (1100, "strict 00:00 p99"),
             (1290, "other tenants 13:00 p99"), (1530, "peak queue")]
    for x, h in heads:
        c.text(x, 250, h, 15, bold=True)
    y = 290
    for r, kind in zip(d["results"], DAY_KIND):
        chip(c, 40, y - 4, " ", kind, size=12, h=24, pad=6)
        c.text(80, y, r["config"]["name"], 15)
        c.text(720, y, f"{r['executed_exactly_once']:,}", 15, mono=True)
        c.text(850, y, f"{r['fired_twice']}", 15, mono=True, color=PAL["red" if r["fired_twice"] else "green"][0])
        c.text(990, y, f"{r['dropped_by_misfire_policy']:,}", 15, mono=True)
        c.text(1100, y, f"{r['lateness_midnight_strict']['p99_s']:.1f} s", 15, mono=True)
        c.text(1290, y, f"{r['lateness_other_tenants_13h']['p99_s']:.1f} s", 15, mono=True)
        c.text(1530, y, f"{r['peak_queued']:,}", 15, mono=True)
        y += 44
    rec, bug = d["results"][2], d["results"][3]
    _para(c, 40, 480, f"Every due fire time was run or deliberately dropped by the misfire policy (missing: "
                      f"{rec['missing']}). Without fencing and the run key, the zombie fired {bug['fired_twice']} runs a "
                      f"second time; the execution record still kept every effect to one "
                      f"({bug['effects_deduplicated']} duplicates absorbed). Failover took {rec['failover_seconds']:g} s. "
                      f"Workers were {rec['worker_utilisation_pct']:g}% busy on average: the fleet is sized for the peaks, "
                      f"not the mean.", 1720, 15, step=21)


def _timeline(c: Canvas, x0, x1, base, top, series, vmax, ticks):
    _axis(c, x0, x1, base, top, vmax, ticks)
    n = len(series[0][1])
    step = (x1 - x0) / n
    w = step / len(series) - 2
    for k, (kind, pts) in enumerate(series):
        for i, p in enumerate(pts):
            _vbar(c, x0 + i * step + k * (w + 1) + 1, base, w, (base - top) * min(p["starts"], vmax) / vmax, kind)
    for i, p in enumerate(series[0][1]):
        if i % 2 == 0:
            c.text(x0 + i * step + step / 2, base + 6, p["minute"], 13, color=QUIET, anchor="m")


def _midnight_panel(c: Canvas) -> None:
    d = _g("day_simulation")
    naive, rec = d["results"][0], d["results"][2]
    zone(c, 20, 580, 890, 1100, "2. Midnight: runs started per minute (day_simulation.json)", "amber")
    _para(c, 40, 616, "40% of all jobs are daily at 00:00. Red: everything at midnight. Green: nine in ten of them "
                      "(36% of all jobs) accept a 30-minute window, each at its own deterministic offset.", 830, 15, step=21)
    _timeline(c, 110, 870, 930, 710, [("red", naive["midnight_minutes"][:10]), ("green", rec["midnight_minutes"][:10])],
              6000, [0, 2000, 4000, 6000])
    _para(c, 40, 970, f"Midnight-sharp jobs (4,000): p99 lateness {naive['lateness_midnight_strict']['p99_s']:.0f} s "
                       f"behind the herd, {rec['lateness_midnight_strict']['p99_s']:.0f} s with windows (that is 4,000 "
                       f"runs at 100 runs/s: a capacity limit, not a queueing one).", 830, 15, step=21)


def _outage_panel(c: Canvas) -> None:
    d = _g("day_simulation")
    naive, rec = d["results"][0], d["results"][2]
    zone(c, 910, 580, 1780, 1100, "3. After a 1-hour scheduler outage: starts per minute (day_simulation.json)",
         "purple")
    _para(c, 930, 616, f"Red: fire every missed time at once ({naive['lateness_catch_up']['n']:,} catch-up runs). Green: "
                       f"fire once now ({rec['dropped_by_misfire_policy']:,} repeats dropped) and smear the catch-up "
                       f"over 10 minutes.", 830, 15, step=21)
    _timeline(c, 1000, 1760, 930, 710, [("red", naive["outage_minutes"][2:14]), ("green", rec["outage_minutes"][2:14])],
              6000, [0, 2000, 4000, 6000])
    _para(c, 930, 970, f"On-time runs in the hour after recovery: p99 lateness "
                        f"{naive['lateness_on_time_15h']['p99_s']:.0f} s with the burst, "
                        f"{rec['lateness_on_time_15h']['p99_s']:.0f} s with smearing.", 830, 15, step=21)


def _fair_panel(c: Canvas) -> None:
    f = _g("fairness_and_midnight")
    p = _g("partitioning_and_consistency")
    zone(c, 20, 1120, 890, 1480, "4. Tenant fairness (fairness_and_midnight.json)", "green")
    _para(c, 40, 1156, f["fairness_setup"] + ".", 830, 15, step=21)
    y = 1240
    for r, kind in zip(f["fairness"], ["red", "green", "teal"]):
        c.text(40, y, r["mode"], 15)
        v = r["small_tenants_lateness"]["p99_s"]
        _bar(c, 330, y, 1.0 * v, 20, kind, f"small tenants p99 {v:.0f} s, bulk p99 "
                                           f"{r['bulk_tenant_lateness']['p99_s']:.0f} s", 14)
        y += 44
    _para(c, 40, 1380, "Weighted fair queuing serves tenants in turn, so the bulk tenant waits behind itself, not "
                       "everyone else. A per-tenant quota also caps how many workers one tenant holds.", 830, 15,
          step=21)
    zone(c, 910, 1120, 1780, 1480, "5. Partitions (partitioning_and_consistency.json)", "teal")
    rv, mo = p["rendezvous"], p["modulo"]
    _para(c, 930, 1156, f"{p['partitions']} partitions over 4 scheduler nodes. Partitions that move when a fifth node "
                        f"joins:", 830, 15, step=21)
    _bar(c, 930, 1210, 8 * mo["moved_when_sched_5_joins"], 22, "red", f"hash mod N: {mo['moved_when_sched_5_joins']}")
    _bar(c, 930, 1244, 8 * rv["moved_when_sched_5_joins"], 22, "green",
         f"rendezvous: {rv['moved_when_sched_5_joins']}")
    sj, st = p["skew_by_job_id"], p["skew_by_tenant"]
    _para(c, 930, 1294, f"Jobs in the busiest partition over the mean: {sj['max_over_mean']:.2f} when partitioned by "
                        f"job id, {st['max_over_mean']:.1f} by tenant (one big tenant lands on one partition). A "
                        f"pause that races a fire is caught by the job's version: runs after the pause "
                        f"{p['pause_race_without_version_check']['runs_created_after_pause']} without the check, "
                        f"{p['pause_race_with_version_check']['runs_created_after_pause']} with it.", 830, 15, step=21)


def scaling() -> Canvas:
    c = Canvas(1580, "Job scheduler at scale: a simulated day, herds, catch-up storms, fairness",
               "Simulations drive the real store, scheduler nodes and queue on a virtual clock; numbers from "
               "tests/regression/golden/.")
    _day_panel(c)
    _midnight_panel(c)
    _outage_panel(c)
    _fair_panel(c)
    legend(c, [("red", "naive / harmed"), ("blue", "WFQ only"), ("green", "recommended / fair"),
               ("amber", "without fencing"), ("teal", "WFQ + quota")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

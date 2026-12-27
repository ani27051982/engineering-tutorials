"""Diagrams of system-design/scalability/control-plane-data-plane (Java): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
scalability/control-plane-data-plane/tests/regression/golden/*.json, so the images show what
the lesson code produced: the bytes of the file, the cold starts, the refused files, the hour
without a control plane, the simulated day and the capacity plan.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "scalability/control-plane-data-plane"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=15):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 2)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _num(v):
    return f"{v:,.2f}".rstrip("0").rstrip(".") if isinstance(v, float) else f"{v:,}"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1330, "Control plane and data plane: the admin system may be down",
               "scalability/control-plane-data-plane/ (Java 21, JDK only). No request ever waits for anything above the "
               "lowest row.")
    # Control plane.
    zone(c, 300, 140, 1400, 480, "Control plane: changes things; allowed to be down", "purple")
    op = box(c, 40, 200, 240, 330, "Operators", ["viewer, editor,", "publisher"], "gray", line_size=16)
    ag = box(c, 320, 200, 560, 330, "Admin gateway", ["own login, roles,", "rate limit, audit log"], "blue", title_size=20,
             line_size=16)
    sv = box(c, 610, 200, 850, 330, "Settings service", ["draft, check, publish;", "rollback = new version"], "purple",
             title_size=20, line_size=16)
    db = box(c, 900, 200, 1120, 330, "Database", ["versions, by", "compare-and-set; lease"], "purple", title_size=20,
             line_size=16)
    pb = box(c, 1170, 200, 1380, 330, "Publisher (2)", ["one works; signs a", "full file each round"], "green", title_size=20,
             line_size=16)
    ro = box(c, 740, 390, 1080, 460, "Rollout controller", ["first group, then all, or back"], "green", title_size=19, line_size=15)
    zone(c, 1440, 140, 1780, 480, "Emergency door", "red")
    oc = box(c, 1470, 190, 1750, 250, "On call, own login", [], "gray", title_size=18)
    st = box(c, 1470, 320, 1750, 440, "Stop list tool", ["own signing key;", "needs only the store"], "red", title_size=20,
             line_size=16)
    # Object store.
    zone(c, 300, 580, 1780, 740, "Object store: the only thing that both planes share", "amber")
    rp = box(c, 680, 620, 960, 720, "Reports", ["one small object", "per data server"], "amber", title_size=19, line_size=16)
    fl = box(c, 1060, 620, 1390, 720, "Pointer -> settings file", ["always the same size; signed", "one pair per group"],
             "amber", title_size=19, line_size=16)
    sl = box(c, 1470, 620, 1750, 720, "Stop list", ["always 32 KB; signed"], "amber", title_size=19, line_size=16)
    # Data plane.
    zone(c, 20, 830, 1780, 1240, "Data plane: serves the customers from its own memory", "teal")
    cu = box(c, 40, 930, 210, 1050, "Customers", ["key per", "customer"], "gray", title_size=20, line_size=16)
    lb = box(c, 260, 930, 430, 1050, "Balancer", ["only servers", "that are ready"], "blue", title_size=20, line_size=16)
    zone(c, 480, 880, 1380, 1200, "Each of many data servers", "teal", size=17)
    gw = box(c, 500, 930, 800, 1150, "Data gateway", ["key -> customer, stop list", "limit per customer", "route, feature switches",
                                                      "breaker per backend server", "signs the call"], "teal", line_size=16)
    a = box(c, 900, 930, 1360, 1020, "Agent (next to the requests)", ["reads, checks, saves, swaps; never older"], "teal",
            title_size=19, line_size=16)
    mem = box(c, 900, 1090, 1040, 1180, "Memory", ["one version", "per request"], "purple", title_size=18, line_size=15)
    dk = box(c, 1070, 1090, 1200, 1180, "Disk", ["last good", "file"], "purple", title_size=18, line_size=15)
    im = box(c, 1230, 1090, 1360, 1180, "Image", ["file of the", "release"], "purple", title_size=18, line_size=15)
    backs = [box(c, 1470, y, 1760, y + 70, t, ["accepts signed calls only"], "teal", title_size=18, line_size=15)
             for y, t in ((880, "Catalog servers"), (980, "Orders servers"), (1080, "Payments servers"))]

    # The way of a change.
    c.arrow([(op.x1, op.cy), (ag.x0, op.cy)])
    c.arrow([(ag.x1, op.cy), (sv.x0, op.cy)])
    c.arrow([(sv.x1, op.cy), (db.x0, op.cy)], both=True)
    c.arrow([(db.x1, op.cy), (pb.x0, op.cy)])
    c.arrow([(990, ro.y0), (990, db.y1)], both=True)
    c.arrow([(oc.cx, oc.y1), (oc.cx, st.y0)])
    c.arrow([(1275, pb.y1), (1275, fl.y0)])
    c.text_c(1275, 535, "write aside, then move the pointer", 15, color=QUIET, bg=WHITE)
    c.arrow([(st.cx, st.y1), (st.cx, sl.y0)])
    c.text_c(st.cx, 535, "compare-and-set", 15, color=QUIET, bg=WHITE)
    c.arrow([(920, rp.y0), (920, ro.y1)], dash=True)
    c.text_c(920, 535, "versions, failed requests", 15, color=QUIET, bg=WHITE)
    # Agents.
    c.arrow([(1225, fl.y1), (1225, a.y0)], dash=True)
    c.text_c(1225, 785, "every 5 s, changed or not", 15, color=QUIET, bg=WHITE)
    c.arrow([(sl.cx, sl.y1), (sl.cx, 785), (1425, 785), (1425, 975), (a.x1, 975)], dash=True)
    c.text_c(1540, 785, "every second", 15, color=QUIET, bg=WHITE)
    c.arrow([(920, a.y0), (920, rp.y1)])
    c.text_c(920, 785, "its own report", 15, color=QUIET, bg=WHITE)
    c.arrow([(1135, a.y1), (1135, dk.y0)], both=True)
    c.text_c(1135, 1055, "1. save", 15, color=QUIET, bg=WHITE)
    c.arrow([(970, a.y1), (970, mem.y0)])
    c.text_c(970, 1055, "2. use", 15, color=QUIET, bg=WHITE)
    c.arrow([(1295, im.y0), (1295, a.y1)])
    c.text_c(1295, 1055, "cold start", 15, color=QUIET, bg=WHITE)
    # Requests.
    c.arrow([(cu.x1, cu.cy), (lb.x0, cu.cy)])
    c.arrow([(lb.x1, cu.cy), (gw.x0, cu.cy)])
    c.arrow([(mem.x0, 1135), (gw.x1, 1135)])
    c.text_c(850, 1108, "read once", 15, color=QUIET, bg=WHITE)
    for b in backs:
        c.arrow([(650, gw.y1), (650, 1220), (1448, 1220), (1448, b.cy), (b.x0, b.cy)])
    c.text_c(1240, 1220, "signed call", 15, color=QUIET, bg=WHITE)
    legend(c, [("gray", "people"), ("blue", "doors"), ("purple", "settings"), ("green", "publish"), ("red", "emergency"), ("amber", "shared"),
               ("teal", "serves requests"), ("arrow", "call or write"), ("dash", "polled")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _file_panel(c: Canvas) -> None:
    d = _g("constant_work")
    zone(c, 20, 140, 1780, 430, "1. The settings file always has the same size (constant_work.json)", "amber")
    parts = [("header, 128 bytes", 230, "blue"), ("64 backends", 130, "teal"), ("128 routes", 130, "teal"),
             ("10,000 customers of 128 bytes each, used or not", 560, "purple"), ("64 switches", 130, "teal"), ("SHA-256", 120, "green"),
             ("Ed25519", 120, "green")]
    x = 60
    for label, w, kind in parts:
        stroke, fill = PAL[kind]
        c.rect(x, 190, x + w, 250, 4, fill, stroke, 2)
        c.text_c(x + w / 2, 220, label, 16)
        x += w + 4
    c.text(60, 262, "version, time, group, key id,", 15, color=QUIET)
    c.text(60, 282, "last confirmed deletion, counts", 15, color=QUIET)
    c.text(x - 8, 262, "over everything before", 15, color=QUIET, anchor="r")
    y = 326
    for n, key in ((10, "file_bytes_10_customers"), (10_000, "file_bytes_10000_customers")):
        c.text(60, y, f"{n:,} customers", 17)
        _bar(c, 240, y - 2, 900, 28, "purple", f"{d[key]:,} bytes", 17)
        w = 900 * n / 10_000
        c.rect(240, y - 2, 240 + max(w, 2), y + 26, 4, PAL["purple"][0], PAL["purple"][0], 1)
        y += 40
    _para(c, 1360, 322, "Dark: slots in use. Reading and hashing cost the same on every day. The checks grow with the "
                         "slots in use, up to a known limit.", 390, 16)


def _cold_panel(c: Canvas) -> None:
    d = _g("cold_start")
    zone(c, 20, 450, 890, 960, "2. A server starts, and there is no control plane (cold_start.json)", "purple")
    for x, h in ((40, "disk"), (160, "store"), (260, "serves"), (520, "written"), (700, "ready after")):
        c.text(x, 494, h, 16, bold=True)
    y = 526
    kinds = {"store": "green", "disk": "blue", "image": "amber", "": "red"}
    for r in d["starts"]:
        c.text(40, y + 5, r["disk"] if r["image"] != "none" else "empty", 16)
        c.text(160, y + 5, r["store"], 16)
        chip(c, 260, y, f"version {r['version']} from {r['from']}" if r["ready"] else "nothing: not ready", kinds[r["from"]], size=16,
             h=30, pad=12)
        if r["ready"]:
            m = r["age_minutes"]
            c.text(520, y + 5, f"{m} minutes ago" if m < 120 else f"{round(m / 1440)} days ago", 16)
            c.text(700, y + 5, f"{r['start_took_ms']:,} ms", 16)
        else:
            c.text(520, y + 5, "no release image; gets no traffic", 16, color=QUIET)
        y += 38
    n = d["nothing_at_all"]
    f = d["fleet"][1]
    _para(c, 40, y + 6, f"The newest good file wins. The one with nothing is ready {_num(round(n['ready_ms_after_that'] / 1000, 1))} s after the store is back. "
                        f"Of {f['servers']} servers that start at once without a store, {f['from_disk']} use their disk, {f['from_image']} the image, and "
                        f"{f['failed_requests']} requests fail.", 830, 16)


def _bad_panel(c: Canvas) -> None:
    d = _g("bad_files")
    zone(c, 910, 450, 1780, 960, "3. Files that no server believes (bad_files.json)", "red")
    for x, h in ((930, "file"), (1235, "stopped by"), (1390, "without any check")):
        c.text(x, 494, h, 16, bold=True)
    y = 526
    for r in d["files"]:
        c.text(930, y + 5, r["file"], 16)
        chip(c, 1235, y, r["refused_by"], "green", size=16, h=30, pad=12, bold=True)
        c.text(1390, y + 5, r["without_any_check"], 16, color=PAL["red"][0])
        y += 40
    a, b = d["two_publishers"]
    _para(c, 930, y + 8, f"The publisher was killed after each of its {len(d['publisher_dies'])} steps: nobody ever read half a file. A publisher that wakes "
                         f"up too late is {a['sleeper_ends_with']}. Without compare-and-set it would hand version {b['new_server_has']} to every "
                         f"new server, while the others have {b['running_server_has']}.", 830, 16)


def _down_panel(c: Canvas) -> None:
    d = _g("control_plane_down")
    zone(c, 20, 980, 1780, 1330, "4. The control plane is away for an hour (control_plane_down.json): failed requests per 10 minutes", "blue")
    for x0, restart, title in ((40, False, "no server restarts"), (920, True, f"all servers restart after {d['restart_after_minutes']} minutes")):
        c.text(x0, 1024, title, 17, bold=True)
        y = 1062
        for r in d["rows"]:
            if r["all_servers_restarted"] != restart:
                continue
            c.text(x0, y + 4, r["way"], 16)
            for i, p in enumerate(r["failed_pct_per_10_minutes"]):
                stroke, fill = PAL["red" if p > 0 else "green"]
                c.rect(x0 + 330 + i * 56, y, x0 + 382 + i * 56, y + 30, 4, fill, stroke, 2)
                c.text_c(x0 + 356 + i * 56, y + 15, f"{p:.0f}%", 14)
            c.text(x0 + 790, y + 4, f"{r['failed']:,}", 16, anchor="l")
            y += 42
    _para(c, 40, 1284, "The first field is before the outage, the last one after it. A copy in memory is enough until servers restart, and in an outage "
                       "somebody often restarts servers. The number on the right: failed requests of 9,600.", 1720, 16)


def algorithms() -> Canvas:
    c = Canvas(1415, "Control plane and data plane: one file, cold starts, bad files, an hour alone",
               "Every number is read from scalability/control-plane-data-plane/tests/regression/golden/ (virtual clock, fixed seeds).")
    _file_panel(c)
    _cold_panel(c)
    _bad_panel(c)
    _down_panel(c)
    legend(c, [("green", "good, newest, checks"), ("blue", "own disk / header"), ("amber", "release image"), ("red", "fails / not ready"),
               ("purple", "customers"), ("teal", "backends, routes, switches")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _day_panel(c: Canvas) -> None:
    d = _g("day")
    cfg = d["config"]
    zone(c, 20, 140, 1780, 540, "1. One day of 200 data servers (day.json, a model)", "blue")
    _para(c, 40, 176, f"{cfg['requests_per_second']:,} requests/s, a storm of {cfg['storm_changes']:,} changes in {cfg['storm_s']} s, {cfg['outage_minutes']} "
                      f"minutes without control plane with a restart of all servers inside, and one broken entry for {cfg['bad_entry_minutes']} minutes.",
          1720, 16)
    for x, h in ((40, "design"), (380, "failed requests"), (720, "work, mean"), (870, "busiest second, entries"), (1240, "sent a day"),
                 (1390, "change everywhere"), (1580, "worst in the storm")):
        c.text(x, 224, h, 16, bold=True)
    top = max(r["failed"] for r in d["rows"])
    peak = max(r["control_plane_entries_asked_for_in_the_busiest_second"] for r in d["rows"])
    y = 262
    for r, kind in zip(d["rows"], ("red", "red", "amber", "green")):
        c.text(40, y + 4, r["way"], 16)
        _bar(c, 380, y, 200 * r["failed"] / top, 28, "red" if r["failed"] else "green", f"{r['failed']:,}", 16)
        c.text(720, y + 4, f"{r['control_plane_entries_per_second_mean']:,}/s", 16)
        v = r["control_plane_entries_asked_for_in_the_busiest_second"]
        _bar(c, 870, y, 240 * v / peak, 28, kind if v > cfg["control_plane_entries_per_second"] else "green", f"{v:,}", 16)
        c.text(1240, y + 4, f"{_num(round(r['gigabytes_to_the_servers'], 1))} GB", 16)
        c.text(1390, y + 4, f"{_num(r['change_everywhere_after_s_median'])} s", 16)
        c.text(1580, y + 4, f"{_num(r['change_everywhere_after_s_worst_in_the_storm'])} s", 16)
        y += 44
    a, b = d["rows"][2], d["rows"][3]
    _para(c, 40, y + 14, f"The copy on disk saves the outage, with either way of sending. The full file saves the control plane: {b['control_plane_entries_asked_for_in_the_busiest_second']:,} "
                         f"entries in every busy second instead of up to {d['rows'][1]['control_plane_entries_asked_for_in_the_busiest_second']:,}; it can do "
                         f"{cfg['control_plane_entries_per_second']:,}. The price: {b['gigabytes_to_the_servers'] / 1000:.1f} TB a day instead of "
                         f"{a['gigabytes_to_the_servers']} GB, and one broken entry holds up every other change "
                         f"({b['change_everywhere_after_s_worst_with_the_bad_entry']:.0f} s).", 1720, 16)


def _work_panel(c: Canvas) -> None:
    d = _g("constant_work")
    zone(c, 20, 560, 890, 960, "2. One minute of work for the control plane (constant_work.json)", "green")
    top = max(r["entries_of_the_control_plane"] for r in d["minutes"])
    y = 610
    for r in d["minutes"]:
        full = r["design"] == "full file"
        c.text(40, y, f"{r['design']}: {r['when']}", 16)
        b = r["bytes_to_the_servers"]
        sent = f"{b / 1e6:,.0f} MB" if b > 1e6 else f"{b / 1e3:,.1f} KB"
        _bar(c, 40, y + 24, 430 * r["entries_of_the_control_plane"] / top, 26, "green" if full else "amber",
             f"{r['entries_of_the_control_plane']:,} entries; {sent} sent", 16)
        y += 66
    _para(c, 40, y + 4, f"On a quiet day the full file is a waste. In bytes it pays only above {d['changes_a_minute_with_the_same_bytes']:,} changes a "
                        "minute. What it buys is that there is no other kind of minute.", 830, 16)


def _wait_panel(c: Canvas) -> None:
    d = _g("what_waits")
    zone(c, 910, 560, 1780, 960, "3. A key leaks while the control plane is away (what_waits.json)", "red")
    for x, h in ((930, "remedy"), (1190, "leaked key works for"), (1490, "good customers out for")):
        c.text(x, 604, h, 16, bold=True)
    y = 640
    for r in d["revoked_key"]:
        c.text(930, y + 4, r["remedy"], 16)
        for x, key in ((1190, "leaked_key_works_for_minutes"), (1490, "good_customers_out_for_minutes")):
            v = r[key]
            _bar(c, x, y, 160 * v / d["outage_minutes"], 28, "red" if v else "green", f"{_num(v)} min", 16)
        y += 44
    w = d["waits"][0]
    _para(c, 930, y + 12, f"Short-lived keys need the control plane to renew them, so they bring the dependency back. A stop list with a writer of its own does "
                          f"not. Everything else waits: a new customer {_num(w['works_after_minutes'])} minutes, and nobody else notices.", 830, 16)


def _capacity_panel(c: Canvas) -> None:
    d = _g("capacity")
    zone(c, 20, 980, 1780, 1330, "4. Capacity plan (capacity.json)", "purple")
    rows = [("Customers", "customers", ""), ("Data servers", "servers", ""), ("Settings file", "file_megabytes", " MB"),
            ("Per server", "mbit_per_second_per_server", " Mbit/s"), ("From the store", "gbit_per_second_from_the_store", " Gbit/s"),
            ("The same in cells of size 1x", "gbit_per_second_in_cells_of_1x", " Gbit/s"), ("Relays at 3 Gbit/s", "relays", "")]
    for i, p in enumerate(d["plans"]):
        c.text(500 + i * 190, 1018, p["level"], 18, bold=True, anchor="r")
    y = 1050
    for name, key, unit in rows:
        c.text(40, y, name, 17)
        for i, p in enumerate(d["plans"]):
            c.text(500 + i * 190, y, f"{_num(p[key])}{unit}", 17, anchor="r")
        y += 36
    x = 960
    chip(c, x, 1030, "10x", "purple", size=17, h=32, bold=True)
    y = _para(c, x + 84, 1032, "Ten times the servers read a file of ten times the size: a hundred times the bytes. Put a layer of relays between store and "
                               "servers, or read every 10 seconds.", 690, 16)
    chip(c, x, y + 18, "100x", "purple", size=17, h=32, bold=True)
    y = _para(c, x + 84, y + 20, "One file for a million customers is over. Split servers and customers into cells of size 1x, each with a file of its own: "
                                 "bytes grow with the customers again, and no longer with their square.", 690, 16)
    _para(c, x, y + 18, f"One file for everybody makes sense up to about {_g('constant_work')['largest_file_for_1_pct_of_1_gbit_bytes'] / 1e6:.2f} MB, if "
                        f"a server may spend 1% of a 1 Gbit/s link on it.", 770, 16)


def scaling() -> Canvas:
    c = Canvas(1415, "Control plane and data plane: what constant work costs, and what waits",
               "Every number is read from scalability/control-plane-data-plane/tests/regression/golden/ (virtual clock, fixed seeds).")
    _day_panel(c)
    _work_panel(c)
    _wait_panel(c)
    _capacity_panel(c)
    legend(c, [("green", "constant / nothing fails"), ("amber", "grows with the changes"), ("red", "fails / still works for a thief"), ("purple", "plan")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

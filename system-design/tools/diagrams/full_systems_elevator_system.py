"""Diagrams of system-design/full-systems/elevator-system (Rust): architecture, algorithms, scaling.

Every number drawn is read from
full-systems/elevator-system/tests/regression/golden/*.json, so the images
show what the lesson code produced: one car's trip and its refusals, the
dispatchers on the same traffic, starvation and ageing, parking, the
controller failover with and without fencing, the fleet in the cloud, the
capacity plans and the whole-day load test.

Author: Animesh Kumar Dubey
"""

from render_diagrams import (EDGE, INK, PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone)

PATTERN = "full-systems/elevator-system"

GRID = (226, 230, 236)

CONFIGS = ["nearest car", "collective (LOOK)", "ETD", "destination dispatch", "ETD + zoning"]
CONFIG_KIND = {"nearest car": "red", "collective (LOOK)": "amber", "ETD": "blue", "destination dispatch": "green",
               "ETD + zoning": "purple"}
SHORT = {"nearest car": "nearest", "collective (LOOK)": "collective", "ETD": "ETD", "destination dispatch": "DD",
         "ETD + zoning": "ETD+zones"}


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22, bold=False):
    for line in wrap(s, size, width, bold):
        c.text(x, y, line, size, color=color, bold=bold)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 1.8)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _vbar(c: Canvas, x, base, w, h, kind):
    stroke, fill = PAL[kind]
    c.rect(x, base - max(h, 2), x + w, base, 3, fill, stroke, 1.6)


def _axis_y(c: Canvas, x0, x1, y0, y1, vmax, step, unit, size=13):
    v = 0
    while v <= vmax + 1e-9:
        y = y1 - (y1 - y0) * v / vmax
        c.line([(x0, y), (x1, y)], GRID, 1.2)
        c.text(x0 - 8, y - line_height(size) / 2, f"{v:g}{unit}", size, color=QUIET, anchor="r")
        v += step
    c.line([(x0, y0), (x0, y1), (x1, y1)], EDGE, 1.8)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    fo = _g("controller_failover")
    crash = next(r for r in fo["cases"] if r["case"] == "primary crashes at 200 s")
    fl = _g("fleet_and_capacity")
    tele = fl["telemetry_one_building_one_day"]["careful"]
    c = Canvas(1295, "Elevator group controller: one building, then a fleet of buildings in the cloud",
               "full-systems/elevator-system/ (Rust, std only). 40 floors, 8 cars of 21 people / 1,600 kg at 5 m/s; "
               "two controllers share a lease; cars check fencing tokens.")
    green, teal = PAL["green"][0], PAL["teal"][0]

    zone(c, 20, 140, 350, 810, "Inputs in the building", "gray")
    k = box(c, 40, 190, 330, 320, "Lobby kiosks", ["destination dispatch:", "\"I go to 25\" ->", "\"take car C\""],
            "gray", title_size=19, line_size=16)
    h = box(c, 40, 345, 330, 450, "Hall buttons", ["up / down per floor", "(collective control)"], "gray",
            title_size=19, line_size=16)
    p = box(c, 40, 475, 330, 580, "Car panels", ["car calls: floor buttons", "inside a car"], "gray",
            title_size=19, line_size=16)
    op = box(c, 40, 610, 330, 790, "Operators", ["fire alarm, power state,", "breakdown, sensor fault,",
                                                  "crash a controller", "(/v1/admin/...)"], "red",
             title_size=19, line_size=16)

    api = box(c, 410, 185, 690, 790, "HTTP API (server.rs)",
              ["POST /v1/destination-", "requests, Idempotency-Key:", "202, a retry gets 200", "",
               "POST /v1/hall-calls", "POST /v1/cars/{car}/car-calls", "", "GET /v1/destination-",
               "requests/{id}", "GET /v1/cars/{car}", "GET /v1/status", "", "POST /v1/admin/...", "",
               "GET /metrics, /health", "X-Request-Id on every", "response, JSON log lines"], "blue",
              title_size=19, line_size=16)

    zone(c, 800, 140, 1300, 810, "Group controller (election.rs, sim.rs, dispatch.rs)", "purple", size=17)
    a = box(c, 820, 185, 1040, 295, "ctl-a (leader)", ["holds the lease, token 1", "dispatches: 100 ms"],
            "purple", title_size=18, line_size=16)
    b = box(c, 1060, 185, 1280, 295, "ctl-b (standby)", ["tries the lease: 1 s", "takes over: token 2"],
            "purple", title_size=18, line_size=16)
    ls = box(c, 900, 345, 1280, 445, "Lease store", [f"TTL {crash['ttl_s']:g} s, renew 1 s; a crash at 200 s is",
                                                     f"taken over {crash['leaderless_s']:g} s later (leaderless gap)"],
             "amber", title_size=18, line_size=16)
    d = box(c, 820, 485, 1280, 620, "Dispatcher (Strategy pattern)",
            ["nearest car | collective (LOOK) | ETD cost |", "destination dispatch, zoning, parking, ageing",
             "every command carries the leader's token"], "purple", title_size=18, line_size=16)
    m = box(c, 820, 680, 1280, 790, "Building model and modes",
            ["cars, waiting people, hall calls, call -> car;", "normal | fire recall | power loss (car by car)"],
            "amber", title_size=18, line_size=16)

    zone(c, 1410, 140, 1780, 810, "8 car controllers (car.rs)", "green")
    for i, name in enumerate("ABCDEFGH"):
        col, row = i % 2, i // 2
        x0, y0 = 1428 + col * 172, 185 + row * 84
        st = ["idle", "moving_up", "doors_open", "moving_down", "doors_closing", "out_of_service", "idle",
              "doors_opening"][i]
        box(c, x0, y0, x0 + 162, y0 + 72, f"car {name}", [st], "red" if st == "out_of_service" else "green",
            title_size=17, line_size=16)
    _para(c, 1428, 530, "Each car refuses unsafe commands itself: never move with doors open, never open between "
                        "floors, never board past 21 people or 1,600 kg, and ignore any command whose fencing "
                        "token is older than the newest it has seen.", 340, 16, step=23)
    c.text(1428, 700, "Commands carry the token:", 16, bold=True, color=green)
    c.text(1428, 727, "\"car C: stop at 25, token 1\"", 16, color=QUIET, mono=True)

    for q in (k, h, p):
        c.arrow([(q.x1, q.cy), (api.x0, q.cy)])
    c.arrow([(op.x1, op.cy), (api.x0, op.cy)], dash=True)
    c.arrow([(api.x1, 240), (a.x0, 240)], dash=True)
    c.text_c(745, 224, "crash,", 16, color=QUIET)
    c.text_c(745, 256, "restart", 16, color=QUIET)
    c.arrow([(api.x1, 713), (m.x0, 713)])
    c.text_c(745, 699, "calls, reads", 16, color=QUIET)
    c.arrow([(api.x1, 757), (m.x0, 757)], dash=True)
    c.text_c(745, 773, "fire, power", 16, color=QUIET)

    c.arrow([(970, a.y1), (970, ls.y0)])
    c.text(980, 310, "renew", 16, color=QUIET)
    c.arrow([(b.cx, b.y1), (b.cx, ls.y0)])
    c.text(b.cx + 10, 310, "try to take", 16, color=QUIET)
    c.arrow([(860, a.y1), (860, d.y0)])
    c.arrow([(960, m.y0), (960, d.y1)])
    c.text(970, 640, "calls, car views", 16, color=QUIET)
    c.arrow([(1140, d.y1), (1140, m.y0)])
    c.text(1150, 640, "call -> car", 16, color=QUIET)
    c.arrow([(d.x1, d.cy), (1410, d.cy)])
    c.text_c(1354, d.cy - 15, "command", 16, color=QUIET)
    c.text_c(1354, d.cy + 15, "+ token", 16, color=QUIET)
    c.arrow([(1410, m.cy), (m.x1, m.cy)], dash=True, color=green)
    c.text_c(1354, m.cy - 15, "status", 16, color=green)

    zone(c, 20, 860, 1300, 1165, "Cloud (a model, not part of the service): many buildings, partitioned by building (fleet.rs)", "teal")
    eg = box(c, 1410, 870, 1780, 1165, "Edge gateway per building",
             ["sequence numbers and", "cumulative counters,", "store and forward while",
              "the link is down:", "", "a buffer of 10,000 events,", "the oldest is dropped first"], "teal",
             title_size=18, line_size=16)
    ing = box(c, 940, 910, 1280, 1060, "Ingest (partitioned)",
              [f"{fl['fleet']['partitions']} partitions, key = building", "partition table, not hash mod N",
               "dedupe by (car, seq)"], "blue", title_size=18, line_size=16)
    store = box(c, 500, 910, 850, 1060, "Car state + counters", ["last sequence number and", "latest status per car,",
                                                                 "door cycles"], "amber", title_size=18,
                line_size=16)
    al = box(c, 40, 910, 410, 1060, "Predictive maintenance",
             ["alert when door cycles reach",
              f"{fl['maintenance_alerts_7_days']['service_every_door_cycles']:,} within "
              f"{fl['maintenance_alerts_7_days']['alert_window_days']:g} days",
              "one alert per car per interval"], "teal", title_size=18, line_size=16)
    c.arrow([(eg.cx, 810), (eg.cx, eg.y0)], dash=True, color=teal)
    c.text(eg.cx + 12, 838, "telemetry", 16, color=teal)
    c.arrow([(eg.x0, ing.cy), (ing.x1, ing.cy)], dash=True, color=teal)
    c.text_c(1354, ing.cy - 15, "events", 16, color=teal)
    c.arrow([(ing.x0, ing.cy), (store.x1, ing.cy)])
    c.text_c((ing.x0 + store.x1) / 2, ing.cy - 15, "apply", 16, color=QUIET)
    c.arrow([(store.x0, store.cy), (al.x1, al.cy)])
    c.text_c((store.x0 + al.x1) / 2, ing.cy - 15, "cycles", 16, color=QUIET)
    _para(c, 40, 1078,
          f"One simulated day of one building over a bad link (5% duplicated, 10% late, offline 06:00 to 08:00): "
          f"{tele['events_produced']:,} events, {tele['deliveries']:,} deliveries, and the cloud's door-cycle count "
          f"is exact ({tele['cloud_door_cycles']:,}). The per-building controller keeps running when the cloud is "
          "unreachable: the cloud only watches, it never dispatches.", 1240, 17, step=25)
    legend(c, [("gray", "inputs"), ("blue", "API and ingest"), ("purple", "controller"), ("green", "cars"),
               ("amber", "stored state"), ("teal", "edge and cloud"), ("red", "operators, faults"),
               ("arrow", "call / data"), ("dash", "operator action"), ("dash-green", "car status"),
               ("dash-teal", "telemetry")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _state_panel(c: Canvas) -> None:
    t = _g("car_trip")
    zone(c, 20, 140, 890, 820, "1. One car: states, a trip, and what it refuses (car_trip.json)", "teal")
    # the frame holds the six states of normal service: Fault and FireRecall leave from any of them
    c.rect(38, 184, 872, 390, 14, (255, 255, 255), PAL["gray"][0], 1.5)
    top, low = (204, 246), (328, 370)
    bu = box(c, 52, top[0], 192, top[1], "moving_up", [], "teal", title_size=15)
    bd = box(c, 52, low[0], 192, low[1], "moving_down", [], "teal", title_size=15)
    bi = box(c, 292, top[0], 392, low[1], "idle", [], "gray", title_size=17)
    bo = box(c, 490, top[0], 642, top[1], "doors_opening", [], "teal", title_size=15)
    bc = box(c, 490, low[0], 642, low[1], "doors_closing", [], "teal", title_size=15)
    bp = box(c, 736, top[0], 860, low[1], "doors_open", [], "teal", title_size=15)
    bx = box(c, 100, 448, 310, 490, "out_of_service", [], "red", title_size=15)
    bf = box(c, 374, 448, 584, 490, "fire_service", [], "red", title_size=15)
    red = PAL["red"][0]
    for b in (bu, bd):
        c.arrow([(b.x1, b.cy), (bi.x0, b.cy)], both=True)
    c.arrow([(bi.x1, bo.cy), (bo.x0, bo.cy)])
    c.arrow([(bo.x1, bo.cy), (bp.x0, bo.cy)])
    c.arrow([(bp.x0, bc.cy), (bc.x1, bc.cy)])
    c.arrow([(bc.x0, bc.cy), (bi.x1, bc.cy)])
    c.arrow([(bc.cx, bc.y0), (bc.cx, bo.y1)])
    c.arrow([(140, 390), (140, bx.y0)], color=red)
    c.arrow([(540, 390), (540, bf.y0)], color=red)
    c.arrow([(bf.x0, 478), (bx.x1, 478)], color=red)
    c.arrow([(302, bx.y0), (302, bi.y1)])
    c.arrow([(382, bf.y0), (382, bi.y1)])
    for x, y, ev in ((240, 273, "to: Depart"), (238, 299, "back: Arrived"), (441, 242, "OpenDoors"),
                    (441, 304, "DoorsFully"), (441, 330, "Closed"), (690, 242, "DoorsFully"), (690, 264, "Open"),
                    (690, 330, "CloseDoors"), (600, 287, "Reopen"), (166, 419, "Fault"), (271, 419, "Repair"),
                    (425, 419, "FireReset"), (592, 419, "FireRecall"), (342, 459, "Fault")):
        c.text_c(x, y, ev, 15, color=QUIET)
    _para(c, 640, 412, "Every state in the frame accepts Fault and FireRecall. A broken car stays out of service in a fire recall.",
          225, 15, step=21)
    dy = 125
    c.text(40, 395 + dy, "Trip of one car (floor over time): two passengers, 0 -> 30 and 10 -> 20.", 15, bold=True)
    gx0, gx1, gy0, gy1 = 90, 860, 428 + dy, 540 + dy
    tr = t["trace"]
    tmax = tr[-1]["t_s"]
    for f in (0, 10, 20, 30):
        y = gy1 - (gy1 - gy0) * f / 30
        c.line([(gx0, y), (gx1, y)], GRID, 1.2)
        c.text(gx0 - 8, y - line_height(13) / 2, f"{f}", 13, color=QUIET, anchor="r")
    pts = []
    for r in tr:
        x = gx0 + (gx1 - gx0) * r["t_s"] / tmax
        y = gy1 - (gy1 - gy0) * r["floor"] / 30
        if r["state"].startswith("moving") and pts:
            pts.append((x, pts[-1][1]))
        pts.append((x, y))
    c.line(pts, PAL["teal"][0], 3)
    for r in tr:
        if r["state"] == "doors_open":
            x = gx0 + (gx1 - gx0) * r["t_s"] / tmax
            y = gy1 - (gy1 - gy0) * r["floor"] / 30
            c.circle(x, y, 6, INK)
    c.text(gx1, gy1 + 8, f"{tmax:g} s", 13, color=QUIET, anchor="r")
    c.text(gx0, gy1 + 8, "0 s", 13, color=QUIET)
    pa = t["passengers"]
    c.text(gx0 + 70, gy1 + 8, f"waits {pa[0]['wait_s']:g} s and {pa[1]['wait_s']:g} s; dots: doors open "
                              f"({t['door_cycles']} cycles)", 13, color=QUIET)
    y = 575 + dy
    c.text(40, y, "Refused by the car itself:", 15, bold=True)
    names = {"InvalidTransition(DoorsOpen, Depart(Up))": "depart, doors open",
             "DoorsNotClosed": "drive, doors open", "OverCapacityPeople": "22nd person",
             "OverCapacityKg": "past 1,600 kg", "NotLevel": "open between floors",
             "InvalidTransition(Idle, Arrived)": "arrive while idle"}
    x, y = 40, y + 30
    for r in t["refusals"]:
        s = names.get(r["result"], r["result"])
        w = chip(c, x, y, s, "red", size=14, h=28, pad=9)
        x = w.x1 + 10
        if x > 700:
            x, y = 40, y + 38


def _comparison_panel(c: Canvas) -> None:
    d = _g("dispatch_comparison")
    zone(c, 910, 140, 1780, 820, "2. Same traffic, five dispatchers: average wait, p95 tick (dispatch_comparison.json)",
         "gray", size=17)
    _para(c, 930, 178, f"{d['building']}; 30 minutes of each pattern. Bars: average wait; tick: p95.", 830, 15,
          step=21)
    x0, x1, y0, y1 = 990, 1760, 225, 700
    vmax = 400
    _axis_y(c, x0, x1, y0, y1, vmax, 100, " s")
    pats = [b["pattern"] for b in d["best"]]
    gw = (x1 - x0) / len(pats)
    bw = 24
    for i, pat in enumerate(pats):
        gx = x0 + i * gw + (gw - bw * 5 - 4 * 4) / 2
        for j, cfg in enumerate(CONFIGS):
            r = next(r for r in d["runs"] if r["pattern"] == pat and r["config"] == cfg)
            bx = gx + j * (bw + 4)
            h = (y1 - y0) * r["wait_avg_s"] / vmax
            _vbar(c, bx, y1, bw, h, CONFIG_KIND[cfg])
            ty = y1 - (y1 - y0) * min(r["wait_p95_s"], vmax) / vmax
            c.line([(bx, ty), (bx + bw, ty)], PAL[CONFIG_KIND[cfg]][0], 3)
        c.text(x0 + i * gw + gw / 2, y1 + 8, pat, 14, color=QUIET, anchor="m")
        b = d["best"][i]
        c.text(x0 + i * gw + gw / 2, y1 + 30, f"best: {SHORT[b['lowest_avg_wait']]}", 13, color=QUIET, anchor="m")
    hv = {r["config"]: r for r in d["runs"] if r["pattern"] == "heavy up-peak"}
    _para(c, 930, 768, f"Heavy up-peak: destination dispatch {hv['destination dispatch']['wait_avg_s']:.0f} s "
                            f"average and {hv['destination dispatch']['hc5_peak']} people per 5 min, collective "
                            f"{hv['collective (LOOK)']['wait_avg_s']:.0f} s and {hv['collective (LOOK)']['hc5_peak']}.",
          830, 15, step=21)


def _fair_panel(c: Canvas) -> None:
    f = _g("fairness_and_parking")
    s = f["starvation"]
    zone(c, 20, 840, 890, 1386, "3. Starvation and the ageing fix (fairness_and_parking.json)", "red")
    _para(c, 40, 878, s["building"] + ". Wait of each person at floor 19:", 830, 15, step=21)
    y = 950
    for r, kind in zip(s["runs"], ("red", "green")):
        c.text(40, y, r["dispatcher"], 15, bold=True)
        y += 28
        for w in r["top_floor_waits_s"]:
            _bar(c, 60, y, 0.55 * w, 18, kind, f"{w:g} s", 13)
            y += 23
        y += 10
    p = f["parking"]
    _para(c, 40, y + 4, "Parking idle cars, 06:00 to 08:00, ETD: lobby wait, and km driven.", 830, 15, step=21)
    y += 36
    for r in p["runs"]:
        c.text(40, y + 2, r["parking"], 14)
        _bar(c, 140, y, 25 * r["lobby_wait_avg_s"], 20, "gray",
             f"{r['lobby_wait_avg_s']:g} s at the lobby, {r['km_travelled']:g} km", 13)
        y += 28


def _ddpanel(c: Canvas) -> None:
    d = _g("dispatch_comparison")
    zone(c, 910, 840, 1780, 1386, "4. Why destination dispatch wins the morning rush", "green")
    hv = {r["config"]: r for r in d["runs"] if r["pattern"] == "heavy up-peak"}
    box(c, 930, 885, 1340, 1065, "Collective control",
              ["everyone boards the first car;", "it stops at almost every floor:",
               f"{hv['collective (LOOK)']['stops']:,} stops for {hv['collective (LOOK)']['passengers']:,} people,",
               f"journey {hv['collective (LOOK)']['journey_avg_s']:.0f} s average"], "amber",
              title_size=17, line_size=15)
    box(c, 1360, 885, 1760, 1065, "Destination dispatch",
             ["people say their floor first;", "a car serves a few floors only:",
              f"{hv['destination dispatch']['stops']:,} stops for {hv['destination dispatch']['passengers']:,} people,",
              f"journey {hv['destination dispatch']['journey_avg_s']:.0f} s average"], "green",
             title_size=17, line_size=15)
    y = _para(c, 930, 1085, "ETD cost of giving a new call to car k (dispatch.rs): the extra time it adds for everyone "
                       "already assigned to k, plus the new person's own wait and ride, using the LOOK route the "
                       "car would actually drive. Past 80% of 21 people on that route ETD adds 120 s per extra person; "
                       "destination dispatch, which promises a seat, never plans a car past 90%.", 830, 15, step=21)
    y = _para(c, 930, y + 10, "Fewer stops per round trip means a shorter round trip, so each car comes back to the "
                              "lobby sooner: handling capacity rises and the queue drains. Off-peak, the grouping "
                              "gain disappears and plain ETD does as well or better.", 830, 15, step=21)
    c.text(930, y + 8, "People carried in the busiest 5 minutes, heavy up-peak:", 14, bold=True)
    y += 34
    for cfg in CONFIGS:
        r = hv[cfg]
        c.text(930, y + 1, SHORT[cfg], 13, color=QUIET)
        _bar(c, 1030, y, 2.4 * r["hc5_peak"], 16, CONFIG_KIND[cfg], f"{r['hc5_peak']}", 13)
        y += 21


def algorithms() -> Canvas:
    c = Canvas(1504, "Elevator dispatch: the car, the algorithms, fairness and grouping",
               "Numbers from full-systems/elevator-system/tests/regression/golden/ (virtual clock, seeded, "
               "deterministic).")
    _state_panel(c)
    _comparison_panel(c)
    _fair_panel(c)
    _ddpanel(c)
    legend(c, [("red", "nearest car, refused, starved, out of service"), ("amber", "collective (LOOK)"), ("blue", "ETD"),
               ("green", "destination dispatch, fixed"), ("purple", "ETD + zoning"), ("teal", "car moving, doors"),
               ("gray", "idle car, parking, all dispatchers"), ("arrow", "event, next state"), ("arrow-red", "leaves normal service")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _day_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    zone(c, 20, 140, 1180, 640, "1. A whole working day, hour by hour (loadtest.json)", "blue")
    _para(c, 40, 178, f"{lt['day']}. Bars: people per hour; lines: average wait, ETD and DD.", 1120, 15,
          step=21)
    x0, x1, y0, y1 = 110, 1040, 230, 570
    hours = lt["hourly"][0]["hours"]
    pmax = max(h["passengers"] for h in hours)
    vmax = 60
    _axis_y(c, x0, x1, y0, y1, vmax, 20, " s")
    bw = (x1 - x0) / 24
    for h in hours:
        hh = (y1 - y0) * h["passengers"] / (pmax * 1.15)
        c.rect(x0 + h["hour"] * bw + 4, y1 - hh, x0 + (h["hour"] + 1) * bw - 4, y1, 3, (236, 239, 244), None)
    for series in lt["hourly"]:
        kind = CONFIG_KIND[series["config"]]
        pts = [(x0 + (h["hour"] + 0.5) * bw, y1 - (y1 - y0) * h["wait_avg_s"] / vmax) for h in series["hours"]]
        c.line(pts, PAL[kind][0], 3)
    for hr in range(0, 24, 3):
        c.text(x0 + (hr + 0.5) * bw, y1 + 8, f"{hr:02d}h", 13, color=QUIET, anchor="m")
    peak = max(hours, key=lambda h: h["passengers"])
    c.text(x1 + 10, y0, f"peak {peak['passengers']:,}", 13, color=QUIET)
    c.text(x1 + 10, y0 + 20, f"people at {peak['hour']}h", 13, color=QUIET)
    c.text(x1 + 10, y0 + 60, "ETD", 14, color=PAL["blue"][0], bold=True)
    c.text(x1 + 10, y0 + 82, "DD", 14, color=PAL["green"][0], bold=True)


def _table_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    zone(c, 1200, 140, 1780, 640, "2. The day per dispatcher", "amber")
    cols = [(1220, "dispatcher", "l"), (1500, "avg", "r"), (1580, "p99", "r"), (1660, ">60 s", "r"),
            (1760, "kWh", "r")]
    y = 185
    for x, h, an in cols:
        c.text(x, y, h, 15, bold=True, anchor=an)
    for r in lt["rows"]:
        y += 34
        kind = CONFIG_KIND[r["config"]]
        c.rect(1220, y + 2, 1236, y + 18, 4, PAL[kind][1], PAL[kind][0], 1.6)
        c.text(1244, y, SHORT[r["config"]], 15)
        vals = [f"{r['wait_avg_s']:.1f}", f"{r['wait_p99_s']:.0f}", f"{r['long_wait_pct']:.1f}%",
                f"{r['kwh_regen']:.0f}"]
        for (x, _, an), v in zip(cols[1:], vals):
            c.text(x, y, v, 15, anchor=an, color=QUIET)
    r0 = lt["rows"][0]
    y += 40
    y = _para(c, 1220, y, f"{r0['passengers']:,} trips each, all delivered, 0 invariant violations. Waits in "
                          "seconds; kWh with regenerative drives.", 540, 15, step=21)
    col = next(r for r in lt["rows"] if r["config"] == "collective (LOOK)")
    y = _para(c, 1220, y + 6, f"Without regeneration collective control would draw {col['kwh_no_regen']:.0f} kWh "
                              f"instead of {col['kwh_regen']:.0f}.", 540, 15, step=21)
    y += 10
    c.text(1220, y, "dispatcher", 15, bold=True)
    c.text(1600, y, "p95 8-9h", 15, bold=True, anchor="r")
    c.text(1760, y, "HC5 peak", 15, bold=True, anchor="r")
    for r in lt["rows"]:
        y += 23
        c.text(1244, y, SHORT[r["config"]], 14, color=QUIET)
        c.text(1600, y, f"{r['morning_8_to_9_p95_s']:.0f} s", 14, color=QUIET, anchor="r")
        c.text(1760, y, f"{r['hc5_peak']}", 14, color=QUIET, anchor="r")


def _failover_panel(c: Canvas) -> None:
    fo = _g("controller_failover")
    zone(c, 20, 660, 890, 1090, "3. Controller failover: lease and fencing (controller_failover.json)", "purple")
    x0, x1 = 150, 860
    t0, t1 = 180, 250

    def px(t):
        return x0 + (x1 - x0) * (t - t0) / (t1 - t0)

    y = 705
    c.text(40, y, "Primary pauses 30 s at 200 s (a long GC or a stuck disk); the standby takes over at 202.5 s.", 14,
           color=QUIET)
    rows = [("ctl-a", [(180, 200, "purple", "leader, token 1"), (200, 230, "gray", "paused"),
                       (230, 250, "red", "wakes, sends stale")]),
            ("ctl-b", [(180, 202.5, "gray", "standby"), (202.5, 250, "purple", "leader, token 2")])]
    y = 740
    for name, segs in rows:
        c.text(40, y + 6, name, 15, bold=True)
        for a, b, kind, lab in segs:
            stroke, fill = PAL[kind]
            c.rect(px(a), y, px(b), y + 32, 6, fill, stroke, 1.8)
            c.text_c((px(a) + px(b)) / 2, y + 16, lab, 13)
        y += 46
    for t in (180, 200, 220, 240):
        c.text(px(t), y + 2, f"{t} s", 13, color=QUIET, anchor="m")
    cases = {r["case"]: r for r in fo["cases"]}
    on = cases["primary pauses 30 s at 200 s, fencing on"]
    off = cases["primary pauses 30 s at 200 s, fencing off"]
    y += 40
    box(c, 40, y, 450, y + 130, "Fencing on (cars check tokens)",
        [f"{on['stale_commands_sent']} stale commands sent", f"{on['stale_refused']} refused by the cars",
         f"{on['double_assigned_calls']} calls served twice"], "green", title_size=16, line_size=15)
    box(c, 470, y, 870, y + 130, "Fencing off (the split-brain bug)",
        [f"{off['stale_commands_sent']} stale commands sent", f"{off['stale_accepted']} accepted by the cars",
         f"{off['double_assigned_calls']} calls sent two cars"], "red", title_size=16, line_size=15)
    y += 150
    tt = "   ".join(f"TTL {r['ttl_s']:g} s: {r['leaderless_s']:g} s leaderless"
                    for r in fo["lease_length_vs_crash_takeover"])
    c.text(40, y, "After a crash at 200 s: " + tt, 14, color=QUIET)
    blip = cases["store unreachable 1.5 s, 1.2 s lease"]
    c.text(40, y + 24, f"But a 1.5 s network blip makes a 1.2 s lease fail over ({len(blip['grants']) - 1} needless "
                       "takeover); 3 s rides it out.", 14, color=QUIET)


def _fleet_panel(c: Canvas) -> None:
    fl = _g("fleet_and_capacity")
    zone(c, 910, 660, 1780, 1090, "4. Fleet and capacity (fleet_and_capacity.json)", "teal")
    f = fl["fleet"]
    y = _para(c, 930, 700, f"{f['buildings']:,} buildings, {f['cars']:,} cars, {f['events_per_s']:,.0f} events/s, "
                           f"{f['partitions']} partitions on 8 nodes.", 830, 15, step=21)
    kb, kc = fl["key_by_building"], fl["key_by_car"]
    y += 6
    _bar(c, 1110, y, 150 * kb["partition_skew"], 20, "amber", f"key by building: busiest partition "
                                                             f"{kb['partition_skew']:.2f}x the mean", 13)
    c.text(930, y + 2, "partition skew", 14)
    y += 28
    _bar(c, 1110, y, 150 * kc["partition_skew"], 20, "blue", f"key by car: {kc['partition_skew']:.2f}x", 13)
    y += 34
    mv = fl["grow_4_to_5_nodes_keys_moved"]
    c.text(930, y + 2, "4 -> 5 nodes", 14)
    _bar(c, 1110, y, 300 * mv["hash_mod_n"], 20, "red", f"hash mod N moves {mv['hash_mod_n'] * 100:.0f}%", 13)
    y += 28
    _bar(c, 1110, y, 300 * mv["partition_table"], 20, "green",
         f"partition table moves {mv['partition_table'] * 100:.0f}%", 13)
    y += 40
    t = fl["telemetry_one_building_one_day"]
    y = _para(c, 930, y, f"Telemetry over a bad link: sequence numbers give the exact {t['careful']['true_door_cycles']:,} "
                         f"door cycles; adding deltas counts {t['naive']['cloud_door_cycles']:,} and the status "
                         f"goes back in time {t['naive']['status_went_back_in_time']:,} times.", 830, 15, step=21)
    y += 8
    m = fl["capacity"]["round_trip_model_8_cars"]
    sim = [r["hc5_peak"] for r in _g("dispatch_comparison")["runs"] if r["pattern"] == "heavy up-peak"]
    y = _para(c, 930, y, f"Up-peak model, 8 cars: round trip {m['rtt_s']:g} s, interval {m['interval_s']:g} s, "
                         f"{m['hc5']:.0f} people per 5 min = {m['hc5_pct_of_population']:g}% of 3,120 (the "
                         f"simulation measured {min(sim)} to {max(sim)} at heavy up-peak).", 830, 15, step=21)
    y += 8
    c.text(930, y, "Cars to carry 12% in 5 min with an interval of at most 30 s:", 14, bold=True)
    y += 26
    for p in fl["capacity"]["plans"]:
        parts = []
        for pl in p["plans"]:
            parts.append(f"{pl['banks']} bank{'s' if pl['banks'] > 1 else ''}: "
                         + (f"{pl['total_cars']}" if pl["total_cars"] is not None else "no"))
        c.text(930, y, f"{p['population']:,} people", 14, color=QUIET)
        c.text(1080, y, ",  ".join(parts), 14, color=QUIET)
        y += 22


def scaling() -> Canvas:
    c = Canvas(1180, "Elevator system at scale: a working day, controller failover, a fleet of buildings",
               "Virtual clock, fixed seeds (42 for the day). Numbers from full-systems/elevator-system/tests/regression/golden/.")
    _day_panel(c)
    _table_panel(c)
    _failover_panel(c)
    _fleet_panel(c)
    legend(c, [("red", "nearest car / bug"), ("amber", "collective"), ("blue", "ETD"),
               ("green", "destination dispatch / fixed"), ("purple", "ETD + zoning / leader"), ("teal", "fleet"),
               ("gray", "paused or standby")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

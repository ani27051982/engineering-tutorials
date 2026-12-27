"""Diagrams for system-design/ride-sharing (Java 21).

architecture: rider and driver apps, the geohash driver index, dispatch with reservations,
              surge pricing and the trip state machine.
algorithms:   how a geohash is built, the nearest-k search next to a cell edge, and the
              matching and surge timelines.

Geohash bits and cell boxes are computed with the same rules as Geohash.java; search
results, driver cells, matches and surge numbers are read from
ride-sharing/tests/regression/golden/*.json.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, zone

PATTERN = "ride-sharing"
BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz"


def decode(h):
    """Geohash.decode: the cell's (min_lat, min_lon, max_lat, max_lon); longitude bit first."""
    lat, lon, lon_bit = [-90.0, 90.0], [-180.0, 180.0], True
    for ch in h:
        v = BASE32.index(ch)
        for b in range(4, -1, -1):
            rng = lon if lon_bit else lat
            mid = (rng[0] + rng[1]) / 2
            if (v >> b) & 1:
                rng[0] = mid
            else:
                rng[1] = mid
            lon_bit = not lon_bit
    return lat[0], lon[0], lat[1], lon[1]


def encode(lat, lon, precision):
    """Geohash.encode with the same halving rule (>= mid goes to the upper half)."""
    la, lo, out, bits, v, lon_bit = [-90.0, 90.0], [-180.0, 180.0], "", 0, 0, True
    while len(out) < precision:
        rng, x = (lo, lon) if lon_bit else (la, lat)
        mid = (rng[0] + rng[1]) / 2
        if x >= mid:
            v, rng[0] = (v << 1) | 1, mid
        else:
            v, rng[1] = v << 1, mid
        lon_bit = not lon_bit
        bits += 1
        if bits == 5:
            out, bits, v = out + BASE32[v], 0, 0
    return out


def neighbour(h, d_row, d_col):
    """Geohash.neighbour: move the centre by whole cells and re-encode."""
    a, b, c, d = decode(h)
    lat = (a + c) / 2 + d_row * (c - a)
    lon = (b + d) / 2 + d_col * (d - b)
    return encode(lat, lon, len(h))


def architecture() -> Canvas:
    c = Canvas(1140, "Ride sharing: geohash index, dispatch, trips and surge",
               "ride-sharing/ (Java 21). Drivers ping locations into geohash cells; a request is priced, matched "
               "to the nearest available driver and reserved.")
    ns = golden(PATTERN, "nearest_search.json")

    rider = box(c, 20, 200, 220, 320, "Rider app", ["quote, request,", "cancel"], "gray", line_size=16)
    driver = box(c, 20, 530, 220, 650, "Driver app", ["location every 4 s,", "arrive / start / end"], "gray",
                 line_size=16)
    http = box(c, 280, 200, 500, 650, "HTTP server", ["RideService", "(composition root)"], "blue", line_size=16)
    c.arrow([(rider.x1, 260), (http.x0, 260)])
    c.arrow([(driver.x1, 590), (http.x0, 590)])

    # The driver index: the pickup cell and its 8 neighbours, drivers placed by their golden cell.
    zone(c, 590, 175, 1160, 675, "DriverIndex: drivers by geohash cell (precision 6)", "green", size=18)
    centre = ns["pickup_cell"]
    by_cell = {}
    for d, cell in ns["driver_cells"].items():
        by_cell.setdefault(cell, []).append(d)
    cw, chh = 166, 122
    for r, d_row in enumerate((1, 0, -1)):
        for col, d_col in enumerate((-1, 0, 1)):
            cell = neighbour(centre, d_row, d_col)
            x, y = 616 + col * (cw + 10), 225 + r * (chh + 10)
            kind = "amber" if (d_row, d_col) == (0, 0) else "green"
            stroke, fill = PAL[kind]
            c.rect(x, y, x + cw, y + chh, 10, fill, stroke, 2)
            c.text_c(x + cw / 2, y + 22, cell, 17, bold=True, mono=True)
            cx = x + 14
            for i, d in enumerate(sorted(by_cell.get(cell, []))):
                cx = chip(c, cx, y + 52 + (i // 3) * 40, d, "teal", size=16, h=30, pad=9).x1 + 6
            if (d_row, d_col) == (0, 0):
                c.text_c(x + cw / 2, y + 102, "pickup cell", 16, color=QUIET)
    c.text(616, 631, "Search: own cell, then ring 1 (8 cells), ring 2 ...", 16, color=QUIET)
    c.arrow([(http.x1, 425), (590, 425)])
    c.text_c(545, 403, "pings,", 16, color=QUIET)
    c.text_c(545, 447, "search", 16, color=QUIET)

    zone(c, 1270, 175, 1780, 675, "Dispatch and pricing", "amber")
    surge = box(c, 1300, 225, 1750, 335, "SurgePricer", ["per 5-char cell: demand (5 min) / supply",
                                                          "100 + (ratio - 100) / 2, step 10, cap 300"],
                "purple", line_size=16)
    reg = box(c, 1300, 375, 1750, 485, "DriverRegistry", ["tryReserve: AVAILABLE -> RESERVED", "one atomic compare-and-set"],
              "teal", line_size=16)
    disp = box(c, 1300, 545, 1750, 655, "Dispatcher", ["nearest available, not declined;", "ETA = straight line x 1.4 at 30 km/h"],
               "amber", line_size=16)
    c.arrow([(1525, disp.y0), (1525, reg.y1)])
    c.text(1538, 505, "reserve", 16, color=QUIET)
    c.arrow([(disp.x0, 600), (1160, 600)])
    c.text_c(1215, 578, "nearest 5", 16, color=QUIET)
    c.arrow([(390, http.y0), (390, 140), (1640, 140), (1640, surge.y0)], "quote: surge of the pickup zone",
            at=(875, 140), label_size=17)
    c.arrow([(445, http.y1), (445, 718), (1380, 718), (1380, disp.y1)], "new trip: find a driver", at=(875, 718),
            label_size=17)

    # The trip itself: RideService and the Dispatcher move it, the table allows or refuses.
    zone(c, 20, 780, 1780, 1050, "Trip state machine (one table, checked on every call)", "blue")
    c.arrow([(335, http.y1), (335, 780)])
    c.text(322, 742, "arrive, start, end, decline, cancel", 16, color=QUIET, anchor="r")
    c.arrow([(1580, disp.y1), (1580, 780)])
    c.text(1594, 710, "driver reserved:", 16, color=QUIET)
    c.text(1594, 734, "trip is MATCHED", 16, color=QUIET)
    states = [("REQUESTED", "blue"), ("MATCHED", "amber"), ("ARRIVED", "teal"), ("IN_PROGRESS", "teal"),
              ("COMPLETED", "teal")]
    move, stop = PAL["blue"][0], PAL["red"][0]
    xs = []
    x = 70
    for s, kind in states:
        b = chip(c, x, 865, s, kind, size=19, h=46, pad=18, bold=True)
        xs.append(b)
        x = b.x1 + 190
    for a, b in zip(xs, xs[1:]):
        c.arrow([(a.x1, 888), (b.x0, 888)], color=move)
    cancel = chip(c, xs[1].cx - 80, 978, "CANCELLED", "red", size=19, h=46, pad=18, bold=True)
    c.arrow([(xs[0].cx, xs[0].y1), (xs[0].cx, cancel.cy), (cancel.x0, cancel.cy)], dash=True, color=stop)
    c.arrow([(xs[1].cx, xs[1].y1), (xs[1].cx, cancel.y0)], dash=True, color=stop)
    c.arrow([(xs[2].cx, xs[2].y1), (xs[2].cx, cancel.cy), (cancel.x1, cancel.cy)], dash=True, color=stop)
    c.arrow([(xs[1].cx, 865), (xs[1].cx, 832), (xs[0].cx, 832), (xs[0].cx, 865)], "driver declines",
            at=((xs[0].cx + xs[1].cx) / 2, 832), label_size=16, color=move)
    c.text(1210, 960, "COMPLETED and CANCELLED are final: a retried", 17, color=QUIET)
    c.text(1210, 986, "complete is rejected, so it cannot release or", 17, color=QUIET)
    c.text(1210, 1012, "charge twice.", 17, color=QUIET)

    legend(c, [("gray", "clients"), ("blue", "API / trip"), ("green", "index cells"), ("amber", "dispatch"),
               ("teal", "drivers"), ("purple", "pricing"), ("red", "cancelled"), ("arrow", "call"),
               ("arrow-blue", "state change"), ("dash-red", "cancel")])
    return c


def algorithms() -> Canvas:
    c = Canvas(1550, "Ride sharing: geohash, nearest-k search, matching and surge",
               "Geohash bits computed with the rules of Geohash.java; every other number is read from "
               "ride-sharing/tests/regression/golden/*.json.")
    g = golden(PATTERN, "geohash.json")
    ns = golden(PATTERN, "nearest_search.json")

    # 1. How a geohash is built.
    zone(c, 20, 135, 1780, 470, "1. Geohash: halve the world, alternate longitude and latitude bits, 5 bits per "
                                "character", "blue")
    h = ns["pickup_cell"]
    lat, lon = ns["pickup"]
    c.text(50, 180, f"pickup {lat}, {lon} -> {h}", 19, bold=True)
    bit_index = 0
    for i, ch in enumerate(h):
        x = 50 + i * 168
        v = BASE32.index(ch)
        chip(c, x + 52, 222, ch, "blue", size=22, h=44, pad=18, bold=True, mono=True)
        for b in range(5):
            bit = (v >> (4 - b)) & 1
            is_lon = bit_index % 2 == 0
            kind = "teal" if is_lon else "purple"
            stroke, fill = PAL[kind]
            bx = x + b * 30
            c.rect(bx, 284, bx + 26, 318, 6, fill, stroke, 2)
            c.text_c(bx + 13, 301, str(bit), 17, mono=True, bold=True)
            bit_index += 1
        c.text_c(x + 72, 334, f"= {v}", 16, color=QUIET)
    c.text(50, 380, "Teal bits narrow longitude, purple bits latitude; each bit keeps the half that holds the point.",
           17, color=QUIET)
    c.text(50, 406, "Shared prefix = shared cell, so a cell's drivers are one key lookup; the 8 neighbours cover "
                    "points near an edge.", 17, color=QUIET)
    tx = 1110
    c.text(tx, 180, "Cell size at the pickup (geohash.json)", 18, bold=True, color=PAL["blue"][0])
    for j, head in enumerate(("precision", "cell", "height", "width")):
        c.text(tx + j * 160, 214, head, 16, bold=True, color=QUIET)
    for i, row in enumerate(g["cell_sizes_at_pickup"][3:8]):
        y = 244 + i * 40
        c.text(tx + 30, y, str(row["precision"]), 17, mono=True)
        c.text(tx + 160, y, row["cell"], 17, mono=True)
        c.text(tx + 320, y, f"{row['height_m']:,} m", 17, mono=True)
        c.text(tx + 480, y, f"{row['width_m']:,} m", 17, mono=True)

    # 2. The nearest search next to an edge, drawn to scale.
    zone(c, 20, 500, 1780, 1090, "2. Nearest-k next to a cell edge: keep adding rings until nothing unseen can be "
                                "closer", "green")
    centre = h
    a0, b0, a1, b1 = decode(neighbour(centre, -1, -1))
    a2, b2, a3, b3 = decode(neighbour(centre, 1, 1))
    min_lat, min_lon, max_lat, max_lon = a0, b0, a3, b3
    # Drawn to scale: the grid keeps the cell's real height-to-width ratio (geohash.json).
    size6 = next(r for r in g["cell_sizes_at_pickup"] if r["precision"] == 6)
    gx0, gy0, gh = 60, 570, 480
    gw = round(gh * size6["width_m"] / size6["height_m"])
    lat_span, lon_span = max_lat - min_lat, max_lon - min_lon

    def to_px(la, lo):
        return gx0 + (lo - min_lon) / lon_span * gw, gy0 + (max_lat - la) / lat_span * gh

    for d_row in (1, 0, -1):
        for d_col in (-1, 0, 1):
            cell = neighbour(centre, d_row, d_col)
            s0, w0, n0, e0 = decode(cell)
            x0, y0 = to_px(n0, w0)
            x1, y1 = to_px(s0, e0)
            kind = "amber" if (d_row, d_col) == (0, 0) else "green"
            stroke, fill = PAL[kind]
            c.rect(x0, y0, x1, y1, 0, fill, stroke, 2)
            c.text(x1 - 8, y1 - 24, cell, 14, mono=True, color=QUIET, anchor="r")
    px, py = to_px(lat, lon)
    c.circle(px, py, 9, PAL["red"][0])
    c.text(px + 14, py + 8, "pickup", 16, bold=True, color=PAL["red"][0], bg=WHITE)
    outside = []
    for d, (la, lo) in ns["driver_locations"].items():
        if not (min_lat <= la <= max_lat and min_lon <= lo <= max_lon):
            outside.append(d)
            continue
        x, y = to_px(la, lo)
        c.circle(x, y, 8, PAL["teal"][0])
        # Label on the side of the dot with more room inside its cell (left/right, above/below).
        s0, w0, n0, e0 = decode(encode(la, lo, len(centre)))
        left = (lo - w0) / (e0 - w0) > 0.5
        above = (la - s0) / (n0 - s0) < 0.5
        c.text(x + (-10 if left else 10), y - 32 if above else y + 12, f"{d} {ns['distances_m'][d]} m", 15, bold=True, bg=WHITE,
               anchor="r" if left else "l")
    c.text(gx0, gy0 + gh + 4, "Outside the 3 x 3 cells: " + ", ".join(
        f"{d} {ns['distances_m'][d]:,} m" for d in outside), 15, color=QUIET)

    rx = gx0 + gw + 70
    q = ns["queries"]
    naive = ns["naive_k1_own_cell_only"]
    c.text(rx, 560, "Stop after the own cell (bug)", 18, bold=True, color=PAL["red"][0])
    c.text(rx, 592, f"k = 1 -> {naive['driver']} at {naive['distance_m']} m: wrong, a closer driver is over the edge",
           17)
    c.text(rx, 640, "Ring by ring (DriverIndex.nearest)", 18, bold=True, color=PAL["green"][0])
    c.text(rx, 672, "after ring r, nothing unseen is nearer than r x smallest cell side; stop when the k-th", 17,
           color=QUIET)
    c.text(rx, 698, "candidate is within that radius", 17, color=QUIET)
    for j, head in enumerate(("k", "drivers (distance m)", "rings", "cells")):
        c.text(rx + (0, 60, 720, 820)[j], 740, head, 16, bold=True, color=QUIET)
    for i, (k, r) in enumerate(q.items()):
        y = 772 + i * 44
        c.text(rx, y, k[1:], 17, mono=True)
        x = rx + 60
        for d, m in zip(r["drivers"], r["distances_m"]):
            x = chip(c, x, y - 6, f"{d} {m}", "green" if d == r["drivers"][0] else "teal", size=15, h=30,
                     pad=8).x1 + 6
        c.text(rx + 735, y, str(r["rings"]), 17, mono=True)
        c.text(rx + 830, y, str(r["cells_scanned"]), 17, mono=True)
    counts = [(2 * r + 1) ** 2 for r in range(4)]
    c.text(rx, 930, "Cells looked up after rings 0, 1, 2, 3: " + ", ".join(str(n) for n in counts)
           + " ((2r + 1) squared); the grid is drawn to scale.", 17, color=QUIET)
    c.text(rx, 1000, f"k = 1 finds {q['k1']['drivers'][0]} at {q['k1']['distances_m'][0]} m after "
                    f"{q['k1']['cells_scanned']} cells: one extra ring to prove that nothing is closer.", 17,
           color=QUIET)

    # 3. Matching and surge timelines.
    m = golden(PATTERN, "matching.json")
    s = golden(PATTERN, "surge_pricing.json")
    zone(c, 20, 1120, 1780, 1470, "3. Matching with reservations (matching.json) and surge in one zone "
                                  "(surge_pricing.json)", "amber")
    heads = [("event", 50), ("trip", 260), ("status", 360), ("driver", 510), ("dist", 590), ("ETA", 680)]
    for head, x in heads:
        c.text(x, 1160, head, 16, bold=True, color=QUIET)
    for i, st in enumerate(m["steps"]):
        y = 1192 + i * 40
        c.text(50, y, st["event"], 16)
        c.text(260, y, st["trip"], 16, mono=True)
        kind = {"MATCHED": "amber", "CANCELLED": "red"}.get(st["status"], "blue")
        chip(c, 360, y - 6, st["status"], kind, size=14, h=28, pad=8)
        c.text(510, y, st["driver"] or "-", 16, mono=True)
        c.text(590, y, f"{st['driver_distance_m']} m", 16, mono=True)
        c.text(680, y, f"{st['eta_s']} s", 16, mono=True)
    c.text(50, 1440, "Declined drivers are skipped; a cancel frees the driver for the next rider.", 16,
           color=QUIET)

    sx = 830
    for head, x in (("t", sx), ("event", sx + 70), ("demand", sx + 440), ("supply", sx + 530),
                    ("surge", sx + 620), ("quote", sx + 820)):
        c.text(x, 1160, head, 16, bold=True, color=QUIET)
    cap = 300
    for i, row in enumerate(s["timeline"]):
        y = 1192 + i * 36
        c.text(sx, y, f"{row['t_s']}s", 16, mono=True)
        c.text(sx + 70, y, row["event"], 16)
        c.text(sx + 460, y, str(row["demand"]), 16, mono=True)
        c.text(sx + 550, y, str(row["supply"]), 16, mono=True)
        w = (row["surge_percent"] - 100) / (cap - 100) * 100 + 24
        kind = "red" if row["surge_percent"] >= cap else ("amber" if row["surge_percent"] > 100 else "green")
        stroke, fill = PAL[kind]
        c.rect(sx + 620, y - 2, sx + 620 + w, y + 22, 5, fill, stroke, 2)
        c.text(sx + 760, y, f"{row['surge_percent'] / 100:.1f}x", 16, mono=True, bold=True)
        c.text(sx + 820, y, f"{row['quote_cents'] / 100:.2f}", 16, mono=True)
    c.text(sx, 1440, "Requests take drivers, so supply falls as demand rises; the 5-minute window lets it calm down.",
           16, color=QUIET)
    legend(c, [("blue", "geohash / requested"), ("teal", "lon bits / drivers"), ("purple", "lat bits"),
               ("green", "cells / no surge"), ("amber", "pickup cell / matched"), ("red", "pickup / cap")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

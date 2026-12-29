"""Diagrams for system-design/unique-id-generator (Rust).

architecture: the ID service, its five generators and what each one needs
(clock, random source, a unique worker number, the ticket databases).

algorithms: a Snowflake ID split into its fields, the sequence overflow and
clock step from snowflake.json, the UUID v7 / ULID layouts from uuid.json and
ulid.json, and the ticket-server segment trade-off from tickets.json. Every
number is read from the golden files or computed with the same bit layout as
snowflake.rs.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "unique-id-generator"


def architecture() -> Canvas:
    c = Canvas(920, "Unique ID generator: one service, four families of IDs",
               "unique-id-generator/ (Rust, std only). Every generator takes an injected Clock and/or Rng; "
               "the HTTP layer is std::net::TcpListener.")
    clients = [box(c, 20, 230 + i * 150, 245, 330 + i * 150, "Client GET", [s], "gray")
               for i, s in enumerate(["/snowflake?count=3", "/uuid/v7", "/ticket"])]
    zone(c, 270, 150, 1290, 800, "idserver  (cmd/idserver, server.rs + http.rs)", "purple")
    http = box(c, 310, 330, 560, 470, "http::Server", ["thread per connection", "IDs as JSON strings"], "blue")
    route = box(c, 610, 330, 820, 470, "IdService", ["routes, count", "1..1000"], "blue")
    gens = [("Snowflake", "snowflake.rs: time | dc | worker | seq", "amber"),
            ("UUID v7", "uuid.rs: 48-bit ms + random", "teal"),
            ("ULID (monotonic)", "ulid.rs: 48-bit ms + 80 bits, base32", "teal"),
            ("UUID v4", "uuid.rs: 122 random bits", "teal"),
            ("SegmentAllocator", "ticket.rs: cached ranges", "green")]
    snow, v7, ulid, v4, seg = gb = [box(c, 880, 195 + i * 118, 1260, 290 + i * 118, t, [s], k, title_size=21)
                                    for i, (t, s, k) in enumerate(gens)]
    clock = box(c, 1440, 188, 1775, 298, "Clock", ["SystemClock / FakeClock (tests)"], "gray")
    rng = box(c, 1440, 460, 1775, 570, "Rng", ["/dev/urandom (idserver)", "SplitMix64, seeded (tests)"], "gray")
    tick = box(c, 1440, 615, 1775, 795, "Ticket servers", ["A: 1, 3, 5, ...  (offset 1)",
                                                           "B: 2, 4, 6, ...  (offset 2)",
                                                           "in turn; one covers for the other",
                                                           "counters kept in two files"], "green")
    for b in clients:
        c.arrow([(b.x1, b.cy), (285, b.cy), (285, 400), (http.x0, 400)])
    c.arrow([(http.x1, 400), (route.x0, 400)])
    for b in gb:
        c.arrow([(route.x1, 400), (850, 400), (850, b.cy), (b.x0, b.cy)])
    # Who asks the clock and who asks for random bits: v7 and ULID need both.
    c.arrow([(snow.x1, snow.cy), (clock.x0, snow.cy)], dash=True)
    c.line([(v7.x1, v7.cy - 20), (1390, v7.cy - 20)], dash=True)
    c.line([(ulid.x1, ulid.cy - 20), (1390, ulid.cy - 20), (1390, snow.cy)], dash=True)
    c.arrow([(v7.x1, v7.cy + 20), (1340, v7.cy + 20), (1340, 520), (rng.x0, 520)], dash=True, color=PAL["teal"][0])
    c.line([(ulid.x1, ulid.cy + 20), (1340, ulid.cy + 20)], PAL["teal"][0], dash=True)
    c.line([(v4.x1, v4.cy), (1340, v4.cy), (1340, 520)], PAL["teal"][0], dash=True)
    c.arrow([(seg.x1, seg.cy), (tick.x0, seg.cy)])
    c.text_c(1365, seg.cy - 20, "segment of N", 17, color=QUIET)
    c.text(310, 560, "Each instance needs its own (datacenter, worker)", 18, bold=True)
    c.text(310, 590, "pair for Snowflake: 32 x 32 = 1,024 instances.", 18, color=QUIET)
    c.text(310, 640, "503 + Retry-After when the clock steps back", 18, color=PAL["red"][0])
    c.text(310, 670, "or no ticket server answers and the cache is empty.", 18, color=PAL["red"][0])
    c.text(310, 720, "UUIDs and ULIDs need no coordination at all.", 18, color=QUIET)
    legend(c, [("purple", "process"), ("blue", "HTTP"), ("amber", "Snowflake"), ("teal", "random-based IDs"),
               ("green", "tickets"), ("gray", "outside"), ("arrow", "request"),
               ("dash", "time"), ("dash-teal", "random bits")])
    return c


def algorithms() -> Canvas:
    c = Canvas(1240, "Unique ID generator: how the bits are spent",
               "Read from tests/regression/golden: snowflake.json, uuid.json, ulid.json and tickets.json.")
    sf = golden(PATTERN, "snowflake.json")
    lay = sf["layout"]

    # 1. Snowflake layout -------------------------------------------------------
    zone(c, 20, 140, 1780, 470, "1. Snowflake: 1 sign bit | 41-bit time | 5-bit datacenter | 5-bit worker | "
                                "12-bit sequence", "amber")
    ev = sf["events"][1]
    ident = int(ev["id"])
    X = lambda bit: 100 + bit * 25  # noqa: E731
    t0 = 1 + lay["timestamp_bits"]
    d0 = t0 + lay["datacenter_bits"]
    w0 = d0 + lay["worker_bits"]
    parts = [(0, 1, "gray", "0", None),
             (1, t0, "blue", f"timestamp: ms since the epoch ({lay['timestamp_bits']} bits)",
              f"{ev['timestamp_ms']:,} ms after 2026-01-01"),
             (t0, d0, "purple", "dc", f"{ev['datacenter']}"),
             (d0, w0, "teal", "worker", f"{ev['worker']}"),
             (w0, 64, "amber", "sequence (12)", f"{ev['sequence']}")]
    for b0, b1, kind, label, value in parts:
        stroke, fill = PAL[kind]
        c.rect(X(b0), 210, X(b1), 280, 6, fill, stroke, 2.5)
        c.text_c((X(b0) + X(b1)) / 2, 245, label, 18, bold=kind != "gray")
        if value:
            c.text_c((X(b0) + X(b1)) / 2, 306, value, 18, color=QUIET)
    for bit, lbl in [(0, "bit 63"), (t0, "bit 21"), (w0, "bit 11"), (64, "bit 0")]:
        c.text(X(bit) + (2 if bit not in (0, 64) else 0), 186, lbl, 15, color=QUIET,
               anchor="r" if bit == 64 else "l")
    shift_t = 64 - t0
    shift_d = 64 - d0
    shift_w = 64 - w0
    assert ident == (ev["timestamp_ms"] << shift_t) | (ev["datacenter"] << shift_d) | (ev["worker"] << shift_w) \
        | ev["sequence"]
    c.text_c(900, 352, f"id = ({ev['timestamp_ms']:,} << {shift_t}) | ({ev['datacenter']} << {shift_d}) | "
                       f"({ev['worker']} << {shift_w}) | {ev['sequence']} = {ident:,}", 20, bold=True, mono=True)
    c.text_c(900, 392, f"{lay['ids_per_ms_per_worker']:,} IDs per ms per worker; the 41-bit clock lasts "
                       f"{lay['lifetime_days']:,} days (about 69.7 years) from the custom epoch", 18, color=QUIET)
    c.text_c(900, 424, "Decoding needs no lookup: any service can read the time, datacenter and worker of an ID",
             18, color=QUIET)

    # 2. Sequence overflow and clock step ------------------------------------------
    zone(c, 20, 500, 890, 1000, "2. One worker over time (snowflake.json)", "blue")
    y = 548
    for e in sf["events"]:
        ok = "error" not in e
        kind = "green" if ok else "red"
        label = f"t={e['clock_ms']}"
        chip(c, 40, y, label, kind, size=16, h=32, mono=True)
        text = f"seq {e['sequence']}  id {int(e['id']):,}" if ok else "refused: clock moved back 3 ms"
        c.text(170, y + 5, e["op"], 16, bold=True)
        c.text(500, y + 5, text, 16, mono=ok, color=INK if ok else PAL["red"][0])
        y += 44
    b = sf["burst"]
    y += 8
    c.text(40, y, f"Burst at t={b['clock_ms']}: {b['ids']:,} IDs requested in one millisecond", 17, bold=True)
    y += 34
    steps = [(f"seq 0 .. {b['last_in_first_ms']['sequence']:,}", "amber"),
             (f"wait {b['waited_ms']} ms (sleep on the clock)", "red"),
             (f"t={b['first_after_wait']['timestamp_ms']}: seq {b['first_after_wait']['sequence']}", "green")]
    x, prev = 40, None
    for s, kind in steps:
        ch = chip(c, x, y, s, kind, size=16, h=32)
        if prev:
            c.arrow([(prev.x1, prev.cy), (ch.x0, ch.cy)])
        prev, x = ch, ch.x1 + 40
    y += 56
    for line in wrap("A clock that steps back is refused, not ignored: issuing an ID for an earlier millisecond "
                     "could repeat one already handed out. State is unchanged, so the generator works again as "
                     "soon as the clock passes the last ID's millisecond.", 16, 820):
        c.text(40, y, line, 16, color=QUIET)
        y += 23

    # 3. UUID v7 and ULID --------------------------------------------------------------
    zone(c, 910, 500, 1780, 826, "3. Time first, then randomness (uuid.json, ulid.json)", "teal")
    u7 = golden(PATTERN, "uuid.json")["v7"]
    ul = golden(PATTERN, "ulid.json")["sequence"]
    c.text(940, 548, "UUID v7: 48-bit Unix ms | ver 7 | random | variant | random", 17, bold=True)
    for i, u in enumerate(u7[:3]):
        s = u["uuid"]
        yy = 579 + i * 32
        x = 940
        for seg, kind in [(s[:13], "blue"), (s[13:15], "amber"), (s[15:], "gray")]:
            c.text(x, yy, seg, 17, mono=True, color=PAL[kind][0] if kind != "gray" else QUIET)
            x += len(seg) * 10.4
        c.text(1400, yy, f"ms {u['timestamp_ms'] - 1767225600000:+d} from epoch", 16, color=QUIET)
    c.text(940, 684, "ULID: 10 chars of time + 16 chars of randomness (Crockford base32)", 17, bold=True)
    for i, u in enumerate(ul[:3] + ul[4:5]):
        s = u["ulid"]
        yy = 714 + i * 24
        c.text(940, yy, s[:10], 16, mono=True, color=PAL["blue"][0])
        c.text(940 + 10 * 9.8, yy, s[10:], 16, mono=True, color=QUIET)
        c.text(1230, yy, u["note"].split(":")[0], 15, color=QUIET)

    # 4. Ticket servers ----------------------------------------------------------------
    t = golden(PATTERN, "tickets.json")
    zone(c, 910, 846, 1780, 1150, "4. Ticket servers: round trips for 10,000 IDs (tickets.json)", "green")
    rows = t["round_trips_by_segment_size"]
    mx = max(r["round_trips"] for r in rows)
    for i, r in enumerate(rows):
        yy = 892 + i * 50
        c.text(940, yy + 4, f"segment {r['segment_size']:,}", 17, bold=True)
        w = 560 * r["round_trips"] / mx
        stroke, fill = PAL["green"]
        c.rect(1120, yy, 1120 + max(w, 4), yy + 30, 6, fill, stroke, 2)
        c.text(1130 + max(w, 4), yy + 4, f"{r['round_trips']:,}", 17, color=QUIET)
    c.text(940, 1100, "One extra round trip each: the next segment is prefetched before it is needed.", 16,
           color=QUIET)

    # 5. Double buffering through an outage --------------------------------------------
    out = t["outage"]
    zone(c, 20, 1020, 890, 1150, "5. Segment cache through an outage of both servers", "red")
    for i, call in enumerate(out["calls"]):
        x = 40 + i * 35
        ok = call["error"] is None
        kind = "green" if ok else "red"
        stroke, fill = PAL[kind]
        c.rect(x, 1060, x + 31, 1092, 5, fill, stroke, 2)
        c.text_c(x + 15.5, 1076, str(call["id"]) if ok else "x", 13, bold=not ok)
    down, back = out["servers_down_from_call"], out["b_back_at_call"]
    failed = sum(1 for call in out["calls"] if call["error"])
    cached = sum(1 for call in out["calls"] if down <= call["call"] < back and call["error"] is None)
    c.text(40, 1106, f"ID per call (segment {out['segment_size']}); both servers down from call {down}, B back at "
                     f"call {back}: {cached} served from memory, {failed} refused", 15, color=QUIET)
    legend(c, [("blue", "timestamp"), ("purple", "datacenter"), ("teal", "worker"), ("amber", "sequence / version"),
               ("green", "issued / ticket round trips"), ("red", "refused / waiting"), ("gray", "sign bit"),
               ("arrow", "then")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

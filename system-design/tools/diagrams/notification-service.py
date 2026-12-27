"""Diagrams for system-design/notification-service (Python): checks, queue, retries, a day of deliveries.

Every number in the algorithms image is read from the folder's golden files
(``notification-service/tests/regression/golden/*.json``) or, for the SMS retry
offsets, computed with the same back-off rule as ``RetryPolicy.delay_ms``, so
``make golden`` followed by a re-render keeps the picture in step with the code.

Author: Animesh Kumar Dubey
"""

import re

from render_diagrams import EDGE, PAL, QUIET, Canvas, box, chip, cross, golden, legend, text_width, zone

PATTERN = "notification-service"

PRIORITY_KIND = {"urgent": "red", "high": "amber", "normal": "blue", "low": "gray"}


def architecture() -> Canvas:
    c = Canvas(1190, "Notification service: decide and queue on request, deliver on a worker",
               "notification-service/ (Python). One send API for email, SMS and push; checks per channel, "
               "a priority queue, retries with back-off and a dead letter queue.")
    cl = box(c, 30, 190, 230, 330, "Client", ["product services"], "gray")
    api = box(c, 310, 190, 630, 330, "HTTP API", ["http_api.py", "POST /notifications -> 202"], "blue")
    sv = box(c, 710, 190, 1060, 330, "NotificationService", ["service.py: send()", "decide, render, enqueue"],
             "blue")
    idem = box(c, 1220, 190, 1730, 330, "IdempotencyStore", ["dedup.py: key -> id,", "fingerprint, 24 h TTL"],
               "amber")

    zone(c, 30, 400, 1750, 590, "Checks per channel", "amber")
    checks = [
        ("1. Preferences", ["preferences.py: opt-outs", "by channel x category"]),
        ("2. Template", ["templates.py: {{var}},", "one body per channel"]),
        ("3. Rate limit", ["throttling.py: sliding log", "per user + channel"]),
        ("4. Quiet hours", ["user's local time; urgent", "skips; else wait until end"]),
    ]
    boxes = [box(c, 50 + i * 435, 446, 425 + i * 435, 572, t, lines, "amber") for i, (t, lines) in enumerate(checks)]
    for a, b in zip(boxes, boxes[1:]):
        c.arrow([(a.x1, a.cy), (b.x0, b.cy)])

    q = box(c, 50, 690, 400, 850, "DeliveryQueue", ["delivery.py: delayed heap", "by ready_at, ready heap by",
                                                    "(priority, ready_at, seq)"], "purple")
    wk = box(c, 520, 690, 850, 850, "Worker", ["process_due(): pop ready,", "re-check opt-outs and",
                                                   "quiet hours, send"], "blue")
    dlq = box(c, 520, 965, 850, 1070, "Dead letter queue", ["max attempts reached", "or a permanent error"], "red")
    zone(c, 980, 660, 1750, 880, "Fake providers (channels.py), one interface", "green")
    prov = [box(c, 1000 + i * 255, 752, 1220 + i * 255, 862, name, [line, "records sends"], "green")
            for i, (name, line) in enumerate([("Email", "subject + body"), ("SMS", "one segment"),
                                              ("Push", "device token")])]
    rec = box(c, 980, 965, 1750, 1070, "Notification records", ["status per channel, attempts, sent_at, last error;",
                                                                "read with GET /notifications/<id>"], "gray")

    c.arrow([(cl.x1, 260), (api.x0, 260)])
    c.arrow([(api.x1, 260), (sv.x0, 260)])
    c.arrow([(sv.x1, 260), (idem.x0, 260)])
    c.text_c(1140, 236, "seen key?", 18, color=QUIET)
    c.arrow([(sv.cx, sv.y0), (sv.cx, 150), (1775, 150), (1775, rec.cy), (rec.x1, rec.cy)],
            "save the record, read it for a GET", at=(1330, 150))
    c.arrow([(sv.cx, sv.y1), (sv.cx, 366), (340, 366), (340, boxes[0].y0)], "per channel", at=(612, 366))
    c.arrow([(boxes[3].cx, boxes[3].y1), (boxes[3].cx, 625), (q.cx, 625), (q.cx, q.y0)],
            "enqueue one job per channel (priority, ready_at)", at=(885, 625))
    c.arrow([(q.x1, 770), (wk.x0, 770)])
    c.text_c(460, 746, "pop", 18, color=QUIET)
    # one send, the provider of the job's channel
    c.line([(wk.x1, 722), (prov[2].cx, 722)])
    for p in prov:
        c.arrow([(p.cx, 722), (p.cx, p.y0)])
    c.text_c(915, 700, "send", 18, color=QUIET)
    c.arrow([(wk.x1, 805), (915, 805), (915, rec.cy), (rec.x0, rec.cy)], "status", at=(915, 915))
    c.arrow([(610, wk.y1), (610, 905), (310, 905), (310, q.y1)], "retry: 1 s, 2 s, 4 s ...", at=(460, 905),
            dash=True, color=PAL["amber"][0])
    c.arrow([(750, wk.y1), (750, dlq.y0)], "give up", at=(750, 905))
    c.arrow([(dlq.x0, dlq.cy), (140, dlq.cy), (140, q.y1)], "redrive", at=(330, dlq.cy), dash=True)
    legend(c, [("blue", "request path / worker"), ("amber", "dedup and per-channel checks"),
               ("purple", "priority queue"), ("green", "providers"), ("red", "dead letters"),
               ("gray", "client, records"), ("arrow", "call"), ("dash-amber", "retry after back-off"),
               ("dash", "redrive by an operator")])
    return c


def _minutes(label: str) -> float:
    """``"d0 13:00:03"`` (golden-file clock label) -> minutes since day 0, 00:00 UTC."""
    day, hms = label.split()
    h, m, s = (int(x) for x in hms.split(":"))
    return int(day[1:]) * 1_440 + h * 60 + m + s / 60


def _hms(minutes: float) -> str:
    """Minutes since midnight as ``"10:02"``, with seconds only when there are any."""
    seconds = round(minutes * 60)
    return f"{seconds // 3600:02d}:{seconds // 60 % 60:02d}" + (f":{seconds % 60:02d}" if seconds % 60 else "")


def _quiet_utc_spans(user: dict, lo: int, hi: int) -> list[tuple[int, int]]:
    """The user's quiet hours as UTC minute ranges clipped to [lo, hi] (same rule as throttling.py)."""
    start, end = user["quiet_start_minute"], user["quiet_end_minute"]
    if start is None or start == end:
        return []
    spans = []
    for day in (-1, 0, 1):
        s = day * 1_440 + start - user["utc_offset_minutes"]
        e = s + (end - start) % 1_440  # wraps past midnight when end < start
        if e > lo and s < hi:
            spans.append((max(s, lo), min(e, hi)))
    return spans


def _outcome(send: dict) -> str:
    """One readable phrase for a send's per-channel outcome."""
    if send["duplicate"]:
        return f"duplicate key: returns {send['notification_id']}, queues nothing"
    groups: dict[str, list[str]] = {}
    for channel, status in sorted(send["outcome"].items()):
        groups.setdefault(status, []).append(channel)
    parts = []
    for status, channels in groups.items():
        what = re.sub(r"scheduled d0 (\d\d:\d\d):\d\d", r"deferred to \1", status).replace("queued", "queued now") \
            .replace("opted_out", "opted out").replace("rate_limited", "rate limited")
        parts.append(f"{' + '.join(channels)} {what}")
    return "; ".join(parts)


def algorithms() -> Canvas:
    retry = golden(PATTERN, "retry_timeline.json")
    backoff = golden(PATTERN, "backoff_schedule.json")
    queue = golden(PATTERN, "queue_order.json")
    day = golden(PATTERN, "delivery_day.json")

    c = Canvas(1390, "Notification service: back-off, priority order and one day of deliveries",
               "Every number is read from notification-service/tests/regression/golden/ (injected clock, "
               "fake providers).")
    red, green = PAL["red"][0], PAL["green"][0]

    # 1. Retries -------------------------------------------------------------------------
    pol = retry["policy"]
    zone(c, 20, 140, 880, 690, "1. Retries with exponential back-off (retry_timeline.json)", "amber")
    c.text(40, 176, f"delay before retry n = {pol['base_delay_ms']:,} ms x {pol['multiplier']}^(n-1), "
                    f"at most {pol['max_attempts']} attempts", 17, color=QUIET)
    email = retry["email"]["attempt_offsets_ms"]
    # SMS fails twice and succeeds on attempt 3: offsets follow the same back-off rule.
    sms_offsets = [0]
    for n in range(1, retry["sms"]["attempts"]):
        sms_offsets.append(sms_offsets[-1] + pol["base_delay_ms"] * pol["multiplier"] ** (n - 1))
    assert sms_offsets[-1] == retry["sms"]["sent_after_ms"]
    span = max(email) + 1_000
    X = lambda ms: 150 + ms * 690 / span  # noqa: E731
    rows = [("SMS", sms_offsets, len(sms_offsets) - 1, f"sent after {retry['sms']['sent_after_ms'] // 1000} s "
                                                       f"(attempt {retry['sms']['attempts']})"),
            ("Email", email, None, f"{len(email)} failures -> dead letter queue")]
    for i, (name, offsets, ok_at, note) in enumerate(rows):
        y = 300 + i * 110
        c.text(40, y - 12, name, 18, bold=True)
        c.line([(X(0), y), (X(span), y)], EDGE, 2)
        for k, off in enumerate(offsets):
            if k == ok_at:
                c.circle(X(off), y, 10, green)
            else:
                cross(c, X(off), y, 9, red)
            if k:
                c.arrow([(X(offsets[k - 1]) + 12, y - 26), (X(off) - 12, y - 26)], color=PAL["amber"][0], sw=2)
                c.text_c((X(offsets[k - 1]) + X(off)) / 2, y - 48, f"{(off - offsets[k - 1]) // 1000} s", 15,
                         color=QUIET)
        c.text(150, y + 22, note, 16, bold=True, color=green if ok_at is not None else red)
    axis_y = 490
    c.line([(X(0), axis_y), (X(span), axis_y)], EDGE, 2)
    for s in range(0, span // 1000 + 1, 2):
        c.line([(X(s * 1000), axis_y), (X(s * 1000), axis_y + 8)], EDGE, 2)
        c.text_c(X(s * 1000), axis_y + 22, f"{s} s", 15, color=QUIET)
    c.text(40, 540, "Delays in seconds before retries 1 to 8 (backoff_schedule.json):", 17, bold=True)
    schedules = [("x2, cap 60 s", backoff["default"]["delays_ms"]), ("x3, cap 30 s", backoff["base500_x3_cap30s"]),
                 ("x2, 20% jitter", backoff["default_jitter20_seed7"])]
    for i, (label, delays) in enumerate(schedules):
        y = 574 + i * 36
        c.text(40, y + 4, label, 15, color=QUIET)
        x = 180
        for d in delays:
            x = chip(c, x, y, f"{d / 1000:g}", "amber", size=14, h=28, pad=8).x1 + 6

    # 2. Priority queue ------------------------------------------------------------------
    zone(c, 900, 140, 1780, 690, "2. Two heaps: delayed by time, ready by priority (queue_order.json)", "purple")
    c.text(920, 176, "Jobs pushed (name, priority, ready_at):", 17, color=QUIET)
    x, y = 920, 208
    for name, prio, ready in queue["pushed"]:
        s = f"{name} @{ready // 1000} s"
        w = text_width(s, 15) + 24
        if x + w > 1760:
            x, y = 920, y + 44
        x = chip(c, x, y, s, PRIORITY_KIND[prio], size=15, h=32).x1 + 10
    y += 70
    for moment, popped in queue["popped"].items():
        ms = int(moment.removeprefix("at_").removesuffix("ms"))
        c.text(920, y + 6, f"pop at {ms / 1000:g} s", 17, bold=True)
        x = 1080
        for k, name in enumerate(popped):
            if k:
                c.text_c(x + 12, y + 16, ">", 15, color=QUIET)
                x += 24
            prio = next(p for n, p, _ in queue["pushed"] if n == name)
            x = chip(c, x, y, name, PRIORITY_KIND[prio], size=15, h=32).x1
        y += 62
    notes = ["login_code (urgent, ready at 2 s) waits for its time, then overtakes the high-priority",
             "retry that is ready at 5 s; equal priorities leave in FIFO order (seq)."]
    for k, line in enumerate(notes):
        c.text(920, y + 10 + k * 24, line, 15, color=QUIET)

    # 3. One day -------------------------------------------------------------------------
    zone(c, 20, 720, 1780, 1310, "3. One day for three users, times in UTC (delivery_day.json)", "blue")
    lo, hi = 0, 14 * 60
    T = lambda m: 300 + (m - lo) * 1440 / (hi - lo)  # noqa: E731
    users = {u["user_id"]: u for u in day["users"]}
    lane_y = {"ana": 850, "bo": 1010, "cy": 1170}
    delivered: dict[str, list[float]] = {}
    for d in day["deliveries"]:
        delivered.setdefault(d["user"], []).append(_minutes(d["at"]))
    for uid, y in lane_y.items():
        u = users[uid]
        off = u["utc_offset_minutes"]
        c.text(40, y - 30, uid, 19, bold=True)
        c.text(40, y - 4, f"UTC{'+' if off >= 0 else '-'}{abs(off) // 60:02d}:{abs(off) % 60:02d}", 15, color=QUIET)
        quiet = ("quiet 22:00-07:00 local" if u["quiet_start_minute"] == 22 * 60 and u["quiet_end_minute"] == 7 * 60
                 else "no quiet hours" if u["quiet_start_minute"] is None
                 else f"quiet {u['quiet_start_minute'] // 60:02d}:00-{u['quiet_end_minute'] // 60:02d}:00 local")
        c.text(40, y + 18, quiet, 15, color=QUIET)
        for s, e in _quiet_utc_spans(u, lo, hi):
            c.rect(T(s), y - 18, T(e), y + 18, 4, PAL["purple"][1], PAL["purple"][0], 1.5)
        c.line([(T(lo), y), (T(hi), y)], EDGE, 2)
        sends = [s for s in day["sends"] if s["user"] == uid]
        # Group sends that are close together so their labels do not collide.
        groups: list[list[dict]] = []
        for s in sends:
            if groups and _minutes(s["at"]) - _minutes(groups[-1][-1]["at"]) <= 15:
                groups[-1].append(s)
            else:
                groups.append([s])
        for g in groups:
            m0 = _minutes(g[0]["at"])
            for s in g:
                ms = _minutes(s["at"])
                outcome = _outcome(s)
                if "rate limited" in outcome:
                    cross(c, T(ms), y, 7, red)
                elif "opted out" in outcome or s["duplicate"]:
                    cross(c, T(ms), y, 7, PAL["gray"][0])
                else:
                    c.poly([(T(ms), y - 9), (T(ms) + 8, y), (T(ms), y + 9), (T(ms) - 8, y)],
                           PAL[PRIORITY_KIND[s["priority"]]][0])
                if outcome.count("deferred to"):
                    until = _minutes("d0 " + outcome.split("deferred to ")[1].split(";")[0] + ":00")
                    c.line([(T(ms) + 10, y), (T(until) - 10, y)], PAL["purple"][0], 2.5, dash=True)
            if len(g) > 2 and len({s["template"] for s in g}) == 1:
                counts: dict[str, int] = {}
                for s in g:
                    counts[_outcome(s)] = counts.get(_outcome(s), 0) + 1
                lines = [f"{g[0]['at'][3:8]}-{g[-1]['at'][3:8]} {g[0]['template']} x{len(g)} ({g[0]['priority']}): "
                         + ", ".join(f"{n} {o.split(' ', 1)[1]}" for o, n in counts.items())]
            else:
                lines = [f"{s['at'][3:8]} {s['template']} ({s['priority']}): {_outcome(s)}" for s in g]
            for k, line in enumerate(lines):
                w = text_width(line, 15)
                x = min(T(m0) - 4, 1760 - w)
                c.text(x, y + 24 + k * 22, line, 15)
        for m in sorted(set(delivered.get(uid, []))):
            c.circle(T(m), y, 7, green)
        # Above the lane: when deliveries happened, one label per cluster.
        times = sorted(delivered.get(uid, []))
        clusters: list[list[float]] = []
        for m in times:
            if clusters and m - clusters[-1][-1] <= 15:
                clusters[-1].append(m)
            else:
                clusters.append([m])
        # Clusters less than two hours apart share one label so the labels never collide.
        labels: list[list[list[float]]] = []
        for cl in clusters:
            if labels and cl[0] - labels[-1][-1][-1] < 120:
                labels[-1].append(cl)
            else:
                labels.append([cl])
        for group in labels:
            parts = []
            for cl in group:
                first, last = _hms(cl[0]), _hms(cl[-1])
                parts.append((first if first == last else f"{first}-{last}") + (f" (x{len(cl)})" if len(cl) > 1 else ""))
            label = "delivered " + ", ".join(parts)
            x = min(T(group[0][0]), 1760 - text_width(label, 14) / 2)
            c.text_c(x, y - 40, label, 14, color=green)
    axis_y = 1250
    c.line([(T(lo), axis_y), (T(hi), axis_y)], EDGE, 2)
    for h in range(lo // 60, hi // 60 + 1, 2):
        c.line([(T(h * 60), axis_y), (T(h * 60), axis_y + 8)], EDGE, 2)
        c.text_c(T(h * 60), axis_y + 20, f"{h:02d}:00", 14, color=QUIET)

    legend(c, [("x-red", "failed attempt / rate limited"), ("dot-green", "delivered"),
               ("amber", "back-off delay / high"), ("red", "urgent"), ("blue", "normal"), ("gray", "low"),
               ("purple", "quiet hours"), ("dash-purple", "deferred")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

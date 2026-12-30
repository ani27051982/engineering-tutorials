"""Diagrams of system-design/scalability/model-serving-capacity (Python): architecture, algorithms, scaling, the parts
inside the services (lld) and how it would run on AWS (deployment).

Every measured number drawn here is read from scalability/model-serving-capacity/tests/regression/golden/*.json. Three small
examples in ``algorithms`` (six requests in two kinds of batch, three stories in a small memory, the marks of four servers)
are run with the lesson's own engine and router while the picture is drawn. The names in ``lld`` are those of the code. The
AWS defaults in ``deployment`` come from the pages that the README links to.

Author: Animesh Kumar Dubey
"""

import contextlib
import importlib
import math
import sys

from render_diagrams import EDGE, INK, PAL, QUIET, ROOT, WHITE, ZONE_FILL, Box, Canvas, box, chip, golden, legend, text_width, wrap

PATTERN = "scalability/model-serving-capacity"
GRID = (214, 219, 227)
CHANGED = (255, 224, 150)  # a cell that has changed since the row above
BAD = (252, 205, 205)
GOOD = (190, 235, 208)
SLOW = (255, 232, 186)
READING = (178, 208, 252)
WAITING = (226, 229, 234)
KEPT = (221, 208, 250)
BAR = 42  # height of a title bar


def _g(name):
    return golden(PATTERN, name + ".json")


def _num(v):
    return f"{v:,.2f}".rstrip("0").rstrip(".") if isinstance(v, float) else f"{v:,}"


@contextlib.contextmanager
def _lesson():
    """The lesson's own code, for the small examples. Afterwards its modules are gone again, and nothing is written."""
    folder, before = str(ROOT / PATTERN), sys.dont_write_bytecode
    sys.path.insert(0, folder)
    sys.dont_write_bytecode = True
    try:
        yield lambda name: importlib.import_module(f"serving.{name}")
    finally:
        sys.path.remove(folder)
        sys.dont_write_bytecode = before
        for name in [n for n in sys.modules if n.partition(".")[0] == "serving"]:
            del sys.modules[name]


def _panel(c: Canvas, x0, y0, x1, y1, title, kind):
    """A panel with a coloured title bar. Returns the y at which its content may begin."""
    stroke, fill = PAL[kind]
    c.rect(x0, y0, x1, y1, 16, fill, stroke, 2.5)
    c.rect(x0, y0, x1, y0 + BAR, 16, stroke)
    c.rect(x0, y0 + BAR - 16, x1, y0 + BAR, 0, stroke)
    c.text(x0 + 20, y0 + 8, title, 20, bold=True, color=WHITE)
    if text_width(title, 20, True) > x1 - x0 - 36:
        c.problems.append(f"title too long: {title!r}")
    return y0 + BAR + 14


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _cylinder(c: Canvas, x0, y0, x1, y1, title, lines):
    """A store: a box with a lid."""
    stroke, _ = PAL["purple"]
    ry, cx, rx = 12, (x0 + x1) / 2, (x1 - x0) / 2
    lid = [(cx + rx * math.cos(a / 24 * math.pi), y0 + ry + ry * math.sin(a / 24 * math.pi)) for a in range(49)]
    foot = [(cx + rx * math.cos(a / 24 * math.pi), y1 - ry + ry * math.sin(a / 24 * math.pi)) for a in range(25)]
    c.poly([(x1, y0 + ry)] + foot + [(x0, y0 + ry)], WHITE)
    c.line([(x1, y0 + ry)] + foot + [(x0, y0 + ry)], stroke, 2.4)
    c.poly(lid, PAL["purple"][1])
    c.line(lid, stroke, 2.4)
    y = y0 + 2 * ry + 6
    c.text(cx, y, title, 18, bold=True, anchor="m")
    for i, line in enumerate(lines):
        c.text(cx, y + 27 + i * 21, line, 15, color=QUIET, anchor="m")
        if text_width(line, 15) > x1 - x0 - 14:
            c.problems.append(f"{title}: too wide: {line!r}")


def _key(c: Canvas, items):
    """The legend, with a plain end on its dashed lines: in a chart a dash marks a value, it is no arrow."""
    n = len(c.ops)
    legend(c, items)
    heads = [op for op in c.ops[n:] if op[0] == "poly"]
    for op, kind in zip(heads, [k for k, _ in items if k.startswith(("arrow", "dash"))]):
        if kind.startswith("dash"):
            c.ops.remove(op)


def _over_bar(c: Canvas, x, y, color=None, dashed=False):
    """A line that crosses the title bar at ``y`` is white there: the bar is as dark as the line."""
    c.rect(x - 2, y, x + 2, y + BAR, 0, WHITE)
    if dashed:
        for k in range(2):
            c.rect(x - 2, y + 9 + k * 23, x + 2, y + 18 + k * 23, 0, color)


def _bridge(c: Canvas, x, y, fill, upright=True):
    """Two lines cross here and are not joined: a gap in the one that was drawn before. Draw the other one afterwards."""
    a, b = (4, 8) if upright else (8, 4)
    c.rect(x - a, y - b, x + a, y + b, 0, fill)


def _join(c: Canvas, x, y, color=EDGE):
    """Lines that meet here are joined."""
    c.circle(x, y, 6, color)


def _table(c: Canvas, x, y, widths, head, rows, size=16, h=34, gap=6, below=()):
    """Cells as small boxes. A cell is a text, or (text, fill). ``below`` is a second line under each head. Returns the y
    below the table."""
    cx = x
    for i, (w, t) in enumerate(zip(widths, head)):
        c.text_c(cx + w / 2, y + 10, t, size - 1, bold=True)
        if text_width(t, size - 1, True) > w + gap - 4:
            c.problems.append(f"head too narrow for {t!r}")
        if below:
            c.text_c(cx + w / 2, y + 31, below[i], size - 1, color=QUIET)
            if text_width(below[i], size - 1) > w + gap - 4:
                c.problems.append(f"head too narrow for {below[i]!r}")
        cx += w + gap
    y += 47 if below else 26
    for row in rows:
        cx = x
        for w, cell in zip(widths, row):
            text, fill = cell if isinstance(cell, tuple) else (cell, None)
            if text is None:
                cx += w + gap  # nothing to say here
                continue
            if fill is None:
                c.rect(cx, y, cx + w, y + h, 7, WHITE, GRID, 1.3)
            else:
                c.rect(cx, y, cx + w, y + h, 7, fill, INK, 2)
            c.text_c(cx + w / 2, y + h / 2, text, size, bold=fill is not None)
            if text_width(text, size, fill is not None) > w - 8:
                c.problems.append(f"cell too narrow for {text!r}")
            cx += w + gap
        y += h + gap
    return y


def _swatch(c: Canvas, x, y, fill, text, size=16):
    """A small key inside a panel. Returns the x behind it."""
    c.rect(x, y, x + 30, y + 21, 4, fill, INK, 1.3)
    return c.text(x + 39, y + 1, text, size)[2] + 28


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def _serving(c: Canvas) -> None:
    red, inside = PAL["red"][0], PAL["blue"][1]
    _panel(c, 20, 124, 1780, 780, "Serving: the way of every question. Each word of the answer comes back the same way", "blue")
    top, low = 236, 550
    rows = (300, 406, 512)
    cu = box(c, 40, 345, 190, 455, "Customers", ["a chat, or a", "batch job"], "gray", title_size=20, line_size=16)
    gw = box(c, 250, top, 520, low, "API gateway", ["1. signed login: who is it?", "2. takes prompt + largest", "answer from the limit", "3. at most 600 s for a chat",
                                                     "4. hands on every word", "5. gives back what was", "not used, writes one line", "GET /metrics for all"], "blue", line_size=16)
    ro = box(c, 610, top, 890, low, "Router", ["for each server: its queue,", "free memory, beginnings.", "The best mark wins, but", "at most 4 unread chats", "at a server, 1 of them long.",
                                                "Keeps every word that it", "has handed on"], "teal", line_size=16)
    li = box(c, 40, 596, 220, 700, "Limits", ["tokens a minute,", "for each customer"], "green", title_size=19, line_size=16)
    _cylinder(c, 300, 590, 480, 706, "Usage log", ["one line a request,", "counts and no text"])
    fl = box(c, 610, 596, 790, 700, "Waiting line", ["chats first, and", "fair to customers"], "green", title_size=19, line_size=16)
    # The servers.
    c.rect(1120, 218, 1762, 580, 16, ZONE_FILL, PAL["teal"][0], 1.8)
    c.text(1138, 227, "Model servers, one port each", 17, bold=True, color=PAL["teal"][0])
    names = (("large-1-1", ["a running batch: at most 48", "answers, one word each a step"], "60,000 tokens"), ("large-1-2, and more", ["a step reads what fits into", "100 ms beside the words"], "60,000 tokens"),
             ("small-1-1", ["a smaller model, for a chat", "that stands in line for 1 s"], "120,000 tokens"))
    c.arrow([(cu.x1, 400), (gw.x0, 400)])
    c.arrow([(gw.x1, 400), (ro.x0, 400)])
    c.text_c((gw.x1 + ro.x0) / 2, 380, "signed", 15, color=QUIET)
    for y, (name, lines, size) in zip(rows, names):
        br = box(c, 955, y - 22, 1065, y + 22, "Breaker", [], "green", title_size=17)
        s = box(c, 1140, y - 42, 1450, y + 42, name, lines, "teal", title_size=18, line_size=16)
        m = box(c, 1530, y - 42, 1742, y + 42, "Prompt memory", [size + ":", "in use, or kept"], "purple", title_size=17, line_size=15)
        c.arrow([(ro.x1, y), (br.x0, y)])
        c.arrow([(br.x1, y), (s.x0, y)])
        c.arrow([(s.x1, y), (m.x0, y)], both=True)
    c.arrow([(1430, rows[0] - 42), (1430, 192), (750, 192), (750, top)], color=red, sw=3.5)
    c.text_c(1085, 192, "A server dies: another one goes on, after the last word", 17, color=red, bg=inside)
    c.arrow([(270, low), (270, 648), (li.x1, 648)], both=True)
    c.arrow([(390, low), (390, 590)])
    c.arrow([(700, low), (700, fl.y0)], both=True)


def _watching(c: Canvas) -> None:
    green = PAL["green"][0]
    y0 = 826
    _panel(c, 20, y0, 1716, 1206, "Enough servers: no question waits for this", "amber")
    op = box(c, 40, 950, 190, 1030, "Operators", ["viewer, operator"], "gray", title_size=19, line_size=15)
    ad = box(c, 280, 906, 556, 1074, "Operators' door", ["own login, two roles", "looks at every service;", "servers, limits and the", "autoscaler by hand;", "every order in the audit"], "blue", title_size=19, line_size=16)
    au = box(c, 640, 906, 900, 1074, "Autoscaler", ["looks every 15 s", "wants 18 requests inside", "for each server,", "and one more in reserve"], "green", title_size=20, line_size=16)
    fl = box(c, 1000, 906, 1250, 1074, "Fleet", ["orders and starts servers;", "one that is not needed", "ends its answers first,", "for at most 600 s"], "green", title_size=20, line_size=16)
    _cylinder(c, 1400, 916, 1650, 1064, "Weights store", ["loaded at every start:", "150 of the 240 s that a", "new large-1 needs"])
    my = 990
    c.arrow([(op.x1, my), (ad.x0, my)])
    c.arrow([(ad.x1, my), (au.x0, my)], color=green, sw=3.5)
    c.text_c(592, my - 20, "on, off", 15, color=green)
    c.arrow([(au.x1, my), (fl.x0, my)], color=green, sw=3.5)
    c.text_c(950, my - 20, "order, retire", 14, color=green)
    c.arrow([(fl.x1, my), (1400, my)])
    c.text_c(1325, my - 20, "loads", 15, color=QUIET)
    c.arrow([(410, ad.y1), (410, 1106), (1125, 1106), (1125, fl.y1)], color=green, sw=3.5)
    c.text_c(770, 1106, "order or retire a server by hand", 15, color=green, bg=PAL["amber"][1])
    # Up to the services.
    c.arrow([(528, ad.y0), (528, 756), (130, 756), (130, 700)], color=green, sw=3.5)
    c.text_c(300, 737, "other limits", 15, color=green)
    c.arrow([(700, au.y0), (700, 732), (500, 732), (500, 550)], dash=True)
    c.arrow([(840, au.y0), (840, 550)], dash=True)
    c.text_c(602, 714, "first words", 15, color=QUIET)
    c.text_c(770, 757, "requests inside", 14, color=QUIET)
    c.arrow([(1040, fl.y0), (1040, 640), (868, 640), (868, 550)], color=green, sw=3.5, both=True)
    c.text_c(955, 660, "ready, leaving, gone", 15, color=green)
    c.arrow([(1200, fl.y0), (1200, 580)], color=green, sw=3.5)
    c.text(1216, 640, "starts, and takes out", 15, color=green)
    for x in (528, 1040, 1200):
        _over_bar(c, x, y0)
    for x in (700, 840):
        _over_bar(c, x, y0, PAL["amber"][0], dashed=True)
    c.text(40, 1130, "A new large-1 needs a machine (60 s), its weights (150 s) and a moment to get warm (30 s). So a spare one has to run before it is needed. If the autoscaler is dead, serving goes on.", 16, color=QUIET)
    c.text(40, 1154, "In this lesson the autoscaler, the fleet and the operators' door live in one process with the rest and look at it directly. In a real system each line here is a call.", 16, color=QUIET)


def _one_server(c: Canvas) -> None:
    d = _g("one_request")
    log = d["log"]
    y = _panel(c, 20, 1246, 1780, 1726, f"One server, step by step: a question of {log['prompt']} tokens joins an answer that is being written (one_request.json)", "amber")
    c.arrow([(1748, 1246), (1748, 580)], color=PAL["amber"][0], dash=True)
    rows, before = [], None
    steps = d["steps"]
    like = [i for i in range(2, len(steps)) if {k: steps[i][k] for k in ("step_ms", "read", "wrote")} == {k: steps[i - 1][k] for k in ("step_ms", "read", "wrote")}
            and steps[i]["batch"] == steps[i - 1]["batch"] and not steps[i]["read"]]
    middle = [i for i in like if i > 5 and steps[i]["batch"] == ["mia", "noor"]][:-1]
    for i, s in enumerate(steps):
        if i in middle:
            if i == middle[0]:
                rows.append([f"{len(middle)} more like this", None, None, None, None, None, None])
            before = s
            continue
        if before is None:
            what = "Noor's answer is being written"
        elif "mia" in s["batch"] and "mia" not in before["batch"]:
            what = "Mia joins; the prompt takes room at once"
        elif s["read"] and "mia" not in s["wrote"]:
            what = "the prompt goes on, Noor gets a word"
        elif "mia" in s["wrote"] and "mia" not in before["wrote"]:
            what = f"all is read: first word for Mia, after {log['first'] * 1000:.0f} ms"
        elif "mia" not in s["batch"] and "mia" in before["batch"]:
            what = f"Mia has left; {s['used'] - s['held']} of Mia's tokens are kept"
        else:
            what = "one word for each of them" if len(s["wrote"]) == 2 else "one word for Noor"
        if i == max(k for k, t in enumerate(steps) if "mia" in t["batch"]):
            what = f"the last word for Mia, number {log['written']}"
        new = lambda key, by=0: before is not None and abs(s[key] - before[key]) > by  # noqa: E731
        mark = lambda text, on: (text, CHANGED) if on else text  # noqa: E731
        rows.append([f"{s['at_ms']:g} ms", mark(f"{s['step_ms']:g} ms", new("step_ms", 1.5)), mark(str(s["read"]), new("read")), mark(" and ".join(n.title() for n in s["wrote"]), before is not None and s["wrote"] != before["wrote"]),
                     mark(f"{s['held']:,}", new("held", 10)), mark(f"{s['used']:,}", new("used", 10)), what])
        before = s
    _table(c, 40, y, [160, 100, 110, 140, 110, 130, 370], ["since Mia asked", "step took", "read for Mia", "a word for", "tokens in use", "in the memory", "what happens"], rows, h=30, gap=5, size=15)
    x = 1220
    c.text(x, y, "What Mia's limit says", 18, bold=True)
    left = [r["tokens_left"] for r in d["limit"]]
    yy = _table(c, x, y + 30, [330, 200], ["when", "tokens left this minute"],
                [["before", _num(left[0])], [f"at the door: {log['prompt']} + {log['taken'] - log['prompt']} taken", (_num(left[1]), CHANGED)],
                 [f"at the end: {log['used']} were used", (_num(left[2]), CHANGED)]], h=30, gap=5, size=15)
    yy = _para(c, x, yy + 4, f"The largest answer that was allowed was {log['taken'] - log['prompt']} words, and {log['written']} came. The other {log['taken'] - log['used']} tokens go back; {d['brought_by_time']} more came with the time.", 535, 15, step=20)
    c.text(x, yy + 12, "What the usage log keeps", 18, bold=True)
    yy = _para(c, x, yy + 40, f"{log['customer']}, {log['model']}, prompt {log['prompt']}, read {log['read']}, cached {log['cached']}, written {log['written']}, taken {_num(log['taken'])}, used {log['used']}, "
                              f"first word {log['first']} s, end {log['seconds']} s. Not one word of the text.", 535, 15, step=20)
    again = d["again"]
    _para(c, x, yy + 8, f"Mia's next question begins with this one and its answer: {again['cached_tokens']} of its {again['prompt_tokens']} tokens need not be read. Somebody else who sends the same words finds nothing.", 535, 15, step=20)
    c.rect(40, 1688, 70, 1709, 4, CHANGED, INK, 1.3)
    c.text(80, 1689, "it has clearly changed since the row above", 15)


def architecture() -> Canvas:
    c = Canvas(1848, "Model-serving capacity: scarce servers, and requests whose cost nobody knows",
               "scalability/model-serving-capacity/ (Python 3.12, no dependencies). The model servers are simulated: every time and size is an input.")
    _serving(c)
    _watching(c)
    _one_server(c)
    legend(c, [("gray", "people"), ("blue", "doors"), ("teal", "services"), ("purple", "what is kept"), ("green", "brakes, and what sets the number of servers"), ("amber", "watching, details"), ("arrow", "call"),
               ("arrow-green", "order, or news of a server"), ("arrow-red", "an answer moves"), ("dash", "looks at numbers"), ("dash-amber", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
class _Hears:
    """Whoever has sent a request: when the first word came, and the end."""

    def __init__(self, loop):
        self.loop, self.first, self.end = loop, None, None

    def words(self, number, words):
        self.first = self.loop.now if self.first is None else self.first

    def ended(self, end):
        self.end = (self.loop.now, end)


def _run_batch(requests, batching, memory=None):
    """``requests``, name to (prompt tokens, words), all at once at one large server. Its steps, and who heard what."""
    with _lesson() as lesson:
        engine, settings = lesson("engine"), lesson("settings")
        loop = lesson("loop").Loop()
        model = settings.LARGE if memory is None else settings.but(settings.LARGE, memory=memory)
        server = engine.ModelServer(loop, model.name, model, settings.Batching(**batching))
        steps, runs, hears = [], {}, {}
        server.watch = lambda line: steps.append({**line, "in": {n: r.tokens for n, r in runs.items() if r in server.batch}})
        for name, (prompt, words) in requests.items():
            hears[name] = _Hears(loop)
            work = lesson("work").Work(name, name, lesson("prompts").Drawn(prompt, words, name), 2_000)
            runs[name] = server.submit(work, hears[name])
        loop.run_until(600.0)
        return steps, hears


def _batch_rows(c: Canvas, x0, y, scale, title, requests, steps, hears):
    """One row for each request, one block for each step. Returns the y below."""
    c.text(x0 - 118, y, title, 17, bold=True)
    y += 30
    ends = {}  # with fixed batches a place stays empty until the whole batch is done
    for s in steps:
        for n in s["in"]:
            ends.setdefault(n, None)
    for n, name in enumerate(requests):
        top = y + n * 27
        c.text(x0 - 118, top + 2, f"{name}: {requests[name][1]} words", 15)
        began, count = 0.0, 0
        waits = 0.0
        for s in steps:
            a, b = x0 + (s["at"] - s["step"]) * scale, x0 + s["at"] * scale
            if name in s["read"] and count == 0:
                if waits:
                    c.rect(x0, top, x0 + waits * scale, top + 23, 0, WAITING, WHITE, 1.2)
                    c.text_c(x0 + waits * scale / 2, top + 11.5, "waits", 13, color=QUIET)
                c.rect(a, top, b, top + 23, 0, READING, PAL["blue"][0], 1.2)
                c.text_c((a + b) / 2, top + 11.5, f"{s['read'][name]} read", 13)
                count = 1
            elif name in s["written"]:
                count += 1
                c.rect(a, top, b, top + 23, 0, GOOD, PAL["green"][0], 1.2)
                c.text_c((a + b) / 2, top + 11.5, str(count), 13)
            elif count == 0:
                waits = s["at"]
        ends[name] = hears[name].end[0]
    return y + len(requests) * 27, ends


def _batches_panel(c: Canvas) -> None:
    d = _g("running_batch")
    y = _panel(c, 20, 124, 1780, 666, "1. A batch, step by step: in a running batch nobody waits for the longest answer (running_batch.json)", "blue")
    requests = {"A": (300, 3), "B": (200, 12), "C": (400, 5), "D": (300, 8), "E": (200, 4), "F": (300, 6)}
    x0, scale = 160, 1270
    both = {}
    for mode, title in (("fixed", "Fixed batches of 3: the next three join when all of the first three are done"), ("running", "Running batch of 3: whoever waits joins as soon as a place is free")):
        steps, hears = _run_batch(requests, {"mode": mode, "most": 3, "step": None})
        low, ends = _batch_rows(c, x0, y, scale, title, requests, steps, hears)
        if mode == "fixed":
            groups = ("ABC", "DEF")
            for g in groups:
                last = max(ends[n] for n in g)
                for n in g:
                    if ends[n] < last - 1e-9:
                        a, b, top = x0 + ends[n] * scale, x0 + last * scale, y + 30 + list(requests).index(n) * 27
                        c.rect(a, top, b, top + 23, 0, BAD, PAL["red"][0], 1.2)
                        if (b - a) > 74:
                            c.text_c((a + b) / 2, top + 11.5, "empty place", 13)
        both[mode] = (max(ends.values()), sum(h.first for h in hears.values()) / len(hears))
        y = low + 14
    for t in range(0, 801, 100):
        x = x0 + t / 1000 * scale
        c.line([(x, y - 10), (x, y - 4)], GRID, 1.5)
        c.text_c(x, y + 6, f"{t} ms", 13, color=QUIET)
    f, r = both["fixed"], both["running"]
    c.text(42, y + 20, f"Six questions at once. Fixed: all done after {f[0] * 1000:.0f} ms, first word after {f[1] * 1000:.0f} ms on average. Running: {r[0] * 1000:.0f} and {r[1] * 1000:.0f} ms.", 16)
    c.text(42, y + 42, "The price: while somebody's prompt is read, the step is long, and the others wait longer for their next word.", 16, color=QUIET)
    x = 1236
    y = 180
    c.text(x, y, f"Measured: {d['requests']} questions at once;", 17, bold=True)
    c.text(x, y + 23, f"last column: {d['ways'][0]['steady'][2]['rate']} a second instead (one crowd)", 17, bold=True)
    rows = []
    for w in d["ways"]:
        s = w["steady"][2]
        rows.append([w["way"].replace("running batch, up to", "running, up to").replace("batches of", "of"), f"{_num(w['backlog']['seconds'])} s", str(w["backlog"]["words_s"]), (f"{_num(s['useful_pct'])}%", GOOD if s["useful_pct"] > 95 else BAD if s["useful_pct"] < 50 else SLOW)])
    yy = _table(c, x, y + 56, [180, 100, 100, 120], ["the server takes", "all done", "words/s", "useful"], rows, size=15, h=32, gap=5)
    yy = _para(c, x, yy + 8, "Useful: the first word came within 2 s, and the next ones at 100 ms each on average.", 520, 15, step=20)
    yy += 14
    for fill, text in ((WAITING, "waits in line"), (READING, "its prompt is read; the first word comes at the end"), (GOOD, "a step in which it gets its next word, with the number"), (BAD, "it is done, and its place stays empty")):
        _swatch(c, x, yy, fill, text, 15)
        yy += 29


def _size_panel(c: Canvas) -> None:
    d = _g("running_batch")
    sizes, limited = d["sizes"], d["sizes_step_100ms"]
    best = max(sizes, key=lambda s: s["useful_words_s"])
    best_120 = max(sizes, key=lambda s: s["useful_words_s_120"])
    y = _panel(c, 20, 690, 890, 1140, f"2. The price of a big batch: useful words peak at {best['most']} answers", "green")
    x0, base, w, h, top = 90, y + 254, 770, 202, 700
    for v in (0, 350, 700):
        c.line([(x0, base - v / top * h), (x0 + w, base - v / top * h)], GRID, 1.5)
        c.text(x0 - 8, base - v / top * h - 10, str(v), 14, color=QUIET, anchor="r")
    at = lambda i: x0 + (i + 0.5) * w / len(sizes)  # noqa: E731
    k = sizes.index(best)
    c.line([(at(k), base), (at(k), base - h)], PAL["green"][0], 2, dash=True)
    for rows, key, kind in ((sizes, "words_s", "blue"), (limited, "useful_words_s", "amber"), (sizes, "useful_words_s", "green")):
        c.line([(at(i), base - r[key] / top * h) for i, r in enumerate(rows)], PAL[kind][0], 4)
    x = 40
    for name, kind in (("all words/s", "blue"), ("useful words/s", "green"), ("useful, if a step reads only what fits into 100 ms", "amber")):
        c.line([(x, y + 10), (x + 28, y + 10)], PAL[kind][0], 5)
        x = c.text(x + 36, y - 1, name, 15)[2] + 22
    c.text(40, base + 12, "batch", 14, color=QUIET)
    c.text(40, base + 32, "step", 14, color=QUIET)
    for i, r in enumerate(sizes):
        c.text_c(at(i), base + 22, str(r["most"]), 15, bold=r is best)
        c.text_c(at(i), base + 42, f"{r['step_ms']} ms", 14, color=PAL["red"][0] if r["step_ms"] > 100 else QUIET)
    _para(c, 40, base + 62, f"A larger batch writes more words in all, but each step takes longer. At {sizes[-2]['most']} a word takes {sizes[-2]['step_ms']} ms, the promise of 100 ms is broken, and almost nothing is useful. "
                            f"The best size belongs to the promise: with 120 ms it is {best_120['most']}.", 835, 16)


def _pieces_panel(c: Canvas) -> None:
    d = _g("long_prompts")
    y = _panel(c, 910, 690, 1780, 1140, "3. A long prompt in pieces: the others go on, and its own first word waits", "amber")
    x = 930
    heads = [(x, 120, "in one step"), (x + 130, 330, f"longest pause for {d['writers']} others"), (x + 480, 350, f"its own first word, {_num(d['prompt'])} tokens")]
    for hx, hw, t in heads:
        c.text_c(hx + hw / 2, y + 8, t, 15, bold=True)
    top, own = max(r["longest_gap_ms"] for r in d["one"]), max(r["first_word_s"] for r in d["one"])
    yy = y + 26
    for r in d["one"]:
        c.rect(x, yy, x + 120, yy + 30, 7, WHITE, GRID, 1.3)
        c.text_c(x + 60, yy + 15, "everything" if r["piece"] is None else _num(r["piece"]), 15)
        a = x + 130
        good = r["longest_gap_ms"] <= 100
        b = a + max(4, r["longest_gap_ms"] / top * 240)
        c.rect(a, yy + 3, b, yy + 27, 3, *(PAL["green"][::-1] if good else PAL["red"][::-1]), 2)
        c.text(b + 8, yy + 6, f"{_num(r['longest_gap_ms'])} ms", 15)
        a = x + 480
        b = a + r["first_word_s"] / own * 270
        c.rect(a, yy + 3, b, yy + 27, 3, *PAL["blue"][::-1], 2)
        c.text(b + 8, yy + 6, f"{_num(r['first_word_s'])} s", 15)
        yy += 35
    t = {(r["order"], r["piece"]): r for r in d["traffic"]}
    whole, queue, share = t["first", None], t["first", 500], t["shared", 500]
    b = {(r["rate"], r["reads"]): r for r in d["budget"]}
    busy = [r for (rate, _), r in b.items() if rate == max(k[0] for k in b)]
    yy = _para(c, x, yy + 12, f"Pieces alone do not help who comes after it: with {500} in each step the first words (p95) take {queue['first_p95_s']} s instead of {whole['first_p95_s']} s, because they wait behind it. "
                              f"If each step is shared, half for the first and the rest for the shortest, it is {share['first_p95_s']} s.", 830, 16)
    _para(c, x, yy + 6, f"Under pressure a limit in time is best. At {busy[0]['rate']} chats a second {_num(busy[2]['useful_pct'])}% are useful if a step reads only what fits into 100 ms; {_num(busy[1]['useful_pct'])}% with pieces of 500, {_num(busy[0]['useful_pct'])}% if all is read at once. With a promise of 120 ms a word: {_num(busy[2]['useful_pct_120'])}, {_num(busy[1]['useful_pct_120'])} and {_num(busy[0]['useful_pct_120'])}%.", 830, 16)


def _memory_panel(c: Canvas) -> None:
    d = _g("memory_full")
    rate = max(d["rates"])
    y = _panel(c, 20, 1164, 1780, 1628, "4. The memory fills up while answers are written, and whoever came last is put back (memory_full.json)", "purple")
    limit = 3_000
    stories = {"A": (900, 300), "B": (800, 350), "C": (700, 300)}
    steps, hears = _run_batch(stories, {}, limit)
    x0, base, w, h = 100, y + 286, 790, 236
    last = steps[-1]["at"]
    at = lambda t: x0 + t / last * w  # noqa: E731
    up = lambda v: base - v / limit * h  # noqa: E731
    fills = {"A": READING, "B": GOOD, "C": SLOW}
    lower = [0] * len(steps)
    for name in stories:
        upper = [lo + s["in"].get(name, 0) for lo, s in zip(lower, steps)]
        c.poly([(at(s["at"]), up(v)) for s, v in zip(steps, upper)] + [(at(s["at"]), up(v)) for s, v in reversed(list(zip(steps, lower)))], fills[name])
        lower = upper
    c.poly([(at(s["at"]), up(s["used"])) for s in steps] + [(at(s["at"]), up(v)) for s, v in reversed(list(zip(steps, lower)))], KEPT)
    for v in (0, 1_000, 2_000, 3_000):
        c.line([(x0, up(v)), (x0 + w, up(v))], PAL["red"][0] if v == limit else GRID, 2.5 if v == limit else 1.2, dash=v == limit)
        c.text(x0 - 8, up(v) - 10, _num(v), 14, color=QUIET, anchor="r")
    for t in range(0, int(last) + 1, 2):
        c.text_c(at(t), base + 18, f"{t} s", 14, color=QUIET)
    out = next(i for i, s in enumerate(steps) if "C" in s["waiting"])
    back = next(i for i, s in enumerate(steps) if i > out and "C" in s["in"])
    c.text(x0 + 6, up(limit) - 24, "a server with a small memory: 3,000 tokens", 14, color=PAL["red"][0])
    for i, words in ((out, "full: C goes"), (back, "C is back")):
        c.line([(at(steps[i]["at"]), base), (at(steps[i]["at"]), up(limit))], INK, 2)
        c.text(at(steps[i]["at"]) + (8 if i == out else 8), base - 24, words, 14, bold=True)
    for name, i, share in (("A", out // 2, 0.5), ("B", out // 2, 0.5), ("C", out // 2, 0.5)):
        s, lo = steps[i], 0
        for n in stories:
            if n == name:
                c.text_c(at(s["at"]), up(lo + s["in"][n] * share), f"{n}: prompt {stories[n][0]}, {stories[n][1]} words", 15)
            lo += s["in"][n]
    x = 100
    for n in stories:
        x = _swatch(c, x, base + 34, fills[n], f"tokens of {n}", 15)
    _swatch(c, x, base + 34, KEPT, "kept beginnings, the first to go", 15)
    end = hears["C"].end[1]
    _para(c, 40, base + 66, f"C's first tokens were kept, so only {end.again} are read again. But for {_num(round(end.pause, 1))} s nobody who watched C saw a new word.", 860, 16)
    x = 930
    rows = [r for r in d["rows"] if r["rate"] == rate]
    top = max(r["useful_pct"] for r in rows)
    names = {"refuse what may not fit": "refuse what may not fit", "wait until the largest answer fits": "wait until all of it would fit"}
    c.text(x, y, f"Measured: {rate} stories a second, a memory of {_num(d['memory'])} tokens", 17, bold=True)
    low = _table(c, x, y + 32, [270, 95, 145, 105, 180], ["when it is full", "useful", "words too slow", "put back", "read again/100 words"],
                 [[names.get(r["rule"], r["rule"]), (f"{_num(r['useful_pct'])}%", GOOD if r["useful_pct"] > top - 3 else BAD if r["useful_pct"] < 30 else SLOW), f"{_num(r['too_slow_pct'])}%", _num(r["put_back"]), _num(r["again_pct"])] for r in rows],
                 size=15, h=31, gap=5)
    none = next(r for r in rows if r["rule"].endswith("keep 0% free"))
    some = next(r for r in rows if r["rule"].endswith("keep 20% free"))
    _para(c, x, low + 8, f"With nothing kept free the server puts answers back all the time. It still writes {_num(none['words_s'])} words a second, as many as with 20% free ({_num(some['words_s'])}). What is lost is the pace: "
                         f"{_num(none['too_slow_pct'])}% get an answer that is too slow.", 825, 16)


def _marks_panel(c: Canvas) -> None:
    y = _panel(c, 20, 1652, 1780, 2034, "5. Which server? The best mark of those that have a place. Here for a question that goes on with an earlier talk", "teal")
    asked, known = 3_000, 2_500
    # Name, waiting there, tokens not read yet, free, tokens of this prompt that it knows, unread prompts that the router has sent.
    servers = [("large-1-1", 0, 0, 52_000, 0, 0), ("large-1-2", 1, 1_500, 30_000, known, 1), ("large-1-3", 3, 9_000, 21_000, known, 3), ("large-1-4", 4, 6_000, 25_000, known, 4)]
    with _lesson() as lesson:
        settings, engine, router_py = lesson("settings"), lesson("engine"), lesson("router")
        rules, large = settings.Routing(), settings.LARGE
        router = router_py.Router(lesson("loop").Loop(), large.name, rules)
        prompt = lesson("prompts").Drawn(asked, 200, "a talk")
        work = lesson("work").Work("r-1", "mia", prompt, 500)
        trip = router_py._Trip(router, work, None)
        found = []
        for name, waiting, unread, free, knows, sent in servers:
            report = engine.Report(0.0, waiting, 10, unread, free, large.memory, blocks=frozenset(prompt.names(knows // settings.BLOCK)))
            entry = router_py.Entry(name, type("Known", (), {"look": lambda self, report=report: report})(), large, rules)
            entry.unread = sent
            router.entries[name] = entry
            found.append((router.score(work, entry, report), entry in router._open(large.name) and router._fits(entry, trip)))
        chosen = router._choose(trip, large.name).name
    rows = []
    for (name, waiting, unread, free, knows, sent), (m, is_open) in zip(servers, found):
        wins = name == chosen
        rows.append([(name, GOOD) if wins else name, f"{waiting}, {_num(unread)} tokens", f"{m['queue']:.2f}", f"{_num(free)} of {_num(large.memory)}", f"{m['memory']:.2f}", f"{_num(knows)} of {_num(asked)}", f"{m['beginning']:.2f}"])
    low = _table(c, 40, y, [120, 170, 60, 180, 60, 150, 60], ["server", "waiting, not read", "mark", "tokens free", "mark", "knows of it", "mark"], rows, size=15, h=44, gap=6)
    x0, x = 930, 0
    c.text_c(x0 + 260, y + 10, "queue + memory + 2 x beginning", 15, bold=True)
    for i, ((name, *_), (m, is_open)) in enumerate(zip(servers, found)):
        yy = y + 26 + i * 50
        x = x0
        for key, weight, kind in (("queue", rules.queue_weight, "blue"), ("memory", rules.memory_weight, "purple"), ("beginning", rules.beginning_weight, "teal")):
            part = weight * m[key] * 185
            if part > 1:
                c.rect(x, yy + 6, x + part, yy + 38, 3, *PAL[kind][::-1], 2)
                if part > 46:
                    c.text_c(x + part / 2, yy + 22, f"{weight * m[key]:.2f}", 14)
                x += part
        text = f"{m['score']:.2f}" + (": the best mark, it gets it" if name == chosen else "" if is_open else ": no place, 4 unread already")
        c.text(x + 10, yy + 12, text, 15, bold=name == chosen or not is_open, color=INK if is_open else PAL["red"][0])
    x = 40
    for kind, text in (("blue", "queue: 1 / (1 + waiting + seconds until its unread tokens are read)"), ("purple", "memory: share that is free, without the new tokens"), ("teal", "beginning: share of the prompt that lies there already")):
        c.rect(x, low + 12, x + 30, low + 33, 4, *PAL[kind][::-1], 2)
        x = c.text(x + 38, low + 13, text, 15)[2] + 24
    late = {r["rule"]: r for r in _g("new_server")["rows"] if r["rate"] == 7.0}
    free, bound = late["only the beginning, no bound"], late["only the beginning, with the bound"]
    _para(c, 40, low + 46, "The four servers are made up; the marks and the choice come from the lesson's router. Why a bound: a router that followed only the beginning, without one, gave a new server "
                           f"{_num(free['share_pct'])}% of the requests, and {_num(free['useful_pct'])}% were useful. With at most {rules.unread} unread chats at a server it was {_num(bound['share_pct'])}% and {_num(bound['useful_pct'])}% (new_server.json).", 1700, 16)


def _limits_panel(c: Canvas) -> None:
    d = _g("limits")
    y = _panel(c, 20, 2058, 1780, 2466, "6. A limit has to count tokens, and take them at the door. Each customer sends 20 requests a minute (limits.json)", "red")
    if d["requests_min"] != 20:
        c.problems.append("not 20 requests a minute")
    t = d["tokens"]
    shade = lambda v: (f"{_num(v)}%", GOOD if v > 90 else BAD if v < 30 else SLOW)  # noqa: E731
    rows = [[r["limit"], shade(r["bot_useful_pct"]), shade(r["person_useful_pct"]), f"{_num(r['reports_answered_pct'])}%", _num(round(r["reports_tokens_min"]))] for r in d["limits"]]
    low = _table(c, 40, y, [390, 150, 150, 170, 170], ["limit for each customer", "two bots, each", "a person", "a reports customer", "the same"], rows, size=15, h=31, gap=6,
                 below=["", f"{t['bot']} tokens; useful", f"{_num(t['person'])}; useful", f"{_num(t['reports'])}; answered", "tokens a minute"])
    _para(c, 40, low + 4, f"One request can cost {t['reports'] // t['bot']} times as much as another. A limit in requests lets the reports take the server, and all others wait for minutes. "
                          f"Tokens that are taken at the door, prompt and largest answer, protect everybody else.", 1050, 16)
    x = 1150
    c.text(x, y, f"How much to take for the answer? ({_num(d['limit_tokens_min'])} a minute)", 17, bold=True)
    rows = []
    for g in d["guesses"]:
        name = g["taken"].replace("the largest answer: ", "the largest: ")
        rows.append([name, (f"{_num(g['used_pct'])}%", GOOD if g["used_pct"] > 95 else BAD if g["used_pct"] < 60 else SLOW), (_num(g["overdrawn"]), BAD) if g["overdrawn"] > 5_000 else _num(g["overdrawn"])])
    low = _table(c, x, y + 30, [270, 150, 170], ["taken at the door", "limit that is used", "tokens beyond it"], rows, size=15, h=28, gap=5)
    _para(c, x, low + 4, "A reserve that is large against the limit wastes it. Counting afterwards stops nobody in time.", 600, 15, step=20)


def algorithms() -> Canvas:
    c = Canvas(2582, "How it works: the batch, the memory, the choice of a server, the limit",
               "Numbers from scalability/model-serving-capacity/tests/regression/golden/ (virtual clock, fixed seeds); the small examples run with the lesson's code.")
    _batches_panel(c)
    _size_panel(c)
    _pieces_panel(c)
    _memory_panel(c)
    _marks_panel(c)
    _limits_panel(c)
    _key(c, [("blue", "reading, all words; own first word; queue"), ("green", "useful, good"), ("teal", "beginning"), ("purple", "memory"), ("amber", "in between; steps of 100 ms; answer C"), ("red", "bad: too slow, too little, wasted"),
             ("gray", "waiting"), ("dash-red", "a limit"), ("dash-green", "the best size")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _shade(v, good=95, bad=50):
    return (f"{_num(v)}%", GOOD if v >= good else BAD if v < bad else SLOW)


def _choosing_panel(c: Canvas) -> None:
    d = _g("choosing")
    y = _panel(c, 20, 124, 1780, 654, f"1. Ways to choose one of {d['servers']} servers: the score wins, most of all where prompts begin alike (choosing.json)", "teal")
    kinds = {"talk": "conversations", "single": "single questions"}
    rows, before = [], None
    for r in d["rows"]:
        kind = f"{kinds[r['kind']]}, {_num(r['rate'])}/s"
        rows.append([kind if kind != before else None, r["rule"].replace("only the beginning, with the bound", "only beginning, bound").replace("only the", "only"), _shade(r["useful_pct"]), f"{_num(r['lowest_pct'])} to {_num(r['highest_pct'])}", f"{_num(r['first_p50_s'])}, {_num(r['first_p95_s'])}, {_num(r['first_p99_s'])} s", _num(round(r["words_s"])),
                     f"{_num(r['cached_pct'])}%", _num(r["most_loaded"])])
        before = kind
    low = _table(c, 40, y, [195, 235, 90, 125, 190, 80, 90, 90], ["", "rule", "useful", "of 4 crowds", "first word", "words/s", "cached", "busiest"], rows, size=15, h=30, gap=5,
                 below=["", "", "of all", "lowest, highest", "p50, p95, p99", "", "of prompts", "/ average"])
    _para(c, 40, low + 6, "In turn and shortest queue differ by less than the crowds do: here neither is the better one. For single questions there is nothing to cache.", 1160, 16)
    x = 1210
    o = _g("old_reports")
    c.text(x, y, f"The router knows only old news ({_num(o['rate'])}/s, bound of 4)", 17, bold=True)
    rows = [[f"{_num(r['age_s'])} s ago" if r["age_s"] else "knows all, always", {True: "yes", False: "no"}[r["count_own"]] if r["age_s"] else "", _shade(r["useful_pct"]), f"{_num(r['first_p95_s'])} s"] for r in o["rows"] if r["bound"] == 4]
    yy = _table(c, x, y + 28, [165, 165, 95, 105], ["last report", "counts its own", "useful", "p95"], rows, size=15, h=28, gap=5)
    n = _g("new_server")
    c.text(x, yy + 14, "A new server with an empty memory joins (7/s)", 17, bold=True)
    rows = [[r["rule"].replace("only the beginning, with the bound", "only beginning, bound").replace("only the", "only"), f"{_num(r['share_pct'])}%", _shade(r["useful_pct"], 95, 70), f"{_num(r['first_p95_s'])} s"] for r in n["rows"] if r["rate"] == 7.0]
    _table(c, x, yy + 42, [240, 90, 95, 105], ["rule", "its share", "useful", "p95"], rows, size=15, h=28, gap=5)


ALARMS = {"busy, 90%": "GPU busy, 90%", "rate, 1.4": "requests a second, 1.4", "queue, 2": "waiting, 2", "queue, 0.5": "waiting, 0.5", "memory, 80%": "memory in use, 80%", "memory, 37%": "memory in use, 37%",
          "first word, 1 s over 1 minute": "first word p95, 1 s (1 min)", "first word, 1 s over 5 minutes": "first word p95, 1 s (5 min)", "inside, 18": "requests inside, 18"}


def _signals_panel(c: Canvas) -> None:
    d = _g("signals")
    y = _panel(c, 20, 672, 1780, 1184, "2. When does which signal say \"one more server\"? For most of them the limit decides, not the name (signals.json)", "amber")
    hour, longer, quiet = d["hours"]
    x0, base, w, h, top = 90, y + 306, 690, 236, 2.5
    at = lambda s: x0 + s / 3600 * w  # noqa: E731
    up = lambda v: base - min(v, top) / top * h  # noqa: E731
    late, start = hour["breaks_s"], d["start_s"]
    c.rect(at(late), up(top), at(3600), base, 0, BAD)
    c.rect(at(late - start), up(top), at(late), base, 0, SLOW)
    for v in (0, 1, 2):
        c.line([(x0, up(v)), (x0 + w, up(v))], GRID, 1.5)
        c.text(x0 - 8, up(v) - 10, {0: "0", 1: "limit", 2: "twice"}[v], 14, color=QUIET, anchor="r")
    c.line([(x0, up(1)), (x0 + w, up(1))], PAL["red"][0], 2.5, dash=True)
    curves = [("GPU busy, 90%", "busy", 0.9, "gray"), ("memory, 80%", "memory", 0.8, "purple"), ("waiting, 2", "queue", 2.0, "amber"), ("first word, 5 min", "first", 1.0, "blue"), ("inside, 18", "inside", 18.0, "green")]
    x = 40
    for name, key, limit, kind in curves:
        pts = []
        for a, b in zip(hour["curve"], hour["curve"][1:] + [None]):
            pts.append((at(a["minute"] * 60 + 120), up(a[key] / limit)))
            if b and a[key] / limit <= top < b[key] / limit:  # it leaves the picture here
                f = (top - a[key] / limit) / (b[key] / limit - a[key] / limit)
                pts.append((at(a["minute"] * 60 + 120 + 240 * f), up(top)))
                break
        c.line(pts, PAL[kind][0], 4)
        c.line([(x, y + 11), (x + 24, y + 11)], PAL[kind][0], 5)
        x = c.text(x + 30, y, name, 14)[2] + 16
    if x > 830:
        c.problems.append("legend of the signals too long")
    for m in range(0, 61, 10):
        c.text_c(at(m * 60), base + 14, str(m), 14, color=QUIET)
    c.text(x0 + w, base + 26, "minutes", 14, color=QUIET, anchor="r")
    c.text_c((at(late) + at(3600)) / 2, up(top) - 12, "promises broken", 14, color=PAL["red"][0])
    _para(c, 40, base + 48, f"Each line is the first crowd, against its own limit; the bands are the median of {d['seeds']}. A server that is ordered inside the yellow band ({start:.0f} s, the time that a new one needs) comes too late. "
                            "\"GPU busy\" is above its limit from the first minutes on, in the quiet hour too: one single request keeps a server busy.", 780, 16)
    if min(r["busy"] for r in quiet["curve"]) <= 0.9:
        c.problems.append("busy is not always above its limit")
    follow = {(r["hour"], r["alarm"]): r for r in d["following"]}
    rows = []
    for a in d["alarms"]:
        cells = [ALARMS[a]]
        for hr in (hour, longer):
            lead = hr["lead_s"][a]
            cells.append(("never", BAD) if lead is None else (f"{_num(lead)} s before", GOOD if lead > 2 * start else SLOW) if lead >= start else (f"{_num(lead)} s before" if lead >= 0 else f"{_num(-lead)} s after", BAD))
        cells.append((f"minute {quiet['fires_s'][a] / 60:.0f}", BAD) if quiet["fires_s"][a] is not None else ("never", GOOD))
        cells += [_shade(min(follow[hr["hour"], a]["useful_pct"] for hr in (hour, longer)), 98, 90), _num(follow[quiet["hour"], a]["server_hours"])]
        rows.append(cells)
    x = 850
    low = _table(c, x, y, [235, 140, 140, 120, 120, 110], ["signal and limit", "more people", "longer answers", "quiet hour", "autoscaler", "server hours"], rows, size=15, h=32, gap=5,
                 below=["for each server", "it fires", "it fires", "it fires", "worse hour", "quiet hour"])
    _para(c, x, low + 6, f"Before: until the first minute of several in which fewer than 95% are useful. The last two columns: useful answers, in the worse of the two hours, and cost with an autoscaler that follows this signal, nothing in reserve ({d['seeds_following']} crowds).", 900, 15, step=20)


def _spares_panel(c: Canvas) -> None:
    d = _g("spares")
    y = _panel(c, 20, 1208, 890, 1778, f"3. Servers in reserve: {d['formula']} by the formula, {d['formula_with_a_death']} if one may die (spares.json)", "purple")
    rows = {(r["spare"], r["death"]): r["broken_pct"] for r in d["rows"]}
    spares = sorted({r["spare"] for r in d["rows"]})
    x0, base, w, h, top = 90, y + 244, 770, 190, 25
    c.text(40, y, f"The load grows by {d['growth_a_minute']} chats a second each minute, and a new server needs {d['start_s']:.0f} s.", 16, color=QUIET)
    for v in (0, 10, 20):
        c.line([(x0, base - v / top * h), (x0 + w, base - v / top * h)], GRID, 1.5)
        c.text(x0 - 8, base - v / top * h - 10, f"{v}%", 14, color=QUIET, anchor="r")
    for i, n in enumerate(spares):
        cx = x0 + (i + 0.5) * w / len(spares)
        for death, kind, dx in ((False, "purple", -68), (True, "red", 4)):
            v = rows[n, death]
            c.rect(cx + dx, base - max(2, v / top * h), cx + dx + 64, base, 3, *PAL[kind][::-1], 2.2)
            c.text_c(cx + dx + 32, base - v / top * h - 13, f"{_num(v)}%", 15)
        c.text_c(cx, base + 14, f"{n} in reserve", 16, bold=True)
        c.text_c(cx, base + 35, f"${_num(n * 24 * d['dollars_an_hour'])} a day", 15, color=QUIET)
    x = _box_key(c, 40, base + 56, "purple", "promises broken")
    _box_key(c, x, base + 56, "red", "broken, and one server dies as well")
    c.text(40, base + 96, "A server that is not needed any more leaves", 17, bold=True)
    leave = [[r["way"], _num(r["retired"]), (_num(r["cut"]), BAD if r["cut"] else GOOD), _num(r["moved"]), f"{_num(r['stood_still_s'])} s"] for r in d["leaving"]]
    _table(c, 40, base + 124, [330, 100, 120, 120, 130], ["its answers", "retired", "cut", "moved", "longest pause"], leave, size=15, h=29, gap=5)


def _box_key(c: Canvas, x, y, kind, text):
    c.rect(x, y, x + 30, y + 21, 4, *PAL[kind][::-1], 2)
    return c.text(x + 38, y + 1, text, 15)[2] + 28


def _jobs_panel(c: Canvas) -> None:
    d = _g("spares")
    y = _panel(c, 910, 1208, 1780, 1778, "4. A crowd, a flood: jobs give way, and a limit needs a fair line", "green")
    x = 930
    c.text(x, y, "Batch jobs fill the servers when a crowd of chats comes (spares.json)", 17, bold=True)
    rows = [[r["way"].replace("batch jobs", "jobs").replace("no jobs", "no batch jobs"), _shade(r["crowd_useful_pct"], 90), _num(round(r["job_tokens_min"]))] for r in d["jobs"]]
    low = _table(c, x, y + 26, [450, 180, 190], ["beside the chats run", "chats: useful", "tokens of jobs a minute"], rows, size=15, h=26, gap=4)
    f = _g("flood")
    c.text(x, low + 12, f"One customer sends {_num(f['flood_s'])} books a second for four minutes (flood.json)", 17, bold=True)
    rows = [[r["shield"].replace("a line that is fair between customers", "a line that is fair between customers").replace("the flood is batch work, ", "the flood is jobs, "), _shade(r["useful_pct"], 90), _num(round(r["flood_tokens_min"]))] for r in f["rows"]]
    _table(c, x, low + 38, [450, 180, 190], ["protection", "the others: useful", "flood: tokens a minute"], rows, size=15, h=25, gap=4)


def _death_panel(c: Canvas) -> None:
    d = _g("server_dies")
    one = d["one_answer"]
    y = _panel(c, 20, 1802, 1780, 2194, f"5. One of {d['servers']} servers dies, a new one needs {d['back_after_s']:.0f} s: no answer has to be cut, but at 6 chats/s three are too few (server_dies.json)", "red")
    rows, before = [], None
    for r in d["rows"]:
        slow = r["until_back_useful_pct"]
        rate = f"{_num(r['rate'])} chats/s"
        rows.append([rate if rate != before else None, r["way"].replace("one of them at a time per server", "one at a time per server"), (_num(r["cut"]), BAD if r["cut"] else GOOD), f"{_num(r['pause_p50_s'])}, {_num(r['pause_most_s'])} s", _shade(slow, 95, 60),
                     f"{_num(r['until_back_lowest_pct'])} to {_num(r['until_back_highest_pct'])}", f"{_num(r['smaller_pct'])}%"])
        before = rate
    _table(c, 40, y, [100, 430, 75, 130, 130, 135, 115], ["load", "the answers that it was writing", "cut", "pause", "useful", "of 8 crowds", "smaller"], rows, size=15, h=24, gap=4,
           below=["", "", "off", "p50, longest", "until then", "lowest, highest", "model"])
    if d["seeds"] != 8:
        c.problems.append("not 8 crowds")
    x = 1220
    c.text(x, y, "Nothing twice, nothing missing", 18, bold=True)
    yy = _para(c, x, y + 30, f"One answer of {one['words']} words loses its server after word {one['died_after']}. Another one reads the prompt and these words again ({one['read_again']} tokens) and goes on. The words are the same as without the death; "
                             f"one gap is {_num(one['gap_at_the_move_ms'])} ms instead of {_num(one['usual_gap_ms'])}, at an idle server.", 535, 16)
    big = [r for r in d["rows"] if r["rate"] == 6.0]
    c.text(x, yy + 12, "Moving saves answers, not capacity", 18, bold=True)
    _para(c, x, yy + 42, f"At 4 chats a second three servers are enough. At 6 they are not, whatever happens to the answers: only the smaller model makes a clear difference ({_num(big[-1]['smaller_pct'])}% of the answers come from it, and each says so). "
                         f"Among the other ways, reading each prompt at once is the worst.", 535, 16)


def _day_panel(c: Canvas) -> None:
    d = _g("day")
    y = _panel(c, 20, 2212, 1780, 3086, "6. One day with a death at 10:30 and a flood at 14:00, built in three ways: " + ", ".join(f"{_num(r['useful_pct'])}%" for r in d["versions"]) + " of the chats are useful (day.json)", "blue")
    if (d["death"], d["flood"]) != (10.5, 14.0):
        c.problems.append("other hours")
    kinds = ("red", "amber", "green")
    x = 40
    for r, kind in zip(d["versions"], kinds):
        c.line([(x, y + 12), (x + 40, y + 12)], PAL[kind][0], 5)
        x = c.text(x + 50, y, r["version"], 17)[2] + 36
    x0, w = 100, 1080
    base, h = y + 214, 150
    for v in (0, 50, 100):
        c.line([(x0, base - v / 100 * h), (x0 + w, base - v / 100 * h)], GRID, 1.5)
        c.text(x0 - 8, base - v / 100 * h - 10, f"{v}%", 14, color=QUIET, anchor="r")
    c.text(x0, base - h - 28, "useful chats in the hour around each point (1 crowd)", 15, bold=True)
    at = lambda hr: x0 + hr * w / 24  # noqa: E731
    for hr, text in ((d["death"], "death"), (d["flood"], "flood")):
        c.line([(at(hr), base + 112), (at(hr), base - h)], PAL["red"][0], 2, dash=True)
        c.text(at(hr) + 6, base - h - 26, text, 14, color=PAL["red"][0])
    for r, kind in zip(d["versions"], kinds):
        c.line([(at(p["hour"]), base - p["useful_pct"] / 100 * h) for p in r["curve"]], PAL[kind][0], 4)
    low, tall, most = base + 112, 76, max(p["servers"] for r in d["versions"] for p in r["curve"])
    c.text(x0, low - tall - 22, "servers that are ready, counted every half hour", 15, bold=True)
    for v in (0, most):
        c.line([(x0, low - v / most * tall), (x0 + w, low - v / most * tall)], GRID, 1.5)
        c.text(x0 - 8, low - v / most * tall - 10, str(v), 14, color=QUIET, anchor="r")
    for r, kind in zip(d["versions"], kinds):
        # Counted every half hour. Each count stands for the half hour before it: the one at 10:30 is from just before the death.
        pts = [(at(hr), low - p["servers"] / most * tall) for p in r["curve"] for hr in (p["hour"] - 0.5, p["hour"])]
        c.line(pts, PAL[kind][0], 3)
    for t in range(0, 25, 4):
        c.text_c(at(t), low + 16, f"{t}:00", 14, color=QUIET)
    x = 1220
    c.text(x, y + 24, "What the three are", 18, bold=True)
    yy = _para(c, x, y + 54, "As first built: servers in turn, five of them all day, room for the largest answer first, 600 requests a minute.", 540, 16)
    yy = _para(c, x, yy + 6, "As often built: shortest queue, answers put back, pieces of 500 tokens, and an autoscaler that waits until two people wait at each server. It orders too late, and then too many.", 540, 16)
    _para(c, x, yy + 6, f"All of this: score, limits in tokens, steps of 100 ms, requests inside as the signal, 2 in reserve, a smaller model. Each hour lasts {d['short_s'] / 60:.0f} minutes here, so the load changes four times as fast as on a real day.", 540, 16)
    rows = []
    span = lambda r, when="": f"{_num(r[when + 'lowest_pct'])} to {_num(r[when + 'highest_pct'])}"  # noqa: E731
    for r in d["versions"]:
        rows.append([r["version"], _shade(r["useful_pct"], 95, 50), span(r), f"{_num(r['first_p95_s'])} s", f"{_num(r['gap_p95_ms'])} ms", _shade(r["after_the_death_useful_pct"], 95, 50), _shade(r["in_the_flood_useful_pct"], 95, 50), span(r, "in_the_flood_"),
                     _num(r["tokens_s"]), f"{_num(r['server_hours'])}" + (f" + {_num(r['small_hours'])}" if r["small_hours"] else ""), f"${r['dollars']:,.2f}", f"${r['dollars_a_million_useful_words']:,.2f}"])
    low = _table(c, 40, low + 40, [150, 85, 125, 110, 110, 125, 100, 130, 100, 130, 110, 150], ["", "useful", "of 4 crowds", "first word", "each word", "after the death", "in the flood", "of 4 crowds", "tokens/s", "server hours", "cost", "a million useful"], rows, size=15, h=29, gap=6,
                 below=["", "chats", "lowest, highest", "p95", "p95", "useful, an hour", "useful", "lowest, highest", "", "+ small ones", "6 hours", "words"])
    c.text(40, low + 12, f"Step by step, from the first to the last ({d['seeds_steps']} crowds)", 17, bold=True)
    names = {"as first built, and put back instead of wait, cached beginnings": "as first built, but put back instead of wait, and cached beginnings", "as often built, and requests inside as the signal, 2 in reserve": "as often built, but requests inside as the signal, 2 in reserve"}
    rows = [[names.get(r["version"], r["version"]), _shade(r["useful_pct"], 95, 50), _shade(r["in_the_flood_useful_pct"], 95, 50), span(r, "in_the_flood_"), f"${r['dollars_a_million_useful_words']:,.2f}"] for r in d["steps"]]
    _table(c, 40, low + 38, [560, 100, 120, 140, 190], ["", "useful", "in the flood", "lowest, highest", "a million useful words"], rows, size=15, h=24, gap=4)
    _para(c, 1230, low + 64, "What the often built one loses, it loses mostly through its autoscaler. The limit in tokens and the score count most in the flood. The last row costs a little more, and it is there for the worst crowd: "
                                 f"{_num(d['steps'][-1]['in_the_flood_lowest_pct'])}% of it get a useful answer in the flood, and {_num(d['steps'][-2]['in_the_flood_lowest_pct'])}% in the row above.", 540, 16)


def _plan_panel(c: Canvas) -> None:
    d = _g("capacity_on_paper")
    y = _panel(c, 20, 3104, 1780, 3400, f"7. Capacity on paper: one server alone holds {d['enough'][0]['holds_to_pct']}% of it, eight hold {d['enough'][-1]['holds_to_pct']}% (capacity_on_paper.json)", "gray")
    p = d["plans"]
    if d["enough"][-1]["servers"] != 8:
        c.problems.append("not eight servers")
    rows = [["chats a second at the peak"] + [_num(x["peak_s"]) for x in p], [f"servers, each filled to {d['target_pct']}%"] + [_num(x["servers"]) for x in p], ["in reserve: broken ones, and growth"] + [_num(x["spare"]) for x in p],
            ["share of the reserve"] + [f"{_num(x['spare_share_pct'])}%" for x in p], ["dollars a month"] + [f"${_num(x['dollars_month'])}" for x in p], ["or in three zones, of which one may go"] + [_num(x["zones"]) for x in p]]
    _table(c, 40, y, [310, 120, 130, 140], ["", "1x", "10x", "100x"], rows, size=15, h=28, gap=5)
    x = 800
    shares = list(d["enough"][0]["useful_pct"])
    c.text(x, y, f"How much of the {d['paper']} chats a second on paper can one server take?", 17, bold=True)
    rows = [[f"{r['servers']} server{'s' if r['servers'] > 1 else ''}", *(_shade(r["useful_pct"][s], 95, 80) for s in shares), f"{r['holds_to_pct']}%"] for r in d["enough"]]
    low = _table(c, x, y + 28, [110, *[92] * len(shares), 180], ["", *(f"at {s}%" for s in shares), "every crowd: 95%"], rows, size=15, h=26, gap=5)
    _para(c, x, low + 6, f"Useful chats, the median of {d['seeds']} crowds. The last column: up to there at least 95% are useful in every crowd. Measured with up to {max(r['servers'] for r in d['enough'])} servers: the plans for more are paper.", 940, 16)


def scaling() -> Canvas:
    c = Canvas(3524, "Under load: which server, how many, and what happens on a bad day",
               "Every measured number is read from scalability/model-serving-capacity/tests/regression/golden/ (virtual clock, fixed seeds). Useful: both promises kept.")
    _choosing_panel(c)
    _signals_panel(c)
    _spares_panel(c)
    _jobs_panel(c)
    _death_panel(c)
    _day_panel(c)
    _plan_panel(c)
    _key(c, [("green", "good; all of this; inside"), ("amber", "in between; as often built; waiting"), ("red", "bad; as first built; a death"), ("blue", "first word"), ("purple", "memory; broken promises"), ("gray", "busy; the plan"),
             ("teal", "choosing"), ("dash-red", "a limit, or the moment of trouble")])
    return c


# ---------------------------------------------------------------------------
# lld: the parts inside the services
# ---------------------------------------------------------------------------
def _class(c: Canvas, x0, y0, x1, name, file, calls, fields=(), kind="teal"):
    """A class or a module: name and file, what is called on it, and below, on purple, the data it keeps."""
    stroke, fill = PAL[kind]
    low = y0 + 56 + 22 * len(calls) + (22 * len(fields) + 12 if fields else 4)
    c.rect(x0, y0, x1, low, 12, fill, stroke, 2.5)
    if fields:
        c.rect(x0 + 3, low - 22 * len(fields) - 9, x1 - 3, low - 3, 9, (236, 226, 255) if kind == "purple" else PAL["purple"][1])
    c.text(x0 + 12, y0 + 6, name, 18, bold=True)
    c.text(x0 + 12, y0 + 29, file, 15, color=QUIET)
    y = y0 + 53
    for i, line in enumerate([*calls, *fields]):
        if i == len(calls):
            y = low - 22 * len(fields) - 7
        c.text(x0 + 12, y, line, 15, color=INK if i < len(calls) else PAL["purple"][0])
        if text_width(line, 15) > x1 - x0 - 20:
            c.problems.append(f"{name}: too wide: {line!r} by {round(text_width(line, 15) - (x1 - x0 - 20))}")
        y += 22
    return Box(x0, y0, x1, low)


def _step(c: Canvas, x, y, name, color=EDGE):
    """The number of a call, beside its line."""
    c.circle(x, y, 12, color)
    c.text_c(x, y, name, 14, bold=True, color=WHITE)


def _lane(c: Canvas, x0, y0, x1, y1, title, kind, tx=None):
    """The process that the boxes in it belong to."""
    stroke, _ = PAL[kind]
    c.rect(x0, y0, x1, y1, 16, ZONE_FILL, stroke, 2)
    c.text(tx or x0 + 16, y0 + 9, title, 18, bold=True, color=stroke)


def lld() -> Canvas:
    c = Canvas(2384, "Inside the services: one question on its way in, and its words on their way back",
               "scalability/model-serving-capacity/serving/. Names and files as in the code. Numbers: one question. Letters: how servers come and go.")
    green, back = PAL["green"][0], PAL["blue"][0]
    top, low = 212, 1176
    _lane(c, 20, top, 566, low, "Gateway", "blue", 300)
    _lane(c, 636, top, 1170, low, "Router", "teal")
    _lane(c, 1240, top, 1784, low, "Model server", "teal")

    # The gateway.
    cu = box(c, 87, 124, 247, 172, "Customers", [], "gray", title_size=18)
    door = _class(c, 52, 252, 282, "CustomerDoor", "doors.py", ["_read(), handle()"], ["_beginnings"], "blue")
    keys = _class(c, 336, 252, 534, "Functions", "keys.py", ["read_login()", "sign_call()"], (), "blue")
    gate = _class(c, 52, 428, 282, "Gateway", "gateway.py", ["open(), first_words()"], ["count, tokens, recent,", "kept, missed, inside"], "blue")
    lim = _class(c, 336, 428, 534, "Limiter", "limits.py", ["admit(), settle(), set()"], ["Bucket: per_minute", "Grant: taken, open"], "green")
    visit = _class(c, 52, 640, 282, "_Visit", "gateway.py", ["words(), ended()", "_end(), _too_late()"], ["Work (work.py): id,", "customer, prompt, largest,", "kind, written, smaller", "grant, came, first, last"], "blue")
    link = _class(c, 336, 640, 534, "Link", "live.py", ["send(work, listener)"], ["to, path, key, port"], "blue")
    ulog = _class(c, 336, 842, 534, "UsageLog", "usage.py", ["write(), flush()"], ["waiting, lost"], "purple")
    store = _class(c, 336, 1000, 534, "UsageStore", "usage.py", ["write(), sums()"], ["Line: id, customer,", "prompt, written, used,", "taken, cached, moves"], "purple")
    tell = _class(c, 52, 984, 282, "_Teller", "doors.py", ["words(), begin(), ended()"], ["Stream: kind, state"], "blue")
    c.arrow([(cu.cx, cu.y1), (cu.cx, door.y0)])
    _step(c, 187, 194, "1")
    c.arrow([(door.x1, 306), (keys.x0, 306)])
    _step(c, 309, 286, "2")
    c.arrow([(167, door.y1), (167, gate.y0)])
    _step(c, 147, 396, "3")
    c.arrow([(gate.x1, 500), (lim.x0, 500)])
    _step(c, 309, 480, "4")
    c.arrow([(167, gate.y1), (167, visit.y0)])
    _step(c, 187, 606, "5")
    c.arrow([(visit.x1, 716), (link.x0, 716)])
    _step(c, 309, 736, "6")

    # The router.
    rdoor = _class(c, 668, 252, 898, "RouterDoor", "doors.py", ["_read(), handle(): /ask"], ["_once: calls it has had"])
    router = _class(c, 668, 428, 898, "Router", "router.py", ["send(), _dispatch()", "_open(), _choose()", "score(), _go()", "_words(), _ended()", "add(), load(), _look()"], ["entries, line, _moved,", "_trips, count, pauses"])
    line = _class(c, 960, 252, 1154, "FairLine", "line.py", ["come(), put(), take()", "charge(), go()"], ["_accounts: spent, here"], "green")
    breaker = _class(c, 960, 424, 1154, "Breaker", "breaker.py", ["ready(), enter()", "heard(), result()"], ["in_a_row, opened"], "green")
    entry = _class(c, 960, 588, 1154, "Entry", "router.py", (), ["report, trips, unread", "Report (engine.py):", "waiting, unread, free,", "pace, blocks"])
    trip = _class(c, 960, 806, 1154, "_Trip", "router.py", (), ["work: words so far", "total: End (work.py)", "entry, waits, losses,", "avoid, charged"])
    slink = _class(c, 668, 806, 898, "Link", "live.py", ["send(), ask()"], ["to, path, key, port"])
    rlines = _class(c, 668, 1000, 898, "_Lines", "doors.py", ["words(), ended()"], ["_stream, about, _told"])
    c.arrow([(link.x1, 690), (578, 690), (578, 276), (rdoor.x0, 276)])
    _step(c, 652, 256, "7")
    c.arrow([(783, rdoor.y1), (783, router.y0)])
    _step(c, 803, 400, "8")
    c.arrow([(router.x1, 446), (929, 446), (929, 330), (line.x0, 330)])
    _step(c, 909, 386, "9")
    _step(c, 947, 386, "11")
    c.arrow([(router.x1, 500), (breaker.x0, 500)])
    _step(c, 929, 481, "10")
    _step(c, 929, 519, "13")
    c.arrow([(router.x1, 602), (entry.x0, 602)])
    _step(c, 929, 582, "12")
    c.arrow([(740, router.y1), (740, slink.y0)])
    _step(c, 720, 780, "14")
    c.arrow([(router.x1, 632), (944, 632), (944, 870), (trip.x0, 870)])

    # The model server.
    mdoor = _class(c, 1272, 252, 1512, "ModelDoor", "doors.py", ["_read(), handle():", "/write, /report"], ["_once: calls it has had"])
    server = _class(c, 1272, 448, 1512, "ModelServer", "engine.py", ["submit(), cancel(), report()", "_between(), _join(), _room()", "_begin(), _share(), _do()", "_put_back(), _tell_word()"], ["reading, writing, chats, jobs", "count: Counts"])
    memory = _class(c, 1566, 448, 1756, "Memory", "memory.py", ["known(), cost()", "use(), grow()", "publish(), leave()"], ["private, blocks,", "_kept, limit"], "purple")
    text = _class(c, 1566, 680, 1756, "Text", "prompts.py", ["names(), write()"], ["words, owner, public"], "purple")
    run = _class(c, 1272, 806, 1512, "Run", "engine.py", (), ["work, to_read, shared,", "written, put_back, seen"])
    mlines = _class(c, 1272, 1000, 1512, "_Lines", "doors.py", ["words(), ended()"], ["_stream, _cuts"])
    c.arrow([(850, slink.y1), (850, 981), (1205, 981), (1205, 276), (mdoor.x0, 276)])
    _step(c, 1256, 256, "15")
    c.arrow([(1392, mdoor.y1), (1392, server.y0)])
    _step(c, 1412, 420, "16")
    c.arrow([(server.x1, 520), (memory.x0, 520)])
    _step(c, 1539, 500, "17")
    c.arrow([(server.x1, 610), (1539, 610), (1539, 736), (text.x0, 736)])
    _step(c, 1539, 590, "18")
    c.arrow([(1392, server.y1), (1392, run.y0)])

    # The words, on their way back.
    c.arrow([(1290, server.y1), (1290, 760), (1253, 760), (1253, 1050), (mlines.x0, 1050)], color=back, sw=3.5)
    _step(c, 1273, 960, "19", back)
    _bridge(c, 1205, 768, WHITE)
    _bridge(c, 944, 768, ZONE_FILL)
    c.arrow([(mlines.x0, 1080), (1224, 1080), (1224, 768), (860, 768), (860, router.y1)], color=back, sw=3.5)
    _step(c, 840, 740, "20", back)
    c.arrow([(router.x0, 560), (648, 560), (648, 1040), (rlines.x0, 1040)], color=back, sw=3.5)
    c.arrow([(rlines.x0, 1086), (610, 1086), (610, 796), (visit.x1, 796)], color=back, sw=3.5)
    _step(c, 309, 776, "21", back)
    c.arrow([(150, visit.y1), (150, tell.y0)], color=back, sw=3.5)
    _step(c, 130, 930, "22", back)
    _step(c, 170, 930, "26", back)
    c.arrow([(tell.x0, 1040), (36, 1040), (36, 148), (cu.x0, 148)], color=back, sw=3.5)
    c.arrow([(visit.x1, 666), (309, 666), (309, 544), (lim.x0, 544)], color=back, sw=3.5)
    _step(c, 331, 606, "23", back)
    c.arrow([(visit.x1, 824), (309, 824), (309, 900), (ulog.x0, 900)], color=back, sw=3.5)
    _step(c, 309, 922, "24", back)
    c.arrow([(435, ulog.y1), (435, store.y0)], color=back, sw=3.5)
    _step(c, 455, 976, "25", back)

    # Enough servers.
    y0, y1 = 1226, 1650
    _lane(c, 190, y0, 1784, y1, "Enough servers: no question waits for this", "green", 1010)
    op = box(c, 40, 1303, 160, 1357, "Operators", [], "gray", title_size=16)
    admin = _class(c, 210, 1282, 440, "AdminDoor", "admin.py", ["handle(), _enter()", "_look(), _change()"], ["audit, turned_away"], "blue")
    auto = _class(c, 540, 1282, 790, "Autoscaler", "autoscaler.py", ["_round(), look(), switch()"], ["on, want, looked, log"], "green")
    gauges = _class(c, 540, 1522, 790, "Gauges", "autoscaler.py", ["read(): six signals"], ["_at, _asked, _busy"], "amber")
    fleet = _class(c, 900, 1282, 1160, "Fleet", "fleet.py", ["order(), retire(), here()", "_load(), _warm(), _ready()", "_gone()"], ["members, dead, done"], "green")
    member = _class(c, 900, 1522, 1160, "Member", "fleet.py", (), ["name, model, ordered,", "state, ready, server"], "purple")
    weights = _class(c, 1270, 1282, 1490, "WeightsStore", "fleet.py", ["load(model, done)"], ["up, slow"], "purple")
    live = _class(c, 1560, 1282, 1764, "LiveSystem", "live.py", ["_server_opens()", "_server_closes()"], ["ports: Server"], "green")
    c.arrow([(op.x1, op.cy), (admin.x0, op.cy)])
    c.arrow([(admin.x1, 1330), (auto.x0, 1330)])
    c.arrow([(auto.x1, 1316), (fleet.x0, 1316)], color=green, sw=3.5)
    _step(c, 826, 1296, "b", green)
    _step(c, 860, 1296, "d", green)
    _step(c, 772, 1300, "a", green)
    c.arrow([(330, admin.y1), (330, 1474), (845, 1474), (845, 1380), (fleet.x0, 1380)])
    _bridge(c, 665, 1474, ZONE_FILL)
    c.arrow([(665, auto.y1), (665, gauges.y0)], color=green, sw=3.5)
    _step(c, 685, 1500, "c", green)
    c.arrow([(1030, fleet.y1), (1030, member.y0)], color=green, sw=3.5)
    c.arrow([(fleet.x1, 1330), (weights.x0, 1330)], color=green, sw=3.5)
    _step(c, 1215, 1310, "e", green)
    c.arrow([(fleet.x1, 1424), (1525, 1424), (1525, 1360), (live.x0, 1360)], color=green, sw=3.5)
    _step(c, 1342, 1446, "f", green)
    c.arrow([(1660, live.y0), (1660, 1202), (1770, 1202), (1770, 310), (mdoor.x1, 310)], color=green, sw=3.5)
    # An operator sets a limit.
    _bridge(c, 550, 796, ZONE_FILL, upright=False)
    _bridge(c, 550, 690, ZONE_FILL, upright=False)
    c.arrow([(400, admin.y0), (400, 1192), (550, 1192), (550, 540), (lim.x1, 540)])
    # The signals come from the gateway and the router.
    _bridge(c, 578, 404, WHITE)
    for x, yy, fill in ((592, 796, WHITE), (626, 1086, WHITE), (490, 1330, ZONE_FILL), (490, 1474, ZONE_FILL)):
        _bridge(c, x, yy, fill, upright=False)
    c.line([(gauges.x0, 1600), (490, 1600), (490, 1490)], green, 3.5)
    c.arrow([(490, 1490), (490, 1210), (592, 1210), (592, 404), (262, 404), (262, gate.y0)], color=green, sw=3.5)
    c.arrow([(626, 1210), (626, 470), (router.x0, 470)], color=green, sw=3.5)
    c.line([(592, 1210), (626, 1210)], green, 3.5)
    _join(c, 592, 1210, green)
    # A server is ready, or gone.
    _bridge(c, 926, 981, ZONE_FILL, upright=False)
    _bridge(c, 926, 768, ZONE_FILL, upright=False)
    c.arrow([(980, fleet.y0), (980, 1200), (926, 1200), (926, 700), (884, 700), (884, router.y1)], color=green, sw=3.5, both=True)
    _step(c, 946, 1130, "g", green)
    _step(c, 906, 1130, "h", green)
    c.text(1240, 1500, "Member.state", 16, bold=True)
    x, k = 1240, None
    for name in ("machine", "weights", "warming", "ready", "draining"):
        before, k = k, chip(c, x, 1546, name, "green", size=15, h=32, pad=10)
        if before:
            c.arrow([(before.x1, 1562), (k.x0, 1562)], color=green)
        x = k.x1 + 32
    c.arrow([(member.x1, 1562), (1240, 1562)], dash=True)
    c.text(1240, 1592, "60 s, 150 s and 30 s for a new large-1; then until it is not needed", 15, color=QUIET)

    # The calls in words.
    y = _panel(c, 20, 1690, 1780, 2262, "The calls in words", "gray")
    columns = [(40, 560, EDGE, [
        ("1", "POST /v1/answers comes in: _read(), then handle()"), ("2", "read_login(): only the signed login says who it is"), ("3", "open(): a name for the question; does it fit at all?"),
        ("4", "admit(): prompt and largest answer, from the Bucket"), ("5", "let in, and a timer of 600 s if it is a chat"), ("6", "send(): the Work, on a thread of its own"),
        ("7", "POST /ask: check_call(), and Once.check()"), ("8", "send(): a _Trip, and a patience of 5 s for a chat"), ("9", "come(), put(): it stands in line"),
        ("10", "ready(): which servers may get something"), ("11", "take(): whose turn is it, for whom is there a place?"), ("12", "score() of every server that _fits(): the best one"),
        ("13", "enter(): a ticket, for the result later"), ("14", "send(): prompt, and the words that are out already"), ("15", "POST /write: check_call(), and Once.check()")]),
        (640, 560, EDGE, [
            ("16", "submit(): a Run, in the line for chats or for jobs"), ("17", "_join(): known(), cost(), use(), grow()"), ("18", "_do(): the step is over; write() is the next word"),
            ("19", "words(): a line of JSON for each word"), ("20", "_words(): heard() by the breaker, kept in the _Trip"), ("21", "words(): the first one is timed"),
            ("22", "words(): an event for the customer"), ("", "At the end leave() frees the memory, and ended()"), ("", "comes the same way, through _ended() of the Router."),
            ("23", "settle(): what was taken and not used goes back"), ("24", "write(): one Line, with counts and without a word"), ("25", "write(): or it waits in the UsageLog"),
            ("26", "ended(): the last event"), ("", "A server is lost: _ended() puts the _Trip into _moved,"), ("", "and _choose() finds another one with the same model.")]),
        (1240, 530, green, [
            ("a", "every 15 s: _round(), then look()"), ("b", "here(): how many are ready, how many are coming?"), ("c", "read(): load(), the reports, first_words()"),
            ("d", "order(), or retire(): first one that is still coming"), ("e", "_load(): the weights, when there is a machine"), ("f", "_ready(): a ModelServer, its door and its port"),
            ("g", "add(): an Entry; whoever waits can go there"), ("h", "_look(): two questions without an answer, no word"), ("", "between them: on_gone(), and _gone() takes it out."),
            ("", "By hand: _enter() writes the audit first, then"), ("", "_change() orders or retires a server, sets the limit"), ("", "of a customer, or switches the autoscaler."),
            ("", "retire(): the server is draining, _empty() looks"), ("", "once a second, _out() takes it away.")])]
    for x, width, color, rows in columns:
        yy = y + 14
        for name, words in rows:
            if name:
                _step(c, x + 12, yy, name, back if name in ("19", "20", "21", "22", "23", "24", "25", "26") else color)
            c.text(x + 34, yy - 11, words, 16)
            if text_width(words, 16) > width - 34:
                c.problems.append(f"too long: {words!r}")
            yy += 33
    c.arrow([(30, 1690), (30, low)], dash=True)
    c.arrow([(1000, 1690), (1000, y1)], dash=True)
    legend(c, [("gray", "people, words"), ("blue", "doors"), ("teal", "services"), ("green", "brakes, and what sets the number of servers"), ("amber", "measures"), ("purple", "data that is kept or handed over"), ("arrow", "a question, a call"),
               ("arrow-blue", "its words, and the end"), ("arrow-green", "the autoscaler and the fleet"), ("dash", "detail of")])
    return c


# ---------------------------------------------------------------------------
# deployment: how it would run on AWS
# ---------------------------------------------------------------------------
# Number, where, what the AWS documentation says, and what this lesson would set.
DEPLOY_ROWS = [
    ["1", "load balancer, idle timeout", "ends a connection that is silent for 60 s", "leave it, for streams: the gateway writes a comment line after 10 s"],
    ["2", "load balancer, leaving target", "gives a gateway 300 s to finish; at most 3,600 s", "more than 600 s, the deadline of a chat; longer jobs ask again"],
    ["3", "ECS, stop timeout", "30 s; on Managed Instances up to 24 h, on Fargate 120 s at most", "more than 600 s for whoever holds a stream: gateway, router, servers"],
    ["4", "ECS Managed Instances", "every instance is drained after 14 days, its tasks are replaced", "leaving has to work with nobody watching: finish the answers first"],
    ["5", "On-Demand Capacity Reservation", "costs the same, used or not; holds machines in one zone", "the servers for the quiet hours, and the ones in reserve"],
    ["6", "EC2 quota", "0 vCPUs of GPU instances, until more are granted", "ask for more, weeks before the first server is needed"],
    ["7", "Application Auto Scaling", "holds a number at its target; without data it changes nothing", "a reserve is no part of that: so a target below 18, and a least number"],
    ["8", "Cloud Map, DiscoverInstances", "names 100 servers in one answer, up to 1,000 if asked", "ask for 1,000: of more than 100, each answer names another 100"],
    ["9", "DynamoDB, one item", "takes at most 1,000 write units a second", "take and give back are two writes: about 500 requests a second for one customer"],
    ["10", "Data Firehose", "writes after 300 s, or 128 MB with Parquet", "right for bills, too late for limits: these are in DynamoDB"],
    ["11", "Secrets Manager, with ECS", "a task reads a secret only when it starts", "a new key needs new tasks; meanwhile both keys have to be good"],
]


def deployment() -> Canvas:
    c = Canvas(2264, "How it would run on AWS: GPU servers in three zones, and what keeps them ready",
               "Not deployed: this is the plan. One region; every task in a private subnet. Red numbers: settings that matter here, in the table below.")
    green, amber, red, teal = (PAL[k][0] for k in ("green", "amber", "red", "teal"))
    gray = PAL["gray"][0]
    floor = (232, 236, 242)

    def mark(x, y, name):
        """The number of a row in the table below."""
        w = 26 if len(name) == 1 else 32
        c.rect(x, y, x + w, y + 24, 6, PAL["red"][1], red, 2)
        c.text_c(x + w / 2, y + 12, name, 15, bold=True, color=red)

    # Region, network, zones.
    c.rect(200, 124, 1784, 1552, 18, None, gray, 2)
    c.text(218, 134, "AWS region", 19, bold=True, color=gray)
    c.rect(214, 252, 1262, 1430, 16, ZONE_FILL, gray, 2)
    c.text(230, 261, "VPC", 18, bold=True, color=gray)
    cols = [(328 + i * 256, 570 + i * 256) for i in range(3)]
    for (x0, x1), name in zip(cols, "abc"):
        c.poly([(x0, 262), (x1, 262), (x1, 1418), (x0, 1418)], floor)
        c.text(x0 + 14, 269, f"Zone {name}", 17, bold=True, color=gray)
    mids = [(a + b) / 2 for a, b in cols]

    cu = box(c, 20, 306, 180, 384, "Customers", ["chats and jobs"], "gray", title_size=19, line_size=16)
    lb = box(c, 342, 306, 1068, 384, "Application Load Balancer", ["a node in the public subnet of each zone; HTTPS; streams stay open"], "blue", title_size=19, line_size=16)
    mark(998, 313, "1")
    mark(1032, 313, "2")
    c.arrow([(cu.x1, 345), (lb.x0, 345)])

    # The cluster.
    c.rect(290, 414, 1116, 1272, 14, None, teal, 2)
    c.text_c((mids[0] + mids[1]) / 2, 433, "ECS on Managed Instances", 15, bold=True, color=teal)
    c.text_c((mids[1] + mids[2]) / 2 - 30, 433, "private subnets", 15, color=teal)
    mark(1048, 421, "3")
    mark(1080, 421, "4")
    bands = {}

    def band(name, y, h, kind, title, notes, where=cols):
        c.rect(320, y, where[-1][1] + 10, y + h, 12, None, PAL[kind][0], 1.6)
        bands[name] = Box(320, y, where[-1][1] + 10, y + h)
        return [box(c, x0 + 6, y + 9, x1 - 6, y + h - 9, title, notes, kind, title_size=18, line_size=15) for x0, x1 in where]

    gws = band("gateway", 454, 98, "blue", "Gateway task", ["login, limits, deadline", "gateway.py, doors.py"])
    ros = band("router", 626, 100, "teal", "Router task", ["router.py: line, marks,", "breakers, words so far"])
    sms = band("small", 794, 78, "teal", "small-1 task", ["the smaller model; a GPU"])
    las = band("large", 910, 106, "teal", "large-1 task", ["engine.py; a GPU, and the", "weights on its NVMe disk"])
    ads = band("admin", 1168, 86, "blue", "Operators' door", ["admin.py: /admin/..."], cols[:2])
    for m, g in zip(mids, gws):
        c.arrow([(m, lb.y1), (m, g.y0)])
    for y, frm, to, words in ((591, gws, ros, ("POST /ask, signed", "to any router")), (761, ros, sms, ("POST /write, /report", "to any server"))):
        for m, a, b in zip(mids, frm, to):
            c.line([(m, a.y1), (m, y)])
            c.arrow([(m, y), (m, b.y0)])
            _join(c, m, y)
        c.line([(mids[0], y), (mids[2], y)])
        for k, w in enumerate(words):
            c.text_c((mids[k] + mids[k + 1]) / 2, y, w, 15, color=QUIET, bg=floor)
    c.arrow([(mids[0], 761), (301, 761), (301, bands["large"].cy), (320, bands["large"].cy)])
    for (x0, x1), l in zip(cols, las):
        r = box(c, x0 + 6, 1062, x1 - 6, 1126, "Capacity Reservation", ["machines held for large-1"], "amber", title_size=17, line_size=15)
        c.arrow([(r.cx, r.y0), (r.cx, bands["large"].y1)], color=amber)
    mark(1006, 1027, "5")
    mark(1038, 1027, "6")

    # The operators' way in.
    il = box(c, 344, 1326, 820, 1392, "Application Load Balancer, internal", ["no address on the internet"], "blue", title_size=18, line_size=15)
    for m, a in zip(mids[:2], ads):
        c.arrow([(m, il.y0), (m, a.y1)])
    va = box(c, 344, 1464, 820, 1534, "AWS Verified Access", ["asks who it is at every request, and keeps a log"], "blue", title_size=18, line_size=15)
    op = box(c, 20, 1464, 180, 1534, "Operators", ["on call"], "gray", title_size=19, line_size=16)
    c.arrow([(op.x1, op.cy), (va.x0, op.cy)])
    c.arrow([(va.cx, va.y0), (va.cx, il.y1)])
    c.arrow([(320, 1210), (268, 1210), (268, bands["router"].cy), (320, bands["router"].cy)], color=green, sw=3.5)
    c.text(222, 1228, "status,", 14, color=green)
    c.text(222, 1246, "drain", 14, color=green)

    # The way out of the network.
    ep = box(c, 1138, 290, 1254, 1398, "Endpoints", ["the private", "way to the", "services", "of the", "region.", "", "No way to", "the open", "internet"], "blue", title_size=16, line_size=16)
    for name in ("gateway", "router"):
        b = bands[name]
        c.arrow([(b.x1, b.cy - 14), (ep.x0, b.cy - 14)])
        c.arrow([(b.x1, b.cy + 14), (ep.x0, b.cy + 14)], dash=True)
    for name in ("small", "large"):
        c.arrow([(bands[name].x1, bands[name].cy), (ep.x0, bands[name].cy)], dash=True)
    x, y = bands["admin"].x1, bands["admin"].cy
    c.arrow([(x, y - 28), (ep.x0, y - 28)], color=green, sw=3.5)
    c.arrow([(x, y), (ep.x0, y)])
    c.arrow([(x, y + 28), (ep.x0, y + 28)], dash=True)
    for dy, words, color in ((-28, "orders", green), (0, "limits, audit", QUIET), (28, "image, keys, logs", QUIET)):
        c.text(864, y + dy - 21, words, 15, color=color)

    # Services of the region.
    a0, a1, b0, b1 = 1298, 1522, 1558, 1766
    es = box(c, a0, 146, b1, 244, "Amazon ECS", ["starts and stops tasks, spreads them over the zones,", "and enters each one in Cloud Map"], "amber", title_size=19, line_size=16)
    rows = [("cw", "CloudWatch", ["requests inside for each", "large-1; logs of tasks"], "amber"), ("cm", "AWS Cloud Map", ["addresses of routers", "and model servers"], "purple"),
            ("dy", "DynamoDB", ["one item a customer:", "what is left of the limit"], "purple"), ("se", "Secrets Manager", ["LOGIN, ADMIN and", "HOP key"], "purple"), ("er", "Amazon ECR", ["the images; their layers", "come from S3"], "purple"),
            ("s3", "S3: weights", ["one copy a version,", "loaded at every start"], "purple"), ("fu", "Data Firehose", ["one line a request,", "from the gateway"], "purple"),
            ("fa", "Data Firehose", ["the audit: every order", "of an operator"], "purple"), ("pr", "Managed Prometheus", ["GET /metrics, collected", "beside each task"], "amber")]
    at = {}
    for i, (key, title, lines, kind) in enumerate(rows):
        y = 290 + i * 126
        at[key] = box(c, a0, y, a1, y + 98, title, lines, kind, title_size=16, line_size=15)
        solid = key in ("cm", "dy", "fu", "fa")
        c.arrow([(ep.x1, y + 49), (a0, y + 49)], dash=not solid)
    aa = box(c, b0, 290, b1, 388, "Auto Scaling", ["below 18 inside each,", "at least base + spare"], "amber", title_size=18, line_size=15)
    at_ = box(c, b0, 930, b1, 1008, "Amazon Athena", ["bills, capacity plans"], "blue", title_size=18, line_size=16)
    us = box(c, b0, 1046, b1, 1144, "S3: usage", ["Parquet, counts and", "never a word"], "purple", title_size=18, line_size=16)
    au = box(c, b0, 1172, b1, 1270, "S3: audit", ["a bucket of its own,", "apart from usage"], "purple", title_size=18, line_size=16)
    sn = box(c, b0, 1298, b1, 1396, "Amazon SNS", ["wakes somebody up"], "amber", title_size=18, line_size=16)
    c.arrow([(1538, es.y1), (1538, at["cm"].cy), (a1, at["cm"].cy)], dash=True)
    _bridge(c, 1538, 339, WHITE)
    c.arrow([(a1, 339), (b0, 339)], color=amber)
    c.arrow([(aa.cx, aa.y0), (aa.cx, es.y1)], color=amber)
    c.arrow([(a0, 180), (1100, 180), (1100, 414)], color=amber)
    c.arrow([(1200, ep.y0), (1200, 216), (a0, 216)], color=green, sw=3.5)
    c.arrow([(a1, us.cy), (b0, us.cy)])
    c.arrow([(a1, au.cy), (b0, au.cy)])
    c.arrow([(at_.cx, at_.y1), (at_.cx, us.y0)])
    c.arrow([(a1, sn.cy), (b0, sn.cy)], color=amber)
    c.arrow([(sn.cx, sn.y1), (sn.cx, 1578), (100, 1578), (100, op.y1)], color=amber)
    mark(b0 + 4, 296, "7")
    mark(a0 + 6, at["cm"].y0 + 6, "8")
    mark(a0 + 6, at["dy"].y0 + 6, "9")
    mark(a0 + 6, at["fu"].y0 + 6, "10")
    mark(a1 - 38, at["se"].y1 - 30, "11")
    c.text(b0, 410, "In the lesson, and here", 16, bold=True)
    y = 438
    for here, there in (("Fleet", "Amazon ECS"), ("Autoscaler", "Application Auto Scaling"), ("Router.entries", "Cloud Map, /report"), ("Limiter", "DynamoDB"), ("Keys", "Secrets Manager"), ("WeightsStore", "S3, then the NVMe disk"), ("UsageStore", "Firehose, S3"), ("AdminDoor.audit", "Firehose, S3: audit"), ("LiveSystem.metrics", "Managed Prometheus")):
        c.text(b0, y, here, 15, bold=True)
        c.text(b0 + 12, y + 20, there, 15, color=QUIET)
        y += 47
    c.text(860, 1470, "A dot joins lines. Where one has a gap, they only cross.", 16, color=QUIET)
    c.text(860, 1494, "Limits, usage log and audit: each has a store of its own.", 16, color=QUIET)

    # The table.
    y = _panel(c, 20, 1616, 1780, 2142, "What to set: the middle column comes from the AWS documentation (links in the guide)", "red")
    _table(c, 40, y, [40, 310, 640, 712], ["", "where", "what AWS does", "what this system needs"], DEPLOY_ROWS, size=15, h=33, gap=5)
    c.arrow([(1700, 1616), (1700, 1552)], color=red, dash=True)
    legend(c, [("gray", "people, network"), ("blue", "doors, ways, questions"), ("teal", "services"), ("purple", "stores"), ("amber", "starts, measures, alerts"), ("red", "see the table"), ("arrow", "call"), ("dash", "at the start, news, logs, metrics"),
               ("arrow-green", "order of an operator"), ("arrow-amber", "servers: how many, where; alert"), ("dash-red", "detail of")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling, "deployment": deployment, "lld": lld}

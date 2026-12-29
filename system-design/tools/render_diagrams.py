#!/usr/bin/env python3
"""Render the architecture and algorithm diagrams of every system-design pattern.

Usage (from the repository root):

    python3 system-design/tools/render_diagrams.py            # write all images
    python3 system-design/tools/render_diagrams.py --check    # only lay out and validate

For every pattern folder this writes two images, each as SVG and PNG
(the first six patterns are drawn in this file; every later case study keeps
its two diagrams in ``tools/diagrams/<pattern>.py``, loaded by ``load_plugins``):

    system-design/<pattern>/docs/architecture.{svg,png}
    system-design/<pattern>/docs/algorithms.{svg,png}

How it works
------------
Each diagram is described once, as a list of drawing operations on a
``Canvas`` (rounded boxes, arrows, text, circles, polylines). Two small
back-ends turn that list into files:

* ``render_png`` draws it with Pillow at 2x and downsamples (smooth edges);
* ``render_svg`` writes the same operations as hand-written SVG XML.

So the PNG and the SVG always show the same picture. Text is measured with
the DejaVu Sans font that the PNG uses; the SVG asks for the same font first.

The output is deterministic: no randomness, no dates, no network. Numbers
that come from the lessons (key movement, hit ratios, write costs, snapshot
costs) are read from each folder's ``tests/regression/golden/*.json``, so a
regenerated golden file is reflected the next time the images are rendered.
The other worked examples (smooth weighted round robin, the hash rings, the
token bucket timeline, the Snowflake bit split) are computed here with the
same rules as the lesson code, never typed in by hand.

Before writing anything the script validates every layout: text must fit
inside its box, stay on the canvas and never overlap other text. Any
problem is printed and the script exits with status 1.

Requirements: Python 3.10+ and Pillow. DejaVu fonts (``fonts-dejavu-core``
on Debian/Ubuntu) must be installed; the font directory can be overridden
with the ``DIAGRAM_FONT_DIR`` environment variable.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import sys
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
from xml.sax.saxutils import escape

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent  # the system-design/ folder

FONT_DIR = Path(os.environ.get("DIAGRAM_FONT_DIR", "/usr/share/fonts/truetype/dejavu"))
FONT_FILES = {
    (False, False): "DejaVuSans.ttf",
    (True, False): "DejaVuSans-Bold.ttf",
    (False, True): "DejaVuSansMono.ttf",
    (True, True): "DejaVuSansMono-Bold.ttf",
}
SVG_FONT = "DejaVu Sans, Verdana, Arial, sans-serif"
SVG_MONO = "DejaVu Sans Mono, Menlo, Consolas, monospace"

WIDTH = 1800  # every image; readable when GitHub scales it to the page width
SCALE = 2  # PNG supersampling factor

# ---------------------------------------------------------------------------
# Colours: (stroke, fill) pairs plus text colours. One meaning per colour is
# kept across all images and explained in each image's legend line.
# ---------------------------------------------------------------------------
WHITE = (255, 255, 255)
INK = (31, 41, 55)
QUIET = (75, 85, 99)
EDGE = (100, 110, 125)
ZONE_FILL = (248, 250, 252)
LEGEND_FILL = (239, 246, 255)
PAL = {
    "blue": ((37, 99, 235), (235, 242, 255)),
    "green": ((5, 150, 105), (236, 253, 245)),
    "red": ((220, 38, 38), (254, 242, 242)),
    "amber": ((217, 119, 6), (255, 247, 237)),
    "purple": ((124, 58, 237), (245, 240, 255)),
    "teal": ((13, 148, 136), (240, 253, 250)),
    "gray": ((107, 114, 128), (249, 250, 251)),
}


@lru_cache(maxsize=None)
def font(size: float, bold: bool = False, mono: bool = False) -> ImageFont.FreeTypeFont:
    path = FONT_DIR / FONT_FILES[(bold, mono)]
    if not path.exists():
        sys.exit(f"font not found: {path} (install DejaVu fonts or set DIAGRAM_FONT_DIR)")
    return ImageFont.truetype(str(path), size=round(size))


def text_width(s: str, size: float, bold: bool = False, mono: bool = False) -> float:
    return font(size, bold, mono).getlength(s)


def line_height(size: float, bold: bool = False, mono: bool = False) -> int:
    ascent, descent = font(size, bold, mono).getmetrics()
    return ascent + descent


def wrap(s: str, size: float, max_width: float, bold: bool = False) -> list[str]:
    """Greedy word wrap using real font metrics."""
    lines: list[str] = []
    current = ""
    for word in s.split():
        candidate = f"{current} {word}".strip()
        if current and text_width(candidate, size, bold) > max_width:
            lines.append(current)
            current = word
        else:
            current = candidate
    if current:
        lines.append(current)
    return lines


# ---------------------------------------------------------------------------
# Canvas: records drawing operations and checks the layout.
# ---------------------------------------------------------------------------
class Canvas:
    def __init__(self, height: int, title: str, subtitle: str, width: int = WIDTH):
        self.w, self.h = width, height
        self.ops: list[tuple] = []
        self.texts: list[tuple[tuple[float, float, float, float], str]] = []
        self.problems: list[str] = []
        self.rect(0, 0, width, height, r=0, fill=WHITE)
        self.text(40, 26, title, 36, bold=True)
        self.text(40, 78, subtitle, 21, color=QUIET)

    # -- primitives ---------------------------------------------------------
    def rect(self, x0, y0, x1, y1, r=14, fill=None, stroke=None, sw=2.0):
        self.ops.append(("rect", x0, y0, x1, y1, r, fill, stroke, sw))

    def line(self, pts, color=EDGE, sw=3.0, dash=False):
        self.ops.append(("line", [tuple(p) for p in pts], color, sw, dash))

    def poly(self, pts, fill, stroke=None):
        self.ops.append(("poly", [tuple(p) for p in pts], fill, stroke))

    def circle(self, cx, cy, r, fill=None, stroke=None, sw=2.0):
        self.ops.append(("circle", cx, cy, r, fill, stroke, sw))

    def text(self, x, y, s, size=19, bold=False, color=INK, anchor="l", mono=False, bg=None, check=True):
        """Draw ``s`` with its top at ``y``; ``anchor`` is l(eft), m(iddle) or r(ight) of ``x``."""
        w = text_width(s, size, bold, mono)
        x0 = {"l": x, "m": x - w / 2, "r": x - w}[anchor]
        box = (x0, y, x0 + w, y + line_height(size, bold, mono))
        if bg is not None:
            self.rect(box[0] - 6, box[1] - 2, box[2] + 6, box[3] + 2, r=6, fill=bg)
        self.ops.append(("text", x, y, s, size, bold, color, anchor, mono))
        if check:
            self.texts.append((box, s))
        return box

    def text_c(self, cx, cy, s, size=19, **kw):
        """Text centred on the point (cx, cy)."""
        return self.text(cx, cy - line_height(size, kw.get("bold", False)) / 2, s, size, anchor="m", **kw)

    # -- composite shapes -----------------------------------------------------
    def arrow(self, pts, label=None, at=None, color=EDGE, sw=3.0, dash=False, both=False,
              label_size=18, label_color=QUIET):
        pts = [tuple(p) for p in pts]
        body = list(pts)
        body[-1] = _towards(pts[-1], pts[-2], 10)
        if both:
            body[0] = _towards(pts[0], pts[1], 10)
        self.line(body, color, sw, dash)
        self._head(pts[-2], pts[-1], color)
        if both:
            self._head(pts[1], pts[0], color)
        if label:
            if at is None:
                seg = max(zip(pts, pts[1:]), key=lambda ab: math.dist(*ab))
                at = ((seg[0][0] + seg[1][0]) / 2, (seg[0][1] + seg[1][1]) / 2)
            self.text_c(at[0], at[1], label, label_size, color=label_color, bg=WHITE)

    def _head(self, p0, p1, color, length=16):
        a = math.atan2(p1[1] - p0[1], p1[0] - p0[0])
        self.poly([p1,
                   (p1[0] - length * math.cos(a - 0.42), p1[1] - length * math.sin(a - 0.42)),
                   (p1[0] - length * math.cos(a + 0.42), p1[1] - length * math.sin(a + 0.42))], color)

    # -- validation -------------------------------------------------------------
    def validate(self, name: str) -> list[str]:
        out = [f"{name}: {p}" for p in self.problems]
        for (x0, y0, x1, y1), s in self.texts:
            if x0 < 4 or y0 < 4 or x1 > self.w - 4 or y1 > self.h - 4:
                out.append(f"{name}: text off canvas: {s!r} at {(round(x0), round(y0), round(x1), round(y1))}")
        boxes = self.texts
        for i in range(len(boxes)):
            for j in range(i + 1, len(boxes)):
                a, b = boxes[i][0], boxes[j][0]
                if min(a[2], b[2]) - max(a[0], b[0]) > 1 and min(a[3], b[3]) - max(a[1], b[1]) > 1:
                    out.append(f"{name}: text overlap: {boxes[i][1]!r} / {boxes[j][1]!r}")
        return out


def _towards(p, q, d):
    """Point ``d`` pixels from ``p`` in the direction of ``q``."""
    L = math.dist(p, q) or 1.0
    return (p[0] + (q[0] - p[0]) * d / L, p[1] + (q[1] - p[1]) * d / L)


@dataclass
class Box:
    x0: float
    y0: float
    x1: float
    y1: float

    @property
    def cx(self):
        return (self.x0 + self.x1) / 2

    @property
    def cy(self):
        return (self.y0 + self.y1) / 2


def box(c: Canvas, x0, y0, x1, y1, title, lines=(), kind="blue", title_size=22, line_size=18,
        sw=2.5, mono=False, title_color=INK) -> Box:
    """Rounded box with a bold, centred title and centred body lines."""
    stroke, fill = PAL[kind]
    c.rect(x0, y0, x1, y1, 14, fill, stroke, sw)
    gap = 5
    heights = [line_height(title_size, True)] + [line_height(line_size, False, mono) for _ in lines]
    total = sum(heights) + gap * len(lines)
    if total > (y1 - y0) - 12:
        c.problems.append(f"box {title!r} too short for its text ({total} > {(y1 - y0) - 12})")
    y = y0 + ((y1 - y0) - total) / 2
    cx = (x0 + x1) / 2
    avail = (x1 - x0) - 24
    for i, s in enumerate([title, *lines]):
        size, bold = (title_size, True) if i == 0 else (line_size, False)
        m = mono and i > 0
        if text_width(s, size, bold, m) > avail:
            c.problems.append(f"text {s!r} wider than its box ({round(text_width(s, size, bold, m))} > {avail})")
        c.text(cx, y, s, size, bold=bold, anchor="m", mono=m, color=title_color if i == 0 else (INK if kind != "gray" else QUIET))
        y += heights[i] + gap
    return Box(x0, y0, x1, y1)


def zone(c: Canvas, x0, y0, x1, y1, label, kind="gray", size=19):
    """A labelled background area that groups boxes."""
    stroke, _ = PAL[kind]
    c.rect(x0, y0, x1, y1, 18, ZONE_FILL, stroke, 1.6)
    c.text(x0 + 18, y0 + 10, label, size, bold=True, color=stroke)


def chip(c: Canvas, x, y, s, kind="blue", size=18, h=34, pad=12, bold=False, mono=False) -> Box:
    """Small rounded label; returns its box so arrows can connect chips."""
    w = text_width(s, size, bold, mono) + 2 * pad
    stroke, fill = PAL[kind]
    c.rect(x, y, x + w, y + h, 10, fill, stroke, 2)
    c.text(x + w / 2, y + (h - line_height(size, bold, mono)) / 2, s, size, bold=bold, anchor="m", mono=mono)
    return Box(x, y, x + w, y + h)


def legend(c: Canvas, items):
    """The key at the bottom: colour swatches and arrow styles with their meaning.

    ``items`` are ``(kind, label)`` pairs. A kind is a box colour from ``PAL``, ``arrow`` or ``dash``
    (a grey line), ``arrow-<colour>`` or ``dash-<colour>`` (a coloured line), ``line-blue``,
    ``dot-green`` or ``x-red``. A key that is too long for one row takes a second one: leave 34 px more
    room above it for each extra row.
    """
    def swatch(kind):
        if kind.startswith(("arrow", "dash")):
            return 58
        return {"line-blue": 52, "dot-green": 28, "x-red": 28}.get(kind, 42)

    left = 40 + text_width("Legend", 18, bold=True) + 26
    rows, x = [[]], left
    for kind, label in items:
        w = swatch(kind) + text_width(label, 18) + 30
        if rows[-1] and x + w - 30 > c.w - 40:
            rows.append([])
            x = left
        rows[-1].append((kind, label))
        x += w
        if x - 30 > c.w - 40:
            c.problems.append(f"legend item too long: {label!r}")
    y0 = c.h - 64 - 34 * (len(rows) - 1)
    c.rect(20, y0, c.w - 20, c.h - 16, 12, LEGEND_FILL)
    cy = y0 + 24
    c.text(40, cy - line_height(18, True) / 2, "Legend", 18, bold=True)
    for row in rows:
        x = left
        for kind, label in row:
            style, _, colour = kind.partition("-")
            if style in ("arrow", "dash"):
                c.arrow([(x, cy), (x + 46, cy)], color=PAL[colour][0] if colour else EDGE, dash=(style == "dash"))
            elif kind == "line-blue":
                c.line([(x, cy), (x + 40, cy)], PAL["blue"][0], 4)
            elif kind == "dot-green":
                c.circle(x + 10, cy, 8, PAL["green"][0])
            elif kind == "x-red":
                cross(c, x + 10, cy, 8, PAL["red"][0])
            else:
                stroke, fill = PAL[kind]
                c.rect(x, cy - 11, x + 32, cy + 11, 6, fill, stroke, 2)
            x += swatch(kind)
            x = c.text(x, cy - line_height(18) / 2, label, 18, color=QUIET)[2] + 30
        cy += 34


def cross(c: Canvas, cx, cy, r, color, sw=3.5):
    c.line([(cx - r, cy - r), (cx + r, cy + r)], color, sw)
    c.line([(cx - r, cy + r), (cx + r, cy - r)], color, sw)


def ring_point(cx, cy, r, frac):
    """Point on a circle; ``frac`` 0 is 12 o'clock, increasing clockwise."""
    a = 2 * math.pi * frac
    return (cx + r * math.sin(a), cy - r * math.cos(a))


def arc(cx, cy, r, f0, f1, step=0.004):
    """Polyline points clockwise from ``f0`` to ``f1`` (``f1`` may exceed 1)."""
    n = max(2, int((f1 - f0) / step) + 1)
    return [ring_point(cx, cy, r, f0 + (f1 - f0) * i / (n - 1)) for i in range(n)]


def ring_label(c: Canvas, cx, cy, r, frac, s, size=17, placed=None, **kw):
    """Label a point on a ring, pushing the label outwards until it overlaps no earlier label."""
    placed = placed if placed is not None else []
    h = line_height(size, kw.get("bold", False))
    w = text_width(s, size, kw.get("bold", False))
    for extra in (36, 62, 88, 114):
        x, y = ring_point(cx, cy, r + extra, frac)
        bb = (x - w / 2, y - h / 2, x + w / 2, y + h / 2)
        if all(min(bb[2], o[2]) - max(bb[0], o[0]) <= 1 or min(bb[3], o[3]) - max(bb[1], o[1]) <= 1 for o in placed):
            break
    if extra > 36:
        c.line([ring_point(cx, cy, r + 14, frac), ring_point(cx, cy, r + extra - 14, frac)], (203, 208, 216), 1.5)
    placed.append(bb)
    return c.text_c(x, y, s, size, **kw)


def golden(pattern: str, name: str):
    return json.loads((ROOT / pattern / "tests" / "regression" / "golden" / name).read_text())


# ---------------------------------------------------------------------------
# Back-ends
# ---------------------------------------------------------------------------
def _hex(c):
    return "#%02x%02x%02x" % c


def _dashes(pts, on=14, off=9):
    """Split a polyline into dash segments."""
    segs, carry, drawing = [], 0.0, True
    for a, b in zip(pts, pts[1:]):
        L = math.dist(a, b)
        pos = 0.0
        while pos < L:
            length = (on if drawing else off) - carry
            end = min(L, pos + length)
            if drawing:
                t0, t1 = pos / L, end / L
                segs.append(((a[0] + (b[0] - a[0]) * t0, a[1] + (b[1] - a[1]) * t0),
                             (a[0] + (b[0] - a[0]) * t1, a[1] + (b[1] - a[1]) * t1)))
            if end - pos < length:
                carry += end - pos
            else:
                carry, drawing = 0.0, not drawing
            pos = end
    return segs


def render_png(c: Canvas, path: Path):
    S = SCALE
    img = Image.new("RGB", (c.w * S, c.h * S), WHITE)
    d = ImageDraw.Draw(img)
    for op in c.ops:
        kind = op[0]
        if kind == "rect":
            _, x0, y0, x1, y1, r, fill, stroke, sw = op
            width = max(1, round(sw * S)) if stroke else 0
            if r:
                d.rounded_rectangle([x0 * S, y0 * S, x1 * S, y1 * S], radius=r * S, fill=fill, outline=stroke, width=width)
            else:
                d.rectangle([x0 * S, y0 * S, x1 * S, y1 * S], fill=fill, outline=stroke, width=width)
        elif kind == "line":
            _, pts, color, sw, dash = op
            sp = [(x * S, y * S) for x, y in pts]
            w = max(1, round(sw * S))
            if dash:
                for a, b in _dashes(sp, 14 * S, 9 * S):
                    d.line([a, b], fill=color, width=w)
            else:
                d.line(sp, fill=color, width=w, joint="curve")
        elif kind == "poly":
            _, pts, fill, stroke = op
            d.polygon([(x * S, y * S) for x, y in pts], fill=fill, outline=stroke)
        elif kind == "circle":
            _, cx, cy, r, fill, stroke, sw = op
            d.ellipse([(cx - r) * S, (cy - r) * S, (cx + r) * S, (cy + r) * S], fill=fill, outline=stroke,
                      width=max(1, round(sw * S)) if stroke else 0)
        elif kind == "text":
            _, x, y, s, size, bold, color, anchor, mono = op
            d.text((x * S, y * S), s, font=font(size * S, bold, mono), fill=color,
                   anchor={"l": "la", "m": "ma", "r": "ra"}[anchor])
    img = img.resize((c.w, c.h), Image.LANCZOS)
    img.save(path, optimize=True)


def render_svg(c: Canvas, path: Path, title: str):
    f = lambda v: f"{v:.1f}".rstrip("0").rstrip(".")  # noqa: E731 - compact numbers
    out = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{c.w}" height="{c.h}" '
           f'viewBox="0 0 {c.w} {c.h}" font-family="{SVG_FONT}" role="img" aria-label="{escape(title)}">',
           f"<title>{escape(title)}</title>"]
    for op in c.ops:
        kind = op[0]
        if kind == "rect":
            _, x0, y0, x1, y1, r, fill, stroke, sw = op
            attrs = f'fill="{_hex(fill)}"' if fill else 'fill="none"'
            if stroke:
                attrs += f' stroke="{_hex(stroke)}" stroke-width="{f(sw)}"'
            out.append(f'<rect x="{f(x0)}" y="{f(y0)}" width="{f(x1 - x0)}" height="{f(y1 - y0)}" rx="{f(r)}" {attrs}/>')
        elif kind == "line":
            _, pts, color, sw, dash = op
            p = " ".join(f"{f(x)},{f(y)}" for x, y in pts)
            extra = ' stroke-dasharray="14 9"' if dash else ""
            out.append(f'<polyline points="{p}" fill="none" stroke="{_hex(color)}" stroke-width="{f(sw)}" '
                       f'stroke-linecap="round" stroke-linejoin="round"{extra}/>')
        elif kind == "poly":
            _, pts, fill, stroke = op
            p = " ".join(f"{f(x)},{f(y)}" for x, y in pts)
            s = f' stroke="{_hex(stroke)}"' if stroke else ""
            out.append(f'<polygon points="{p}" fill="{_hex(fill)}"{s}/>')
        elif kind == "circle":
            _, cx, cy, r, fill, stroke, sw = op
            attrs = f'fill="{_hex(fill)}"' if fill else 'fill="none"'
            if stroke:
                attrs += f' stroke="{_hex(stroke)}" stroke-width="{f(sw)}"'
            out.append(f'<circle cx="{f(cx)}" cy="{f(cy)}" r="{f(r)}" {attrs}/>')
        elif kind == "text":
            _, x, y, s, size, bold, color, anchor, mono = op
            baseline = y + font(size, bold, mono).getmetrics()[0]
            attrs = f'font-size="{f(size)}" fill="{_hex(color)}"'
            if bold:
                attrs += ' font-weight="bold"'
            if anchor != "l":
                attrs += f' text-anchor="{"middle" if anchor == "m" else "end"}"'
            if mono:
                attrs += f' font-family="{SVG_MONO}"'
            out.append(f'<text x="{f(x)}" y="{f(baseline)}" {attrs} xml:space="preserve">{escape(s)}</text>')
    out.append("</svg>")
    path.write_text("\n".join(out) + "\n", encoding="utf-8")


# ---------------------------------------------------------------------------
# Small re-implementations used to compute the worked examples. Each mirrors
# the lesson code named in its docstring.
# ---------------------------------------------------------------------------
def go_hash_key(s: str) -> int:
    """load-balancing/consistenthash.go hashKey: 32-bit FNV-1a + murmur3 finaliser."""
    h = 0x811C9DC5
    for byte in s.encode():
        h ^= byte
        h = (h * 0x01000193) & 0xFFFFFFFF
    h ^= h >> 16
    h = (h * 0x85EBCA6B) & 0xFFFFFFFF
    h ^= h >> 13
    h = (h * 0xC2B2AE35) & 0xFFFFFFFF
    h ^= h >> 16
    return h


def stable_hash(key: str) -> int:
    """sharding/sharding/hashing.py stable_hash for a str key (BLAKE2b, 64 bits)."""
    return int.from_bytes(hashlib.blake2b(b"s:" + key.encode(), digest_size=8).digest(), "big")


def smooth_wrr(weights: dict[str, int], picks: int):
    """load-balancing/weighted.go: current += weight; pick max (first on ties); current -= total."""
    names = list(weights)
    total = sum(weights.values())
    current = {n: 0 for n in names}
    rows = []
    for _ in range(picks):
        for n in names:
            current[n] += weights[n]
        raised = dict(current)
        best = names[0]
        for n in names:
            if current[n] > current[best]:
                best = n
        current[best] -= total
        rows.append((raised, best, dict(current)))
    return rows


def token_bucket(capacity: int, rate: float, times: list[float]):
    """rate-limiting/tokenbucket.go: refill by elapsed time, capped; a request costs one token."""
    tokens, last = float(capacity), 0.0
    curve = [(0.0, tokens)]
    decisions = []
    for t in times:
        refill_end = last + (capacity - tokens) / rate
        if refill_end < t:
            curve.append((refill_end, float(capacity)))
        tokens = min(capacity, tokens + (t - last) * rate)
        curve.append((t, tokens))
        ok = tokens >= 1 - 1e-9
        if ok:
            tokens -= 1
            curve.append((t, tokens))
        decisions.append(ok)
        last = t
    return curve, decisions, (tokens, last)


def fixed_window(limit: int, window: float, times: list[float]):
    """rate-limiting/fixedwindow.go: count per aligned window."""
    counts: dict[int, int] = {}
    out = []
    for t in times:
        w = int(t // window)
        ok = counts.get(w, 0) < limit
        if ok:
            counts[w] = counts.get(w, 0) + 1
        out.append(ok)
    return out


def sliding_log(limit: int, window: float, times: list[float]):
    """rate-limiting/slidinglog.go: keep timestamps of allowed requests within the last window."""
    log: list[float] = []
    out = []
    for t in times:
        log = [x for x in log if x > t - window + 1e-9]
        ok = len(log) < limit
        if ok:
            log.append(t)
        out.append(ok)
    return out


BASE62 = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"  # url-shortener/src/base62.js


def base62_digits(n: int) -> list[int]:
    digits = []
    while True:
        n, r = divmod(n, 62)
        digits.append(r)
        if n == 0:
            return digits[::-1]


# ---------------------------------------------------------------------------
# load-balancing
# ---------------------------------------------------------------------------
def lb_architecture() -> Canvas:
    c = Canvas(1024, "Load balancing: reverse proxy + pluggable strategy",
               "load-balancing/ (Go). Each request: KeyFunc -> Strategy.Pick(key, alive) -> ReverseProxy -> backend. "
               "Failures feed PassiveHealth.")
    red = PAL["red"][0]
    zone(c, 30, 400, 240, 830, "Clients", "gray")
    for i, ip in enumerate(["203.0.113.7", "198.51.100.4", "192.0.2.33"]):
        box(c, 50, 450 + i * 130, 220, 540 + i * 130, "Client", [ip], "gray")
    zone(c, 320, 150, 1350, 890, "Proxy  (proxy.go)", "purple")
    zone(c, 350, 200, 1320, 335, "Strategies (one is plugged in)", "gray", 18)
    files = [("Round robin", "roundrobin.go"), ("Smooth WRR", "weighted.go"), ("Least conn.", "leastconn.go"),
             ("Consistent hash", "consistenthash.go"), ("Two choices", "p2c.go")]
    for i, (t, f) in enumerate(files):
        box(c, 366 + i * 189, 242, 548 + i * 189, 320, t, [f], "gray", title_size=17, line_size=16)
    kf = box(c, 350, 440, 660, 560, "KeyFunc", ["ClientIP(r): remote address,", "ignores X-Forwarded-For"], "blue")
    pick = box(c, 735, 440, 1000, 560, "Strategy.Pick", ["(key, alive) -> backend"], "amber")
    rp = box(c, 1080, 440, 1320, 560, "ReverseProxy", ["one per backend"], "blue")
    rs = box(c, 350, 680, 660, 810, "Responses",
             ["502 backend failed", "503 all ejected", "4xx not a failure"], "amber")
    hl = box(c, 735, 680, 1000, 810, "PassiveHealth",
             ["health.go", "MaxFails in a row: eject", "after cooldown: probation"], "red")
    backends = [("Backend a  (weight 3)", "10.0.0.1:8080, healthy", "green"),
                ("Backend b  (weight 1)", "10.0.0.2:8080, healthy", "green"),
                ("Backend c  (weight 1)", "ejected until cooldown ends", "red")]
    bx = [box(c, 1470, 290 + i * 155, 1770, 400 + i * 155, t, [s], k) for i, (t, s, k) in enumerate(backends)]

    c.arrow([(240, 500), (kf.x0, 500)])
    c.arrow([(kf.x1, 500), (pick.x0, 500)])
    c.text_c(697, 480, "key", 17, color=QUIET)
    c.arrow([(pick.cx, 335), (pick.cx, pick.y0)], "implements Strategy", dash=True)
    c.arrow([(930, pick.y1), (930, hl.y0)], "alive(b)?", both=True)
    c.arrow([(pick.x1, 500), (rp.x0, 500)])
    c.arrow([(rp.x1, 475), (1410, 475), (1410, bx[0].cy), (bx[0].x0, bx[0].cy)], "forward", at=(1410, 410))
    c.arrow([(rp.x1, 500), (bx[1].x0, 500)])
    c.arrow([(rp.x1, 525), (1410, 525), (1410, bx[2].cy), (bx[2].x0, bx[2].cy)], color=red)
    c.arrow([(1120, rp.y1), (1120, 745), (hl.x1, 745)], color=red, dash=True)
    c.text(1134, 598, "5xx or", 17, color=QUIET)
    c.text(1134, 620, "connection error:", 17, color=QUIET)
    c.text(1134, 642, "health.Failure(b)", 17, color=QUIET)
    c.arrow([(790, pick.y1), (790, 620), (505, 620), (505, rs.y0)], "no backend alive", at=(645, 620))
    c.arrow([(1302, rp.y1), (1302, 850), (505, 850), (505, rs.y1)], "the backend's answer, or 502", at=(900, 850))
    c.arrow([(rs.x0, 745), (240, 745)])
    c.text_c(280, 480, "request", 17, color=QUIET)
    c.text_c(280, 725, "answer", 17, color=QUIET)
    legend(c, [("blue", "proxy component"), ("amber", "decision / responses"), ("green", "healthy backend"),
               ("red", "failure tracking / ejected"), ("purple", "the proxy process"), ("gray", "client, strategy"),
               ("arrow", "request flow"), ("dash", "implements"), ("arrow-red", "tries that failed, before the ejection"),
               ("dash-red", "failure report")])
    return c


def lb_algorithms() -> Canvas:
    c = Canvas(1000, "Load balancing: how three strategies pick a backend",
               "Worked examples computed with the same rules as weighted.go, consistenthash.go, leastconn.go and p2c.go.")
    colors = {"a": "blue", "b": "amber", "c": "purple", "d": "teal", "e": "gray"}

    # 1. Smooth weighted round robin -----------------------------------------
    zone(c, 20, 140, 590, 910, "1. Smooth weighted round robin", "blue")
    c.text(40, 176, "weighted.go, weights a=5, b=1, c=1 (total 7)", 18, color=QUIET)
    weights = {"a": 5, "b": 1, "c": 1}
    rows = smooth_wrr(weights, 7)
    cols = [(60, "#"), (210, "current += weight"), (365, "pick"), (490, "current -= 7")]
    y = 226
    for x, h in cols:
        c.text_c(x, y, h, 17, bold=True)
    c.line([(36, y + 20), (574, y + 20)], (209, 213, 219), 2)
    fmt = lambda d: ", ".join(str(d[n]) for n in weights)  # noqa: E731
    for i, (raised, best, after) in enumerate(rows):
        cy = 270 + i * 46
        c.text_c(60, cy, str(i + 1), 18, color=QUIET)
        c.text_c(210, cy, fmt(raised), 18, mono=True)
        stroke, fill = PAL[colors[best]]
        c.rect(347, cy - 16, 383, cy + 16, 8, fill, stroke, 2)
        c.text_c(365, cy, best, 18, bold=True)
        c.text_c(490, cy, fmt(after), 18, mono=True)
    c.text(40, 600, "columns show a, b, c", 16, color=QUIET)
    seq = [best for _, best, _ in rows]
    c.text(40, 640, "Result over 7 picks:", 19, bold=True)
    x = 40
    for s in seq:
        stroke, fill = PAL[colors[s]]
        c.rect(x, 678, x + 40, 718, 8, fill, stroke, 2)
        c.text_c(x + 20, 698, s, 20, bold=True)
        x += 50
    counts = ", ".join(f"{n}={seq.count(n)}" for n in weights)
    y = 740
    for line in wrap(f"Each backend is chosen exactly its weight ({counts}), interleaved instead of the naive "
                     "burst a a a a a b c. A dead backend's credit is reset to 0, so it gets no burst when "
                     "it comes back.", 18, 530):
        c.text(40, y, line, 18, color=QUIET)
        y += 26

    # 2. Consistent hash ring --------------------------------------------------
    zone(c, 610, 140, 1180, 910, "2. Consistent hashing (IP hash)", "purple")
    c.text(630, 176, "consistenthash.go: 4 of the 160 virtual nodes per", 18, color=QUIET)
    c.text(630, 200, "backend are drawn; a key goes clockwise", 18, color=QUIET)
    cx, cy, r = 895, 490, 175
    c.circle(cx, cy, r, None, (203, 208, 216), 4)
    points = sorted((go_hash_key(f"{n}#{i}"), n) for n in "abc" for i in range(4))
    ring160 = sorted((go_hash_key(f"{n}#{i}"), n) for n in "abc" for i in range(160))

    def owner_of(h, ring=points):
        return next(((p, n) for p, n in ring if p >= h), ring[0])

    # Pick three client IPs (deterministically, the first that fit) whose clockwise walk to their owner is
    # long enough to see, that land in different places, go to different backends and have the same owner
    # on the real ring with all 160 virtual nodes per backend.
    keys, used = [], []
    for i in range(1, 255):
        ip = f"192.0.2.{i}"
        h = go_hash_key(ip)
        p, n = owner_of(h)
        walk = ((p - h) % 2**32) / 2**32
        far = all(min(abs(h / 2**32 - u), 1 - abs(h / 2**32 - u)) > 0.15 for u, _ in used)
        if 0.05 < walk < 0.2 and far and n not in [o for _, o in used] and owner_of(h, ring160)[1] == n:
            used.append((h / 2**32, n))
            keys.append((f"k{len(keys) + 1}", ip))
        if len(keys) == 3:
            break
    owners, placed = [], []
    for label, ip in keys:
        h = go_hash_key(ip)
        owner = owner_of(h)
        owners.append(owner[1])
        f0 = h / 2**32
        f1 = owner[0] / 2**32 + (1 if owner[0] < h else 0)
        stroke = PAL[colors[owner[1]]][0]
        pts = arc(cx, cy, r - 26, f0, f1)
        if len(pts) >= 2 and math.dist(pts[0], pts[-1]) > 20:
            c.arrow(pts, color=stroke, sw=3)
        c.circle(*ring_point(cx, cy, r, f0), 9, WHITE, INK, 3)
        ring_label(c, cx, cy, r, f0, label, 18, placed, bold=True)
    for p, n in points:
        stroke, fill = PAL[colors[n]]
        c.circle(*ring_point(cx, cy, r, p / 2**32), 11, stroke)
    c.text_c(cx, cy - 14, "ring of", 17, color=QUIET)
    c.text_c(cx, cy + 12, "2^32 points", 17, color=QUIET)
    y = 708
    for (label, ip), owner in zip(keys, owners):
        c.text(640, y, f"{label} = {ip}", 18, mono=True)
        stroke, fill = PAL[colors[owner]]
        c.rect(960, y - 2, 1060, y + 26, 8, fill, stroke, 2)
        c.text_c(1010, y + 12, f"-> {owner}", 17, bold=True)
        y += 36
    ch = golden("load-balancing", "consistent_hash.json")
    for line in wrap(f"Adding a backend moves only the keys on the arcs it takes over: "
                     f"{ch['moved_consistent_hash']:,} of {ch['keys']:,} keys (consistent_hash.json) instead of "
                     f"{ch['moved_hash_mod_n']:,} with hash % N.", 17, 520):
        c.text(640, y + 6, line, 17, color=QUIET)
        y += 24
    lx = 640
    for n in "abc":
        stroke, _ = PAL[colors[n]]
        c.circle(lx + 8, 244, 9, stroke)
        lx = c.text(lx + 24, 232, f"backend {n}", 17, color=QUIET)[2] + 22

    # 3. Least connections vs power of two choices -----------------------------
    zone(c, 1200, 140, 1780, 910, "3. Least connections vs P2C", "teal")
    active = {"a": 4, "b": 1, "c": 7, "d": 2, "e": 5}

    def bars(y0, highlight, sampled=()):
        for i, (n, k) in enumerate(active.items()):
            y = y0 + i * 44
            c.text_c(1240, y + 15, n, 19, bold=True)
            kind = "green" if n == highlight else ("amber" if n in sampled else "gray")
            stroke, fill = PAL[kind]
            c.rect(1265, y, 1265 + 50 * k, y + 30, 6, fill, stroke, 2.5 if kind != "gray" else 1.5)
            c.text(1275 + 50 * k, y + 4, f"{k} active", 17, color=QUIET)

    least = min(active, key=lambda n: active[n])
    c.text(1220, 180, "leastconn.go: scan all N backends,", 18, bold=True)
    c.text(1220, 206, "pick the fewest active requests", 18, color=QUIET)
    bars(246, least)
    sampled = ("c", "d")
    chosen = min(sampled, key=lambda n: active[n])
    c.text(1220, 490, "p2c.go: sample 2 distinct at random,", 18, bold=True)
    c.text(1220, 516, f"keep the less busy (here {sampled[0]} vs {sampled[1]})", 18, color=QUIET)
    bars(556, chosen, sampled)
    y = 790
    for line in wrap("O(1) per pick and no global minimum: many independent balancers do not all herd onto "
                     "the same least-loaded backend.", 17, 540):
        c.text(1220, y, line, 17, color=QUIET)
        y += 24
    legend(c, [("blue", "backend a"), ("amber", "backend b / sampled"), ("purple", "backend c"),
               ("green", "chosen backend"), ("gray", "not chosen"), ("arrow", "clockwise lookup")])
    return c


# ---------------------------------------------------------------------------
# rate-limiting
# ---------------------------------------------------------------------------
def rl_architecture() -> Canvas:
    c = Canvas(914, "Rate limiting: middleware + one Limiter interface",
               "rate-limiting/ (Go). The middleware keys each request, asks the limiter, and answers 429 with "
               "Retry-After when it says no.")
    cl = box(c, 20, 370, 180, 490, "Client", ["X-API-Key: k1"], "gray")
    zone(c, 345, 150, 1510, 790, "Service (one process)", "blue")
    kf = box(c, 385, 200, 715, 295, "KeyFunc", ['ByIP / ByHeader("X-API-Key")'], "blue")
    mw = box(c, 385, 365, 715, 495, "Middleware", ["middleware.go", "sets RateLimit-* and", "X-RateLimit-* headers"], "blue")
    hd = box(c, 385, 610, 715, 730, "Your handler", ["runs only when allowed"], "green")
    lim = box(c, 800, 365, 1060, 495, "Limiter.Allow(key)", ["limiter.go", "-> Decision"], "amber", title_size=21)
    clk = box(c, 800, 610, 1060, 730, "Clock", ["SystemClock / FakeClock"], "gray")
    algos = [("Fixed window", "fixedwindow.go"), ("Sliding window log", "slidinglog.go"),
             ("Sliding window counter", "slidingcounter.go"), ("Token bucket", "tokenbucket.go"),
             ("Leaky bucket", "leakybucket.go"), ("GCRA", "gcra.go")]
    ab = [box(c, 1135, 200 + i * 92, 1440, 276 + i * 92, t, [f], "gray", title_size=21)
          for i, (t, f) in enumerate(algos)]
    prod = box(c, 1590, 354, 1780, 584, "Fleet", ["shared state in", "Redis: INCR,", "sorted sets,", "Lua scripts"], "teal")

    c.arrow([(cl.x1, 405), (mw.x0, 405)])
    c.text_c(262, 387, "GET /search", 17, color=QUIET)
    c.arrow([(mw.x0, 455), (cl.x1, 455)], color=PAL["red"][0])
    c.text_c(262, 475, "429, Retry-After", 17, color=PAL["red"][0])
    c.arrow([(550, mw.y0), (550, kf.y1)])
    c.text(564, 320, "key", 17, color=QUIET)
    c.arrow([(550, mw.y1), (550, hd.y0)], "allowed", color=PAL["green"][0])
    c.arrow([(mw.x1, 430), (lim.x0, 430)], both=True)
    c.arrow([(930, lim.y1), (930, clk.y0)], "Now()")
    c.line([(1100, ab[0].cy), (1100, ab[-1].cy)], dash=True)
    c.line([(1475, ab[0].cy), (1475, ab[-1].cy)], PAL["teal"][0], dash=True)
    for b in ab:
        c.line([(b.x0, b.cy), (1100, b.cy)], dash=True)
        c.line([(b.x1, b.cy), (1475, b.cy)], PAL["teal"][0], dash=True)
    c.arrow([(1100, 430), (lim.x1, 430)], dash=True)
    c.arrow([(1475, prod.cy), (prod.x0, prod.cy)], color=PAL["teal"][0], dash=True)
    legend(c, [("blue", "request path"), ("amber", "limiter interface"), ("gray", "client, clock, algorithms (pick one)"),
               ("green", "your code"), ("teal", "production variant"), ("arrow", "call"), ("arrow-green", "allowed"),
               ("arrow-red", "rejected"), ("dash", "implements"), ("dash-teal", "where the state lives in a fleet")])
    return c


def rl_algorithms() -> Canvas:
    c = Canvas(1040, "Rate limiting: token bucket over time and the window edge",
               "Illustrative timelines, simulated with the same rules as tokenbucket.go, fixedwindow.go and "
               "slidinglog.go.")
    green, red = PAL["green"][0], PAL["red"][0]

    # 1. Token bucket ------------------------------------------------------------
    zone(c, 20, 140, 1780, 580, "1. Token bucket: capacity 5, refill 1 token per second", "blue")
    times = [1.0 + 0.1 * i for i in range(7)] + [2.6, 3.0, 3.3, 5.5, 5.7, 5.9, 6.1, 8.8]
    times = [round(t, 2) for t in times]
    curve, ok, (tokens, last) = token_bucket(5, 1.0, times)
    curve.append((10.0, min(5.0, tokens + (10.0 - last))))
    if tokens + (10.0 - last) > 5:
        curve.insert(-1, (last + (5 - tokens), 5.0))
    X = lambda t: 150 + t * 158  # noqa: E731 - 0..10 s
    Y = lambda k: 480 - k * 48  # noqa: E731 - 0..5 tokens
    for k in range(6):
        c.line([(X(0), Y(k)), (X(10), Y(k))], (229, 231, 235), 1.5)
        c.text(130, Y(k) - 11, str(k), 17, color=QUIET, anchor="r")
    c.text(40, 196, "tokens", 17, color=QUIET)
    c.line([(X(0), Y(5)), (X(10), Y(5))], PAL["blue"][0], 2, dash=True)
    c.line([(X(t), Y(k)) for t, k in curve], PAL["blue"][0], 4)
    for s in range(11):
        c.line([(X(s), Y(0)), (X(s), Y(0) + 8)], EDGE, 2)
        c.text_c(X(s), Y(0) + 22, f"{s} s", 16, color=QUIET)
    for t, allowed in zip(times, ok):
        if allowed:
            c.circle(X(t), 545, 7, green)
        else:
            cross(c, X(t), 545, 7, red)
    c.text(40, 534, "requests", 17, color=QUIET)
    burst_ok = sum(ok[:7])
    c.text(X(1.9), 206, f"Burst of 7 at 1.0-1.6 s: {burst_ok} pass (bucket was full), {7 - burst_ok} rejected",
           18, bg=WHITE)
    c.text(X(6.6), 254, "Idle time refills at 1 token/s,", 18, bg=WHITE)
    c.text(X(6.6), 280, "never above the capacity", 18, bg=WHITE)

    # 2. Window edge ---------------------------------------------------------------
    zone(c, 20, 610, 1780, 960, "2. Window-edge burst: limit 3 requests per 1 s window", "amber")
    reqs = [0.80, 0.85, 0.90, 1.05, 1.10, 1.15, 1.50, 2.20]
    fw = fixed_window(3, 1.0, reqs)
    sl = sliding_log(3, 1.0, reqs)
    X2 = lambda t: 420 + t * 520  # noqa: E731 - 0..2.5 s
    burst = sum(1 for t, a in zip(reqs, fw) if a and 0.8 <= t <= 1.15)
    c.text(40, 648, f"Fixed window lets {burst} requests through between 0.80 s and 1.15 s, twice the limit; "
                    "the sliding log never allows more than 3 in any 1 s.", 18, color=QUIET)
    for i, (t0, t1) in enumerate([(0, 1), (1, 2), (2, 2.5)]):
        c.rect(X2(t0), 700, X2(t1), 770, 0, (243, 244, 246) if i % 2 == 0 else (249, 250, 251))
    for t in (1, 2):
        c.line([(X2(t), 690), (X2(t), 880)], EDGE, 2, dash=True)
    rows = [("Fixed window", "fixedwindow.go", fw, 735), ("Sliding window log", "slidinglog.go", sl, 825)]
    for title, src, res, y in rows:
        c.text(40, y - 24, title, 19, bold=True)
        c.text(40, y + 2, src, 17, color=QUIET)
        for t, a in zip(reqs, res):
            if a:
                c.circle(X2(t), y, 9, green)
            else:
                cross(c, X2(t), y, 9, red)
    c.text_c(X2(0.5), 778 + 12, "window 0", 16, color=QUIET)
    c.text_c(X2(1.5), 778 + 12, "window 1", 16, color=QUIET)
    c.line([(X2(0), 880), (X2(2.5), 880)], EDGE, 2)
    for k in range(6):
        t = k * 0.5
        c.line([(X2(t), 880), (X2(t), 888)], EDGE, 2)
        c.text_c(X2(t), 902, f"{t:.1f} s", 16, color=QUIET)
    legend(c, [("dot-green", "allowed"), ("x-red", "rejected"), ("line-blue", "tokens in the bucket"),
               ("dash", "capacity / window boundary")])
    return c


# ---------------------------------------------------------------------------
# url-shortener
# ---------------------------------------------------------------------------
def url_architecture() -> Canvas:
    c = Canvas(925, "URL shortener: create and redirect paths",
               "url-shortener/ (Node.js, zero dependencies). Instances share one database; each has its own "
               "Snowflake worker id and LRU cache.")
    us = box(c, 30, 465, 170, 585, "User", ["browser"], "gray")
    lb = box(c, 240, 465, 380, 585, "LB", ["stateless", "instances"], "gray")
    ot = box(c, 460, 140, 1380, 215, "Instances 2 to N",
             ["same code, each with its own LRU cache and its own unique workerId (0-1023)"], "blue")
    zone(c, 460, 245, 1380, 815, "Instance 1 (service.js), workerId = 1", "blue")
    hd = box(c, 490, 445, 740, 605, "node:http handler", ["POST /shorten", "GET /:code", "GET /stats/:code"], "blue")
    ap = box(c, 795, 445, 965, 605, "UrlShortener", ["validate,", "create,", "resolve"], "blue", title_size=19)
    sn = box(c, 1080, 290, 1350, 380, "SnowflakeGenerator", ["snowflake.js + base62.js"], "amber", title_size=21)
    cs = box(c, 1080, 425, 1350, 515, "CachedStore", ["store.js, cache-aside"], "blue")
    lr = box(c, 1080, 585, 1350, 665, "LRU cache", ["lru.js, per instance"], "blue")
    an = box(c, 1080, 700, 1350, 790, "ClickAnalytics", ["analytics.js"], "blue")
    db = box(c, 1500, 380, 1780, 560, "Database", ["SlowStore stands in for", "DynamoDB / Cassandra /", "SQL, conditional insert"],
             "green")
    ast = box(c, 1500, 685, 1780, 805, "Analytics store", ["production only:", "click events via a queue"], "gray")

    c.arrow([(us.x1, 500), (lb.x0, 500)])
    c.arrow([(lb.x0, 550), (us.x1, 550)])
    c.arrow([(lb.x1, 500), (hd.x0, 500)])
    c.arrow([(hd.x0, 550), (lb.x1, 550)])
    for x in (205, 420):
        c.text_c(x, 482, "HTTP", 17, color=QUIET)
        c.text_c(x, 570, "302", 17, color=QUIET)
    c.arrow([(310, lb.y0), (310, ot.cy), (ot.x0, ot.cy)])
    c.arrow([(ot.x1, ot.cy), (1640, ot.cy), (1640, db.y0)], "get, insert", at=(1640, 290))
    c.arrow([(hd.x1, 525), (ap.x0, 525)])
    c.arrow([(850, ap.y0), (850, sn.cy), (sn.x0, sn.cy)])
    c.text_c(960, 315, "new link: next()", 17, color=QUIET)
    c.arrow([(ap.x1, 470), (cs.x0, 470)])
    c.text_c(1020, 451, "get(code)", 17, color=QUIET)
    c.text_c(1020, 491, "insert", 17, color=QUIET)
    c.arrow([(850, ap.y1), (850, an.cy), (an.x0, an.cy)])
    c.text_c(960, 725, "record(click)", 17, color=QUIET)
    c.text_c(960, 766, "stats: summary(code)", 17, color=QUIET)
    c.arrow([(lr.cx, cs.y1), (lr.cx, lr.y0)], both=True)
    c.text(1230, 539, "get / set", 17, color=QUIET)
    c.arrow([(cs.x1, 470), (db.x0, 470)])
    c.text_c(1440, 451, "miss: get", 17, color=QUIET)
    c.text_c(1440, 491, "new: insert", 17, color=QUIET)
    c.arrow([(an.x1, an.cy), (ast.x0, an.cy)], dash=True)
    c.text_c(1440, 725, "async", 17, color=QUIET)
    legend(c, [("blue", "service instance"), ("amber", "ID generation"), ("green", "source of truth"),
               ("gray", "outside this lesson"), ("arrow", "call / answer"), ("dash", "production-only path")])
    return c


def url_algorithms() -> Canvas:
    c = Canvas(1010, "URL shortener: from Snowflake ID to short code",
               "Worked example computed with the bit layout of snowflake.js and the alphabet of base62.js.")
    # 1. Bit layout ----------------------------------------------------------------
    zone(c, 20, 140, 1780, 430, "1. Snowflake: 64-bit ID = 0 | 41-bit time | 10-bit worker | 12-bit sequence", "blue")
    ms, worker, seq = 86_400_000, 5, 0  # one day after the 2026-01-01 epoch
    ident = (ms << 22) | (worker << 12) | seq
    X = lambda bit: 100 + bit * 25  # noqa: E731
    parts = [(0, 1, "gray", "0", None), (1, 42, "blue", "timestamp: ms since 2026-01-01 (41 bits, ~69.7 years)",
                                         f"{ms:,} ms = 2026-01-02 00:00 UTC"),
             (42, 52, "amber", "worker id (10)", f"worker {worker}"),
             (52, 64, "purple", "sequence (12)", f"sequence {seq}")]
    for b0, b1, kind, label, value in parts:
        stroke, fill = PAL[kind]
        c.rect(X(b0), 210, X(b1), 280, 6, fill, stroke, 2.5)
        c.text_c((X(b0) + X(b1)) / 2, 245, label, 18, bold=kind != "gray")
        if value:
            c.text_c((X(b0) + X(b1)) / 2, 306, value, 18, color=QUIET)
    for bit, lbl in [(0, "bit 63"), (42, "bit 21"), (52, "bit 11"), (64, "bit 0")]:
        c.text(X(bit) + (2 if bit not in (0, 64) else 0), 186, lbl, 15, color=QUIET,
               anchor="r" if bit == 64 else "l")
    c.text_c(900, 360, f"id = ({ms:,} << 22) | ({worker} << 12) | {seq} = {ident:,}", 20, bold=True, mono=True)
    c.text_c(900, 396, "1,024 workers x 4,096 ids per millisecond each, with no coordination", 18, color=QUIET)

    # 2. Base62 ------------------------------------------------------------------------
    zone(c, 20, 460, 1780, 710, "2. Base62 encode: repeated divmod by 62, alphabet 0-9 a-z A-Z", "amber")
    digits = base62_digits(ident)
    code = "".join(BASE62[d] for d in digits)
    n = len(digits)
    step = 132
    x0 = (WIDTH - (n * step - 22)) / 2
    for i, d in enumerate(digits):
        x = x0 + i * step
        b = box(c, x, 510, x + 110, 610, BASE62[d], [f"= {d}"], "amber", title_size=30, line_size=18)
        c.text_c(b.cx, 630, f"x 62^{n - 1 - i}", 16, color=QUIET)
    c.text_c(900, 672, f"{ident:,}  ->  \"{code}\"  ->  https://sho.rt/{code}", 21, bold=True, mono=True)

    # 3. Read path ---------------------------------------------------------------------
    zone(c, 20, 740, 1780, 930, "3. GET /:code with cache-aside (store.js)", "green")
    flows = [("hit", [("lru.get(code): hit", "green"), ("302 Location", "blue")]),
             ("miss", [("lru.get: miss", "amber"), ("db.get(code)", "green"), ("lru.set(code)", "blue"),
                       ("302 Location", "blue")]),
             ("unknown", [("lru.get: miss", "amber"), ("db.get: none", "red"), ("404, not cached", "red")])]
    y = 782
    for label, steps in flows:
        c.text(50, y + 6, label, 18, bold=True)
        x, prev = 170, None
        for s, kind in steps:
            b = chip(c, x, y, s, kind, size=17)
            if prev:
                c.arrow([(prev.x1, prev.cy), (b.x0, b.cy)])
            prev, x = b, b.x1 + 48
        y += 48
    ny = 790
    for line in wrap("Every redirect also calls analytics.record(code, referrer host). 302 + no-store keeps "
                     "clicks countable; 301 lets browsers cache the redirect.", 17, 480):
        c.text(1270, ny, line, 17, color=QUIET)
        ny += 25
    legend(c, [("gray", "sign bit, always 0"), ("blue", "timestamp / response"), ("amber", "worker id / base62 digit / miss"),
               ("purple", "sequence"), ("green", "cache hit / store"), ("red", "not found"), ("arrow", "next step")])
    return c


# ---------------------------------------------------------------------------
# caching
# ---------------------------------------------------------------------------
def caching_architecture() -> Canvas:
    c = Canvas(1026, "Caching: TTL cache, single-flight loads, write policies",
               "caching/ (Python). Reads go through a TTL cache, a miss is loaded once per key, writes go to the "
               "database and then invalidate.")
    cl = box(c, 30, 220, 200, 330, "Client", ["browser / API"], "gray")
    sv = box(c, 270, 205, 590, 345, "HTTP service", ["http_service.py", "GET/PUT /products/<id>"], "blue")
    tt = box(c, 740, 205, 1060, 345, "TTLCache", ["ttl.py, injected clock", "expiry with +/- jitter"], "blue")
    sf = box(c, 740, 450, 1060, 590, "SingleFlight", ["stampede.py", "one load per key at a time"], "amber")
    db = box(c, 1210, 450, 1500, 590, "FakeDatabase", ["source of truth,", "counts reads / writes"], "green")
    st = box(c, 30, 450, 350, 590, "GET /stats", ["stats.py: hits, misses,", "evictions, database reads"], "gray")
    zone(c, 1210, 160, 1780, 380, "Eviction policies (same get / put interface)", "purple")
    box(c, 1235, 210, 1485, 350, "LRU", ["lru.py", "evict least recent"], "purple")
    box(c, 1510, 210, 1760, 350, "LFU", ["lfu.py, O(1)", "evict least frequent"], "purple")
    zone(c, 30, 720, 1780, 910, "Write policies (write_policies.py)", "teal")
    ca = box(c, 60, 775, 600, 885, "Cache-aside", ["write DB, then delete the key", "what the HTTP service does"], "teal")
    wt = box(c, 630, 775, 1170, 885, "Write-through", ["write cache and DB together"], "teal")
    wb = box(c, 1200, 775, 1750, 885, "Write-back", ["cache only, flush later (max_dirty)"], "teal")

    c.arrow([(cl.x1, 275), (sv.x0, 275)])
    c.arrow([(sv.x1, 250), (tt.x0, 250)])
    c.text_c(665, 234, "get(key)", 18, color=QUIET)
    c.arrow([(sv.x1, 310), (tt.x0, 310)])
    c.text_c(665, 326, "delete(key)", 18, color=QUIET)
    c.arrow([(900, tt.y1), (900, sf.y0)], "miss / expired", at=(900, 392))
    c.arrow([(sf.x1, 520), (db.x0, 520)], "1 read", at=(1128, 520))
    c.arrow([(310, sv.y1), (310, st.y0)], "counters", at=(310, 392))
    c.arrow([(470, sv.y1), (470, 635), (1290, 635), (1290, db.y1)], "PUT: write DB first, then delete the key",
            at=(870, 635))
    c.arrow([(tt.x1, 275), (1210, 275)], dash=True)
    teal = PAL["teal"][0]
    c.arrow([(500, ca.y0), (500, 685), (1420, 685), (1420, db.y1)], color=teal)
    c.line([(wt.cx, wt.y0), (wt.cx, 685)], teal)
    c.line([(1475, wb.y0), (1475, 685), (1420, 685)], teal)
    c.text_c(1160, 702, "each policy reads and writes the DB; write-back later", 17, color=teal, bg=WHITE)
    c.arrow([(1640, 720), (1640, 380)], color=teal)
    c.text_c(1640, 508, "each policy keeps its", 17, color=teal, bg=WHITE)
    c.text_c(1640, 532, "entries in one of these", 17, color=teal, bg=WHITE)
    legend(c, [("blue", "read path"), ("amber", "stampede protection"), ("green", "source of truth"),
               ("purple", "eviction"), ("teal", "write policy"), ("gray", "client, counters"), ("arrow", "call"),
               ("arrow-teal", "policy's calls"), ("dash", "same interface, not a call: TTLCache has its own LRU eviction")])
    return c


def caching_algorithms() -> Canvas:
    c = Canvas(1090, "Caching: stampede, eviction and write costs",
               "Top: one hot key expires while requests keep arriving. Bottom: numbers read from "
               "caching/tests/regression/golden/ (seeded workloads).")
    red, green, blue = PAL["red"], PAL["green"], PAL["blue"]
    zone(c, 20, 140, 1780, 610, "1. A hot key expires; the query takes 200 ms; a request arrives every 25 ms", "amber")
    n, query_ms, every = 8, 200, 25
    for side, (x0, x1, title, color) in enumerate([(60, 870, "Without single-flight", red[0]),
                                                    (950, 1760, "With single-flight (stampede.py)", green[0])]):
        T = lambda ms: x0 + 60 + ms * (x1 - x0 - 80) / 420  # noqa: E731
        c.text(x0, 182, title, 20, bold=True, color=color)
        for i in range(n):
            y = 232 + i * 34
            arrive = i * every
            c.text(x0, y + 1, f"r{i + 1}", 17, color=QUIET)
            if side == 0:
                c.rect(T(arrive), y, T(arrive + query_ms), y + 24, 5, red[1], red[0], 2)
            elif i == 0:
                c.rect(T(0), y, T(query_ms), y + 24, 5, blue[1], blue[0], 2)
                c.text(T(query_ms) + 12, y + 1, "leader: the only DB read", 17)
            else:
                c.line([(T(arrive), y + 12), (T(query_ms), y + 12)], EDGE, 2.5, dash=True)
                c.circle(T(query_ms), y + 12, 6, green[0])
        axis_y = 232 + n * 34 + 10
        c.line([(T(0), axis_y), (T(400), axis_y)], EDGE, 2)
        for ms in range(0, 401, 100):
            c.line([(T(ms), axis_y), (T(ms), axis_y + 8)], EDGE, 2)
            c.text_c(T(ms), axis_y + 22, f"{ms} ms", 16, color=QUIET)
        summary = (f"{n} database reads for one key" if side == 0
                   else f"1 database read; {n - 1} callers wait and share it")
        c.text(x0, axis_y + 44, summary, 19, bold=True, color=color)

    # 2. Hit ratio ---------------------------------------------------------------------
    hr = golden("caching", "hit_ratios.json")
    wl = hr["workload"]
    zone(c, 20, 640, 890, 1010, "2. LRU vs LFU hit ratio (hit_ratios.json)", "purple")
    c.text(40, 676, f"{wl['requests']:,} requests over {wl['keys']} keys, skewed (Zipf-like), seed {wl['seed']}",
           17, color=QUIET)
    caps = sorted(hr["capacities"], key=int)
    base_y, top_y = 950, 730
    c.line([(80, base_y), (870, base_y)], EDGE, 2)
    for gi, cap in enumerate(caps):
        gx = 130 + gi * 250
        for bi, pol in enumerate(["lru", "lfu"]):
            d = hr["capacities"][cap][pol]
            pct = 100 * d["hits"] / (d["hits"] + d["misses"])
            x = gx + bi * 80
            y = base_y - (base_y - top_y) * pct / 100
            kind = "blue" if pol == "lru" else "purple"
            c.rect(x, y, x + 64, base_y, 4, PAL[kind][1], PAL[kind][0], 2.5)
            c.text_c(x + 32, y - 14, f"{pct:.1f}%", 16, bold=True)
            c.text_c(x + 32, base_y - 16, pol.upper(), 15, color=QUIET)
        c.text_c(gx + 72, base_y + 22, f"capacity {cap}", 16, color=QUIET)

    # 3. Write policy costs ---------------------------------------------------------------
    wp = golden("caching", "write_policy_costs.json")
    costs, w = wp["costs"], wp["workload"]
    zone(c, 910, 640, 1780, 1010, "3. Database load per write policy (write_policy_costs.json)", "teal")
    c.text(930, 676, f"{w['operations']:,} operations, ~{round(w['write_share'] * 100)}% writes, "
                     f"{w['keys']} keys, cache capacity {w['cache_capacity']}", 17, color=QUIET)
    maxv = max(max(v["reads"], v["writes"]) for k, v in costs.items() if isinstance(v, dict))
    names = [("cache_aside", "Cache-aside"), ("write_through", "Write-through"), ("write_back", "Write-back")]
    for i, (key, label) in enumerate(names):
        y = 720 + i * 90
        c.text(930, y + 18, label, 18, bold=True)
        for j, metric in enumerate(["reads", "writes"]):
            v = costs[key][metric]
            L = 420 * v / maxv
            kind = "gray" if metric == "reads" else "teal"
            c.rect(1100, y + j * 34, 1100 + L, y + j * 34 + 26, 4, PAL[kind][1], PAL[kind][0], 2)
            c.text(1110 + L, y + j * 34 + 2, f"{v} DB {metric}", 16, color=QUIET)
    c.text(930, 982, "Write-back coalesces repeated writes to the same key before flushing.", 16, color=QUIET)
    legend(c, [("red", "duplicate DB read"), ("blue", "leader's DB read / LRU"), ("dot-green", "shared result"),
               ("purple", "LFU"), ("teal", "DB writes"), ("gray", "DB reads"), ("dash", "waiting")])
    return c


# ---------------------------------------------------------------------------
# sharding
# ---------------------------------------------------------------------------
def sharding_architecture() -> Canvas:
    c = Canvas(968, "Sharding: route every key to the shard that owns it",
               "sharding/ (Python). One router interface, four strategies; the rebalancer moves keys online while "
               "reads and writes continue.")
    purple = PAL["purple"][0]
    cl = box(c, 30, 220, 210, 320, "Client", ["PUT / GET"], "gray")
    qr = box(c, 290, 200, 600, 340, "Query router", ["http_api.py", "PUT/GET /kv/<key>"], "blue")
    st = box(c, 690, 200, 1050, 340, "ShardedKeyValueStore", ["store.py"], "blue")
    rt = box(c, 690, 430, 1050, 540, "ShardRouter", ["shard_for(key) -> shard name"], "amber")
    rb = box(c, 290, 430, 600, 540, "Rebalancer", ["rebalancing.py: batched", "moves, dual reads, then switch"], "purple",
             line_size=17)
    zone(c, 290, 630, 1710, 850, "Strategies (router.py protocol)", "amber")
    strategies = [("Range", "range_sharding.py", "ordered range scans"),
                  ("Hash mod N", "modulo.py", "~N/(N+1) keys move"),
                  ("Consistent hash", "consistent_hash.py", "~1/(N+1) keys move"),
                  ("Directory", "directory.py", "lookup table")]
    for i, (t, f, note) in enumerate(strategies):
        x = 310 + i * 351
        box(c, x, 675, x + 327, 825, t, [f, note], "gray")
    shards = [("shard A", "db-a", "green"), ("shard B", "db-b", "green"), ("shard C", "db-c", "green"),
              ("shard D (new)", "receiving keys", "amber")]
    sb = [box(c, 1220, 185 + i * 100, 1510, 265 + i * 100, t, [s], k) for i, (t, s, k) in enumerate(shards)]

    c.arrow([(cl.x1, 270), (qr.x0, 270)])
    c.arrow([(qr.x1, 270), (st.x0, 270)])
    c.text_c(645, 250, "put / get", 17, color=QUIET)
    c.arrow([(870, st.y1), (870, rt.y0)], "shard_for(key)")
    c.arrow([(870, 630), (870, rt.y1)], "implements", dash=True)
    for i, (b, y, x) in enumerate(zip(sb, (225, 255, 285, 315), (0, 1170, 1135, 1100))):
        c.arrow([(st.x1, y), (b.x0, y)] if i == 0 else [(st.x1, y), (x, y), (x, b.cy), (b.x0, b.cy)],
                dash=(i == 3), color=PAL["amber"][0] if i == 3 else EDGE)
    c.arrow([(rb.x1, 485), (645, 485), (645, 315), (st.x0, 315)], "move_key", at=(645, 400), color=purple)
    c.arrow([(sb[0].x1, sb[0].cy), (1570, sb[0].cy), (1570, sb[3].cy), (sb[3].x1, sb[3].cy)], color=purple, dash=True)
    for b in sb[1:3]:
        c.line([(b.x1, b.cy), (1570, b.cy)], purple, dash=True)
    for i, t in enumerate(["move_key:", "old shard ->", "new shard,", "a fresh write", "always wins"]):
        c.text(1590, 310 + i * 26, t, 17, color=QUIET)
    legend(c, [("blue", "request path"), ("amber", "routing / shard being added"), ("green", "shard"),
               ("purple", "online migration"), ("gray", "client, strategy"), ("arrow", "call"), ("dash", "implements"),
               ("dash-amber", "calls to the new shard"), ("arrow-purple", "drives the migration"),
               ("dash-purple", "keys that move")])
    return c


def sharding_algorithms() -> Canvas:
    c = Canvas(980, "Sharding: consistent hashing and how many keys move",
               "Left: ring positions from the BLAKE2b stable_hash in hashing.py. "
               "Right: sharding/tests/regression/golden/key_movement.json.")
    colors = {"db-a": "blue", "db-b": "green", "db-c": "purple", "db-d": "amber"}
    zone(c, 20, 140, 880, 900, "1. Adding db-d to a ring of db-a, db-b, db-c", "purple")
    vn = 8
    c.text(40, 176, f"{vn} virtual nodes per shard drawn (the code defaults to 100)", 17, color=QUIET)
    cx, cy, r = 450, 480, 230

    def ring_of(vnodes):
        return sorted((stable_hash(f"{n}#{i}") / 2**64, n) for n in colors for i in range(vnodes))

    def share_of_d(points):
        # Keys in (previous point, point] belong to point's shard; every such arc of db-d moves to db-d.
        return sum((f - points[i - 1][0]) % 1.0 for i, (f, n) in enumerate(points) if n == "db-d")

    pts = ring_of(vn)
    c.circle(cx, cy, r, None, (203, 208, 216), 5)
    for i, (f, n) in enumerate(pts):
        if n == "db-d":
            f0 = pts[i - 1][0]
            c.line(arc(cx, cy, r, f0 - 1 if f0 > f else f0, f), PAL["amber"][0], 12)
    for f, n in pts:
        c.circle(*ring_point(cx, cy, r, f), 8, PAL[colors[n]][0], WHITE, 1.5)
    lx = 120
    for n in colors:
        c.circle(lx, 222, 10, PAL[colors[n]][0])
        lx = c.text(lx + 18, 210, n + (" (new)" if n == "db-d" else ""), 17, color=QUIET)[2] + 40
    c.text_c(cx, cy - 14, "64-bit hash ring", 17, color=QUIET)
    c.text_c(cx, cy + 12, "key -> next point clockwise", 17, color=QUIET)
    y = 770
    for line in wrap(f"Only keys on the orange arcs move, all of them to db-d; nothing moves between the old "
                     f"shards. With {vn} vnodes db-d takes {share_of_d(pts) * 100:.1f}% of the ring (ideal 25%); "
                     f"with 3 vnodes it would take {share_of_d(ring_of(3)) * 100:.1f}%. More vnodes even this out.",
                     18, 800):
        c.text(40, y, line, 18, color=QUIET)
        y += 27

    km = golden("sharding", "key_movement.json")
    zone(c, 900, 140, 1780, 900, "2. Share of 10,000 keys that move when one shard is added", "blue")
    groups = []
    for row in km:
        key = (row["nodes_before"], row["nodes_after"])
        if key not in [g[0] for g in groups]:
            groups.append((key, {}))
        dict(groups)[key][row["strategy"]] = row
    series = [("hash mod N", "red"), ("ring, 100 vnodes", "blue")]
    base_y, top_y = 740, 260
    c.line([(960, base_y), (1760, base_y)], EDGE, 2)
    for k in range(0, 101, 25):
        y = base_y - (base_y - top_y) * k / 100
        c.line([(960, y), (1760, y)], (229, 231, 235), 1.5)
        c.text(950, y - 10, f"{k}%", 16, color=QUIET, anchor="r")
    for gi, ((before, after), rows) in enumerate(groups):
        gx = 1010 + gi * 255
        ideal = next(iter(rows.values()))["ideal_percent"]
        for si, (name, kind) in enumerate(series):
            pct = rows[name]["percent_moved"]
            x = gx + si * 72
            y = base_y - (base_y - top_y) * pct / 100
            c.rect(x, y, x + 60, base_y, 4, PAL[kind][1], PAL[kind][0], 2.5)
            c.text_c(x + 30, y - 14, f"{pct:.1f}%", 16, bold=True)
        x = gx + 2 * 72
        y = base_y - (base_y - top_y) * ideal / 100
        c.rect(x, y, x + 60, base_y, 4, (249, 250, 251), EDGE, 2)
        c.text_c(x + 30, y - 14, f"{ideal:.1f}%", 16, color=QUIET)
        c.text_c(gx + 102, base_y + 22, f"{before} -> {after} shards", 17, bold=True)
    y = 800
    ring10 = [rows["ring, 10 vnodes"] for _, rows in groups]
    for line in wrap("Hash mod N moves about N/(N+1) of all keys; the ring with 100 vnodes stays near the ideal "
                     "1/(N+1). With 10 vnodes the ring moved "
                     + ", ".join(f"{r['percent_moved']:.1f}%" for r in ring10)
                     + f" but left a shard up to {max(r['imbalance'] for r in ring10):.2f}x its fair size.", 17, 840):
        c.text(920, y, line, 17, color=QUIET)
        y += 25
    legend(c, [("red", "hash mod N"), ("blue", "ring, 100 vnodes / db-a"), ("gray", "ideal 1/(N+1)"),
               ("green", "db-b"), ("purple", "db-c"), ("amber", "db-d (new) and the arcs it takes")])
    return c


# ---------------------------------------------------------------------------
# event-sourcing-cqrs
# ---------------------------------------------------------------------------
def es_architecture() -> Canvas:
    c = Canvas(960, "Event sourcing + CQRS: write side and read side",
               "event-sourcing-cqrs/ (Java 21). Commands become events in an append-only store; a projection "
               "turns those events into the read model.")
    cl = box(c, 20, 420, 170, 540, "Client", ["HTTP"], "gray")
    zone(c, 270, 150, 1330, 570, "Write side: commands", "blue")
    aw = box(c, 310, 200, 590, 320, "BankHttpServer", ["POST /accounts/..."], "blue")
    ch = box(c, 640, 200, 960, 320, "CommandHandler", ["decide; retry on conflict"], "blue")
    ag = box(c, 1010, 200, 1300, 320, "BankAccount", ["aggregate", "decide / apply"], "amber")
    sn = box(c, 310, 420, 590, 530, "SnapshotStore", ["every N events"], "gray")
    rp = box(c, 640, 420, 960, 530, "AccountRepository", ["snapshot + newer events"], "blue")
    es = box(c, 1010, 410, 1300, 540, "InMemoryEventStore", ["append-only log", "expected-version check"], "green",
             title_size=20)
    zone(c, 270, 650, 1330, 870, "Read side: queries", "teal")
    ar = box(c, 310, 705, 590, 825, "BankHttpServer", ["GET /accounts/<id>"], "teal")
    rm = box(c, 640, 705, 960, 825, "Read model", ["balance, owner,", "transaction count"], "teal")
    pj = box(c, 1010, 705, 1300, 825, "Projection", ["AccountSummaryProjection", "idempotent by position"], "teal",
             line_size=17)
    zone(c, 1400, 150, 1780, 870, "Stream acc-1", "green")
    events = [("v1  AccountOpened", "owner Ada"), ("v2  MoneyDeposited", "amountCents 10000"),
              ("v3  MoneyWithdrawn", "amountCents 2500"), ("v4  MoneyDeposited", "amountCents 500"),
              ("v5  MoneyWithdrawn", "amountCents 1000")]
    for i, (t, s) in enumerate(events):
        box(c, 1430, 200 + i * 102, 1750, 282 + i * 102, t, [s], "green", title_size=19, line_size=17)
    c.text_c(1590, 735, "appended, never updated", 17, color=QUIET)
    c.text_c(1590, 762, "balance = fold(events)", 17, color=QUIET)
    c.text_c(1590, 789, "= 7000 cents", 17, color=QUIET)

    c.arrow([(cl.x1, 450), (212, 450), (212, 260), (aw.x0, 260)], "command", at=(212, 360))
    c.arrow([(cl.x1, 510), (212, 510), (212, 765), (ar.x0, 765)], "query", at=(212, 640))
    c.arrow([(aw.x1, 260), (ch.x0, 260)])
    c.arrow([(ch.x1, 260), (ag.x0, 260)], both=True)
    c.arrow([(800, ch.y1), (800, rp.y0)], "load / save", at=(800, 370))
    c.arrow([(rp.x0, 475), (sn.x1, 475)], both=True)
    c.arrow([(rp.x1, 475), (es.x0, 475)])
    c.arrow([(1155, es.y1), (1155, pj.y0)], "subscribe, in order", at=(1155, 610))
    c.arrow([(pj.x0, 765), (rm.x1, 765)])
    c.arrow([(ar.x1, 765), (rm.x0, 765)])
    c.arrow([(es.x1, 475), (1400, 475)], dash=True)
    legend(c, [("blue", "write side"), ("teal", "read side"), ("amber", "aggregate (consistency unit)"),
               ("green", "event log"), ("gray", "client, snapshot cache"), ("arrow", "call"), ("dash", "stored as")])
    return c


def es_algorithms() -> Canvas:
    c = Canvas(1030, "Event sourcing: replay, snapshots and optimistic concurrency",
               "Illustrative stream for one account with a snapshot every 4 events (the code takes N as a "
               "parameter). Balance = fold over the events.")
    zone(c, 20, 140, 1780, 560, "1. Loading an aggregate = latest snapshot + the events after it", "blue")
    stream = [("Opened", 0), ("Deposited", 10000), ("Withdrawn", -2500), ("Deposited", 500), ("Withdrawn", -1000),
              ("Deposited", 3000), ("Withdrawn", -200), ("Deposited", 700), ("Withdrawn", -1500)]
    balance, balances = 0, []
    for _, amt in stream:
        balance += amt
        balances.append(balance)
    N = 4
    w, gap, x0 = 170, 18, 52
    for i, (name, amt) in enumerate(stream):
        v = i + 1
        x = x0 + i * (w + gap)
        kind = "green" if v > (len(stream) // N) * N else "gray"
        b = box(c, x, 250, x + w, 350, f"v{v}", [name, "owner Ada" if amt == 0 else f"{amt:+d}"], kind,
                title_size=20, line_size=17)
        c.text_c(b.cx, 372, f"= {balances[i]}", 18, bold=True)
        if v % N == 0:
            c.rect(x + 10, 192, x + w - 10, 232, 8, PAL["purple"][1], PAL["purple"][0], 2)
            c.text_c(b.cx, 212, f"snapshot v{v}", 16, bold=True)
            c.arrow([(b.cx, 232), (b.cx, 250)], color=PAL["purple"][0], sw=2)
    last_snap = (len(stream) // N) * N
    tail = (f"v{last_snap + 1}" if last_snap + 1 == len(stream) else f"v{last_snap + 1}..v{len(stream)}")
    c.text(52, 410, f"load(acc-1) reads snapshot v{last_snap} (balance {balances[last_snap - 1]}) and replays only "
                    f"{tail} -> balance {balances[-1]}. Without snapshots it replays all {len(stream)} events.", 18)
    sc = golden("event-sourcing-cqrs", "snapshot_costs.json")
    parts = []
    for k in sorted(sc, key=lambda s: int(s.split("_")[1])):
        every = int(k.split("_")[1])
        parts.append(("no snapshots" if every == 0 else f"every {every}") + f": {sc[k]['replayedOnLoad']}")
    total = next(iter(sc.values()))["events"]
    c.text(52, 446, f"Golden data (snapshot_costs.json), {total} events, events replayed on load by snapshot "
                    f"interval:", 18, color=QUIET)
    c.text(52, 474, ";  ".join(parts), 18, color=QUIET, mono=True)
    c.text(52, 514, "A snapshot is a cache: it can always be deleted and rebuilt from the events.", 18, color=QUIET)

    zone(c, 20, 590, 1780, 950, "2. Optimistic concurrency: two commands both loaded version 5", "amber")
    lanes = {"A": 330, "ES": 900, "B": 1470}
    for key, title, kind in [("A", "Command A", "blue"), ("ES", "Event store", "green"), ("B", "Command B", "purple")]:
        x = lanes[key]
        box(c, x - 130, 632, x + 130, 680, title, [], kind, title_size=20)
        c.line([(x, 680), (x, 930)], (203, 208, 216), 2, dash=True)
    msgs = [("A", "ES", "append(expected 5, Withdrawn 80)", EDGE),
            ("ES", "A", "ok, now version 6", PAL["green"][0]),
            ("B", "ES", "append(expected 5, Withdrawn 50)", EDGE),
            ("ES", "B", "ConcurrencyException: actual 6", PAL["red"][0])]
    for i, (a, b, label, color) in enumerate(msgs):
        y = 735 + i * 46
        c.arrow([(lanes[a], y), (lanes[b], y)], label, at=((lanes[a] + lanes[b]) / 2, y - 16), color=color,
                label_color=color if color != EDGE else INK, label_size=17)
    c.text_c(lanes["B"], 905, "reload v6, decide again (or reject)", 17, color=QUIET, bg=WHITE)
    c.text_c(lanes["A"], 905, "nothing is locked while deciding", 17, color=QUIET, bg=WHITE)
    legend(c, [("purple", "snapshot"), ("green", "replayed on load"), ("gray", "covered by the snapshot"),
               ("blue", "command A"), ("red", "conflict"), ("arrow", "message")])
    return c


DIAGRAMS = {
    "load-balancing": {"architecture": lb_architecture, "algorithms": lb_algorithms},
    "rate-limiting": {"architecture": rl_architecture, "algorithms": rl_algorithms},
    "url-shortener": {"architecture": url_architecture, "algorithms": url_algorithms},
    "caching": {"architecture": caching_architecture, "algorithms": caching_algorithms},
    "sharding": {"architecture": sharding_architecture, "algorithms": sharding_algorithms},
    "event-sourcing-cqrs": {"architecture": es_architecture, "algorithms": es_algorithms},
}


def load_plugins() -> None:
    """Add the diagrams of every ``tools/diagrams/<pattern>.py`` module to ``DIAGRAMS``.

    Each case study added after the first six keeps its two diagrams in its own
    module, so lessons can be added without editing this file. A module imports
    the drawing helpers from here (``from render_diagrams import Canvas, box, ...``)
    and defines ``PATTERN`` (the folder under ``system-design/``, which may be
    nested such as ``patterns/saga``) and ``DIAGRAMS`` (a dict from image name
    to builder, usually ``architecture`` and ``algorithms``).
    """
    import importlib.util

    # Plugins import this file by name; when it runs as a script it is __main__,
    # so register it under its own name first to share one copy of the helpers.
    sys.modules.setdefault("render_diagrams", sys.modules[__name__])
    for path in sorted((Path(__file__).resolve().parent / "diagrams").glob("*.py")):
        if path.name.startswith("_"):
            continue
        spec = importlib.util.spec_from_file_location(f"diagrams.{path.stem}", path)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        # A pattern may get extra diagrams from a second module (for example
        # ``caching_scaling.py`` adds ``docs/scaling.png`` to ``caching``), but
        # two modules may never define the same image.
        existing = DIAGRAMS.setdefault(module.PATTERN, {})
        clash = sorted(set(existing) & set(module.DIAGRAMS))
        if clash:
            raise SystemExit(f"{path.name}: pattern {module.PATTERN!r} already has diagrams {clash}")
        existing.update(module.DIAGRAMS)


def main(argv=None) -> int:
    load_plugins()
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--check", action="store_true", help="validate layouts without writing files")
    ap.add_argument("--only", help="render only this pattern folder")
    args = ap.parse_args(argv)
    problems: list[str] = []
    for pattern, diagrams in DIAGRAMS.items():
        if args.only and pattern != args.only:
            continue
        for name, build in diagrams.items():
            canvas = build()
            found = canvas.validate(f"{pattern}/{name}")
            problems += found
            if args.check:
                continue
            out = ROOT / pattern / "docs"
            out.mkdir(parents=True, exist_ok=True)
            title = canvas.ops[1][3] if canvas.ops[1][0] == "text" else name
            render_svg(canvas, out / f"{name}.svg", title)
            render_png(canvas, out / f"{name}.png")
            print(f"wrote {pattern}/docs/{name}.svg and .png ({canvas.w}x{canvas.h})")
    for p in problems:
        print("LAYOUT:", p, file=sys.stderr)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())

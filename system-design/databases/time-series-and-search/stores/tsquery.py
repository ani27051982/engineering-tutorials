"""A small PromQL subset: selectors, range functions, aggregation, over raw samples or rollups.

Supported (enough for the lesson's questions, not the whole language)::

    http_requests_total{service="api",status=~"5.."}            instant selector (5 min lookback)
    rate(http_requests_total{service="api"}[5m])                per-second rate of a counter
    increase(m[1h])  avg_over_time(m[5m])  max_over_time(m[5m])  min_over_time  sum_over_time  count_over_time
    quantile_over_time(0.99, request_seconds{service="api"}[5m])  percentile over a range of raw samples
    sum by (service) (rate(http_requests_total[5m]))            aggregation: sum avg max min count
    quantile(0.95, rate(http_requests_total[5m]))               percentile across series

``rate`` handles counter resets (a value that goes down is a restart, so the
new value counts in full) and is the slope between the first and last sample
in the window; ``increase`` is that rate times the window. (Prometheus also
extrapolates towards the window edges; this lesson leaves that out.)

Range queries (``start``, ``end``, ``step``) select each series once over the
whole range and then evaluate every step on the cached samples, so a query
decodes every chunk at most once.

Over a rollup tier (:mod:`stores.rollup`) the same functions read the rollup
rows: ``rate`` and ``increase`` use the reset-adjusted ``counter`` column,
``avg_over_time`` is ``sum / count``, ``max`` and ``min`` read their columns.
``quantile_over_time`` is refused there, because percentiles do not roll up.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import math
import re
from dataclasses import dataclass

from stores.linregex import PatternError
from stores.tsdb import Labels, Matcher, QueryCost

LOOKBACK_MS = 5 * 60_000
#: Aggregations may be nested this deep (the parser and the evaluator are recursive).
MAX_NESTING = 20
#: Matchers in one selector: each may have to read every value of its label.
MAX_MATCHERS = 30
_ESCAPES = {"n": "\n", "t": "\t", '"': '"', "\\": "\\"}

_TOKEN = re.compile(r"\s*(?:(?P<num>\d+(?:\.\d+)?)(?P<unit>ms|s|m|h|d)?|(?P<name>[a-zA-Z_:][a-zA-Z0-9_:]*)|"
                    r"(?P<str>\"(?:[^\"\\]|\\.)*\")|(?P<op>=~|!~|!=|=|[{}()\[\],]))")
_UNITS = {"ms": 1, "s": 1_000, "m": 60_000, "h": 3_600_000, "d": 86_400_000}
RANGE_FUNCS = ("rate", "increase", "avg_over_time", "max_over_time", "min_over_time", "sum_over_time",
               "count_over_time", "quantile_over_time")
AGGREGATIONS = ("sum", "avg", "max", "min", "count", "quantile")


class QueryError(Exception):
    """The query cannot be parsed or answered (for example a percentile over rollups)."""


@dataclass(frozen=True)
class Selector:
    matchers: tuple[Matcher, ...]
    range_ms: int = 0


@dataclass(frozen=True)
class Call:
    func: str
    arg: Selector
    param: float | None = None


@dataclass(frozen=True)
class Agg:
    op: str
    by: tuple[str, ...]
    expr: object
    param: float | None = None


def _tokens(q: str) -> list[tuple[str, str]]:
    out, pos = [], 0
    q = q.strip()
    while pos < len(q):
        m = _TOKEN.match(q, pos)
        if not m or m.end() == pos:
            raise QueryError(f"cannot parse near {q[pos:pos + 20]!r}")
        pos = m.end()
        if m.group("num") is not None:
            out.append(("dur" if m.group("unit") else "num", m.group(0).strip()))
        elif m.group("name"):
            out.append(("name", m.group("name")))
        elif m.group("str"):
            # Only the usual escapes; anything else, such as \. in a regex, stays as written.
            out.append(("str", re.sub(r"\\(.)", lambda e: _ESCAPES.get(e.group(1), e.group(0)), m.group("str")[1:-1],
                                      flags=re.S)))
        else:
            out.append(("op", m.group("op")))
    return out


class _Parser:
    def __init__(self, q: str) -> None:
        self.toks = _tokens(q)
        self.i = 0
        self.depth = 0

    def peek(self, k: int = 0):
        j = self.i + k
        return self.toks[j] if j < len(self.toks) else ("eof", "")

    def take(self, kind: str | None = None, value: str | None = None):
        t = self.peek()
        if (kind and t[0] != kind) or (value and t[1] != value):
            raise QueryError(f"expected {value or kind}, got {t[1] or 'end of query'!r}")
        self.i += 1
        return t

    def parse(self):
        e = self.expr()
        if self.peek()[0] != "eof":
            raise QueryError(f"unexpected {self.peek()[1]!r}")
        return e

    def expr(self):
        self.depth += 1
        if self.depth > MAX_NESTING:
            raise QueryError(f"more than {MAX_NESTING} nested expressions")
        kind, value = self.peek()
        if kind == "name" and value in AGGREGATIONS and (self.peek(1)[1] in ("(", "by")):
            self.take()
            by: tuple[str, ...] = ()
            if self.peek()[1] == "by":
                self.take()
                self.take("op", "(")
                names = []
                while self.peek()[1] != ")":
                    names.append(self.take("name")[1])
                    if self.peek()[1] == ",":
                        self.take()
                self.take("op", ")")
                by = tuple(names)
            self.take("op", "(")
            param = None
            if value == "quantile":
                param = self._quantile()
            inner = self.expr()
            self.take("op", ")")
            return Agg(value, by, inner, param)
        if kind == "name" and value in RANGE_FUNCS and self.peek(1)[1] == "(":
            self.take()
            self.take("op", "(")
            param = None
            if value == "quantile_over_time":
                param = self._quantile()
            sel = self.selector()
            if not sel.range_ms:
                raise QueryError(f"{value} needs a range selector such as m[5m]")
            self.take("op", ")")
            return Call(value, sel, param)
        sel = self.selector()
        if sel.range_ms:
            raise QueryError("a range selector must be inside a function such as rate()")
        return sel

    def _quantile(self) -> float:
        param = float(self.take("num")[1])
        if not 0 <= param <= 1:
            raise QueryError("quantile must be between 0 and 1")
        self.take("op", ",")
        return param

    def selector(self) -> Selector:
        matchers = []
        if self.peek()[0] == "name":
            matchers.append(Matcher("__name__", "=", self.take()[1]))
        if self.peek()[1] == "{":
            self.take()
            while self.peek()[1] != "}":
                if len(matchers) >= MAX_MATCHERS:
                    raise QueryError(f"more than {MAX_MATCHERS} label matchers")
                name = self.take("name")[1]
                op = self.take("op")[1]
                if op not in ("=", "!=", "=~", "!~"):
                    raise QueryError(f"bad matcher operator {op!r}")
                try:
                    matchers.append(Matcher(name, op, self.take("str")[1]))
                except PatternError as e:
                    raise QueryError(f"bad regex: {e}") from None
                if self.peek()[1] == ",":
                    self.take()
            self.take("op", "}")
        if not matchers:
            raise QueryError("empty selector")
        if not any(m.op in ("=", "=~") and not m.matches("") for m in matchers):
            raise QueryError("a selector needs at least one matcher that does not match the empty string")
        rng = 0
        if self.peek()[1] == "[":
            self.take()
            tok = self.take("dur")[1]
            m = re.fullmatch(r"(\d+)(ms|s|m|h|d)", tok)
            rng = int(m.group(1)) * _UNITS[m.group(2)]
            self.take("op", "]")
        return Selector(tuple(matchers), rng)


def parse(q: str):
    """Parse a query string into an expression tree."""
    return _Parser(q).parse()


def _selectors(e) -> list[Selector]:
    if isinstance(e, Selector):
        return [e]
    if isinstance(e, Call):
        return [e.arg]
    return _selectors(e.expr)


def max_resolution(q: str) -> int:
    """The coarsest rollup (ms per row) that still puts enough rows into every window of the query.

    ``rate`` and ``increase`` need two points in their range, the other functions one, and a plain
    selector one inside the 5 minute lookback. A percentile needs the samples themselves (0).
    """
    def of(e) -> int:
        if isinstance(e, Selector):
            return LOOKBACK_MS
        if isinstance(e, Call):
            if e.func == "quantile_over_time":
                return 0
            return e.arg.range_ms // 2 if e.func in ("rate", "increase") else e.arg.range_ms
        return of(e.expr)

    return of(parse(q))


def quantile(q: float, values: list[float]) -> float:
    """Linear-interpolated quantile, as PromQL's ``quantile`` and ``quantile_over_time``."""
    if not values:
        return math.nan
    xs = sorted(values)
    rank = q * (len(xs) - 1)
    lo = int(math.floor(rank))
    hi = min(lo + 1, len(xs) - 1)
    return xs[lo] + (xs[hi] - xs[lo]) * (rank - lo)


def _counter_increase(vals: list[float]) -> float:
    inc = 0.0
    for a, b in zip(vals, vals[1:]):
        inc += b if b < a else b - a
    return inc


class Engine:
    """Evaluates parsed queries against a source.

    ``source(matchers, start, end)`` returns ``(list[(labels, points)], QueryCost)``.
    With ``tier=0`` points are raw ``(t, value)`` samples; with a rollup
    resolution (ms) they are ``(window_start, row)`` with row =
    ``[count, sum, min, max, last, counter]``.
    """

    def __init__(self, source, tier: int = 0) -> None:
        self.source = source
        self.tier = tier

    def _point_time(self, t: int) -> int:
        return t + self.tier - 1 if self.tier else t

    def _window(self, pts, ts, lo: int, hi: int):
        """Points with lo < time <= hi (``ts`` are the points' times, sorted)."""
        return pts[bisect.bisect_right(ts, lo):bisect.bisect_right(ts, hi)]

    def _call(self, c: Call, pts, ts, at: int) -> float | None:
        win = self._window(pts, ts, at - c.arg.range_ms, at)
        if not win:
            return None
        f = c.func
        if self.tier:
            rows = [r for _, r in win]
            times = [self._point_time(t) for t, _ in win]
            if f in ("rate", "increase"):
                if len(rows) < 2 or times[-1] == times[0]:
                    return None
                rate = (rows[-1][5] - rows[0][5]) / ((times[-1] - times[0]) / 1000)
                return rate if f == "rate" else rate * c.arg.range_ms / 1000
            if f == "avg_over_time":
                return sum(r[1] for r in rows) / sum(r[0] for r in rows)
            if f == "max_over_time":
                return max(r[3] for r in rows)
            if f == "min_over_time":
                return min(r[2] for r in rows)
            if f == "sum_over_time":
                return sum(r[1] for r in rows)
            if f == "count_over_time":
                return float(sum(r[0] for r in rows))
            raise QueryError(f"{f} cannot be answered from {self.tier // 60_000}m rollups: percentiles do not "
                             "roll up (query raw data or keep a histogram)")
        vals = [v for _, v in win]
        if f in ("rate", "increase"):
            if len(win) < 2:
                return None
            rate = _counter_increase(vals) / ((win[-1][0] - win[0][0]) / 1000)
            return rate if f == "rate" else rate * c.arg.range_ms / 1000
        if f == "avg_over_time":
            return sum(vals) / len(vals)
        if f == "max_over_time":
            return max(vals)
        if f == "min_over_time":
            return min(vals)
        if f == "sum_over_time":
            return sum(vals)
        if f == "count_over_time":
            return float(len(vals))
        return quantile(c.param, vals)

    def _eval(self, e, data, at: int) -> list[tuple[Labels, float]]:
        if isinstance(e, Selector):
            out = []
            for labels, pts, ts in data[e]:
                win = self._window(pts, ts, at - LOOKBACK_MS, at)
                if win:
                    last = win[-1][1]
                    out.append((labels, last[4] if self.tier else last))
            return out
        if isinstance(e, Call):
            out, seen = [], set()
            for labels, pts, ts in data[e.arg]:
                v = self._call(e, pts, ts, at)
                if v is not None:
                    rest = tuple(p for p in labels if p[0] != "__name__")
                    if rest in seen:  # two metrics with the same other labels: refuse, as Prometheus does
                        raise QueryError(f"{e.func} drops the metric name, and then two series have the same labels "
                                         f"{dict(rest)}: select one metric")
                    seen.add(rest)
                    out.append((rest, v))
            return out
        inner = self._eval(e.expr, data, at)
        groups: dict[Labels, list[float]] = {}
        for labels, v in inner:
            key = tuple(p for p in labels if p[0] in e.by)
            groups.setdefault(key, []).append(v)
        out = []
        for key in sorted(groups):
            vs = groups[key]
            if e.op == "sum":
                r = sum(vs)
            elif e.op == "avg":
                r = sum(vs) / len(vs)
            elif e.op == "max":
                r = max(vs)
            elif e.op == "min":
                r = min(vs)
            elif e.op == "count":
                r = float(len(vs))
            else:
                r = quantile(e.param, vs)
            out.append((key, r))
        return out

    def _load(self, e, start: int, end: int) -> tuple[dict, QueryCost]:
        data, cost = {}, QueryCost()
        for sel in _selectors(e):
            lo = start - (sel.range_ms or LOOKBACK_MS)
            series, c = self.source(list(sel.matchers), lo - self.tier, end)
            cost.add(c)
            data[sel] = [(labels, pts, [self._point_time(t) for t, _ in pts]) for labels, pts in series]
        return data, cost

    def instant(self, q: str, at: int) -> tuple[list[tuple[Labels, float]], QueryCost]:
        """Evaluate at one time."""
        e = parse(q)
        data, cost = self._load(e, at, at)
        return self._eval(e, data, at), cost

    def range(self, q: str, start: int, end: int, step: int) -> tuple[list[tuple[Labels, list]], QueryCost]:
        """Evaluate at every step; returns per series a list of ``(t, value)``."""
        if step <= 0 or end < start:
            raise QueryError("need step > 0 and end >= start")
        if (end - start) // step > 11_000:
            raise QueryError("too many steps (more than 11,000 points per series)")
        e = parse(q)
        data, cost = self._load(e, start, end)
        out: dict[Labels, list] = {}
        t = start
        while t <= end:
            for labels, v in self._eval(e, data, t):
                out.setdefault(labels, []).append((t, v))
            t += step
        return sorted(out.items()), cost


def format_labels(labels: Labels) -> dict[str, str]:
    """Labels as a JSON object."""
    return dict(labels)

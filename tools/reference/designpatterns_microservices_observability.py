"""Reference for the microservices observability lessons.

Patterns: ``distributedtracing``, ``logaggregation`` and ``correlationid``.
The behaviour is specified in ``designpatterns/contracts/microservices_observability.md``.
``tools/generate_fixtures.py`` calls :func:`extend`, which adds one fixture file
per pattern. The code here is deliberately plain so that it is easy to audit;
the lessons in each language are the teaching versions.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import re

ERROR = "error"

# ---------------------------------------------------------------------------
# distributedtracing
# ---------------------------------------------------------------------------
STATUSES = ("UNSET", "OK", "ERROR")
_HEX = re.compile(r"^[0-9a-f]+$")


def parse_traceparent(text):
    """Return (trace_id, span_id, sampled) or None."""
    if not isinstance(text, str) or len(text) != 55:
        return None
    parts = text.split("-")
    if [len(p) for p in parts] != [2, 32, 16, 2]:
        return None
    if not all(_HEX.match(p) for p in parts):
        return None
    version, trace_id, span_id, flags = parts
    if version != "00" or trace_id == "0" * 32 or span_id == "0" * 16:
        return None
    return trace_id, span_id, bool(int(flags, 16) & 1)


def format_traceparent(ctx):
    trace_id, span_id, sampled = ctx
    return f"00-{trace_id}-{span_id}-{'01' if sampled else '00'}"


class _World:
    """Clock, id counters, collector and live spans of one script."""

    def __init__(self):
        self.now = 0
        self.trace_n = 0
        self.span_n = 0
        self.collected = []
        self.spans = {}

    def start(self, handle, service, name, parent):
        if parent is None:
            self.trace_n += 1
            trace_id, parent_id, sampled = f"{self.trace_n:032x}", None, True
        else:
            trace_id, parent_id, sampled = parent
        self.span_n += 1
        span = {"trace_id": trace_id, "span_id": f"{self.span_n:016x}", "parent_id": parent_id, "name": name,
                "service": service, "start_ms": self.now, "end_ms": None, "status": "UNSET", "attrs": {},
                "sampled": sampled}
        self.spans[handle] = span
        return format_traceparent((trace_id, span["span_id"], sampled))

    def ctx(self, handle):
        s = self.spans[handle]
        return s["trace_id"], s["span_id"], s["sampled"]

    def run(self, op):
        kind, *args = op
        if kind == "advance":
            self.now += args[0]
            return None
        if kind == "start":
            h, service, name, parent = args
            return self.start(h, service, name, None if parent is None else self.ctx(parent))
        if kind == "start_via_header":
            h, service, name, parent = args
            header = format_traceparent(self.ctx(parent))
            return self.start(h, service, name, parse_traceparent(header))
        if kind == "start_from_header":
            h, service, name, header = args
            return self.start(h, service, name, None if header is None else parse_traceparent(header))
        span = self.spans.get(args[0]) if args else None
        if kind == "attr":
            if span["end_ms"] is not None:
                return ERROR
            span["attrs"][args[1]] = args[2]
            return None
        if kind == "status":
            if span["end_ms"] is not None or args[1] not in STATUSES:
                return ERROR
            span["status"] = args[1]
            return None
        if kind == "end":
            if span["end_ms"] is not None:
                return ERROR
            span["end_ms"] = self.now
            if span["sampled"]:
                self.collected.append(dict(span, attrs=dict(span["attrs"])))
            return None
        if kind == "collected":
            return [collected_line(s) for s in self.collected]
        if kind in ("tree", "critical_path"):
            trace = [s for s in self.collected if s["trace_id"] == span["trace_id"]]
            tree = build_trace(trace)
            return render(tree) if kind == "tree" else critical_path(tree)
        raise ValueError(kind)


def collected_line(s):
    line = f"{s['span_id']} {s['parent_id'] or '-'} {s['service']}:{s['name']} {s['start_ms']}..{s['end_ms']} {s['status']}"
    return line + "".join(f" {k}={v}" for k, v in sorted(s["attrs"].items()))


def build_trace(spans):
    """Return the ordered list of (span, children) roots; raises ValueError on bad input."""
    if not spans:
        raise ValueError("empty")
    if len({s["trace_id"] for s in spans}) != 1:
        raise ValueError("mixed traces")
    ids = [s["span_id"] for s in spans]
    if len(set(ids)) != len(ids):
        raise ValueError("duplicate span id")

    def order(lst):
        return sorted(lst, key=lambda s: (s["start_ms"], s["span_id"]))

    by_id = set(ids)
    roots = order([s for s in spans if s["parent_id"] is None or s["parent_id"] not in by_id])
    seen = set()

    def node(s):
        seen.add(s["span_id"])
        return (s, [node(c) for c in order([c for c in spans if c["parent_id"] == s["span_id"]])])

    tree = [node(r) for r in roots]
    if len(seen) != len(spans):
        raise ValueError("cycle")
    return tree


def render(tree):
    lines = []

    def walk(n, depth):
        s, children = n
        line = f"{'  ' * depth}{s['service']}:{s['name']} {s['end_ms'] - s['start_ms']}ms"
        lines.append(line + (" ERROR" if s["status"] == "ERROR" else ""))
        for c in children:
            walk(c, depth + 1)

    for root in tree:
        walk(root, 0)
    return lines


def critical_path(tree):
    path, n = [], tree[0]
    while True:
        s, children = n
        path.append(f"{s['service']}:{s['name']}")
        if not children:
            return path
        best = children[0]
        for c in children[1:]:
            if c[0]["end_ms"] > best[0]["end_ms"]:
                best = c
        n = best


def tracing_fixture():
    t1 = "4bf92f3577b34da6a3ce929d0e0e4736"
    s1 = "00f067aa0ba902b7"
    headers = [
        ("valid sampled header", f"00-{t1}-{s1}-01"),
        ("valid unsampled header", f"00-{t1}-{s1}-00"),
        ("other flag bits are dropped, sampled bit kept", f"00-{t1}-{s1}-03"),
        ("upper case hex is invalid", f"00-{t1.upper()}-{s1}-01"),
        ("all-zero trace id is invalid", f"00-{'0' * 32}-{s1}-01"),
        ("all-zero span id is invalid", f"00-{t1}-{'0' * 16}-01"),
        ("unknown version is invalid", f"01-{t1}-{s1}-01"),
        ("version ff is invalid", f"ff-{t1}-{s1}-01"),
        ("too short trace id", f"00-{t1[:31]}-{s1}-01"),
        ("extra part is invalid", f"00-{t1}-{s1}-01-extra"),
        ("surrounding whitespace is invalid", f" 00-{t1}-{s1}-01"),
        ("empty string", ""),
        ("garbage", "not-a-trace-header"),
    ]
    traceparent = []
    for name, header in headers:
        ctx = parse_traceparent(header)
        traceparent.append({"name": name, "header": header,
                            "expected": None if ctx is None else format_traceparent(ctx)})

    scripts = [
        ("single root span", [
            ["start", "root", "gateway", "GET /checkout", None], ["advance", 25], ["attr", "root", "http.method", "GET"],
            ["status", "root", "OK"], ["end", "root"], ["collected"], ["end", "root"],
            ["attr", "root", "late", "x"], ["status", "root", "ERROR"],
        ]),
        ("parent and child in one service", [
            ["start", "root", "gateway", "GET /checkout", None], ["advance", 5],
            ["start", "auth", "gateway", "authenticate", "root"], ["advance", 10], ["end", "auth"],
            ["status", "root", "BROKEN"], ["advance", 5], ["end", "root"], ["collected"], ["tree", "root"],
        ]),
        ("context propagates through the traceparent header", [
            ["start", "gw", "gateway", "GET /checkout", None], ["advance", 2],
            ["start_via_header", "ord", "orders", "POST /orders", "gw"], ["advance", 3],
            ["start_via_header", "pay", "payments", "POST /payments", "ord"], ["advance", 40],
            ["status", "pay", "ERROR"], ["end", "pay"], ["advance", 1], ["end", "ord"], ["advance", 1],
            ["end", "gw"], ["collected"], ["tree", "gw"], ["critical_path", "gw"],
        ]),
        ("invalid or missing header starts a new trace", [
            ["start_from_header", "a", "orders", "POST /orders", "00-" + "0" * 32 + "-" + s1 + "-01"],
            ["start_from_header", "b", "orders", "POST /orders", None],
            ["start_from_header", "c", "orders", "POST /orders", f"00-{t1}-{s1}-01"],
            ["advance", 7], ["end", "a"], ["end", "b"], ["end", "c"], ["collected"],
        ]),
        ("unsampled context propagates but is not collected", [
            ["start_from_header", "in", "orders", "POST /orders", f"00-{t1}-{s1}-00"],
            ["start_via_header", "out", "payments", "POST /payments", "in"], ["advance", 4],
            ["end", "out"], ["end", "in"], ["start", "other", "orders", "cleanup", None], ["advance", 1],
            ["end", "other"], ["collected"],
        ]),
        ("fan-out: critical path follows the last child to finish", [
            ["start", "gw", "gateway", "GET /checkout", None], ["advance", 1],
            ["start", "inv", "inventory", "reserve", "gw"], ["start", "price", "pricing", "quote", "gw"],
            ["advance", 10], ["end", "price"], ["advance", 20], ["start", "db", "inventory", "SELECT stock", "inv"],
            ["advance", 5], ["end", "db"], ["end", "inv"], ["advance", 2], ["end", "gw"],
            ["tree", "gw"], ["critical_path", "gw"],
        ]),
    ]
    script_cases = []
    for name, ops in scripts:
        world = _World()
        script_cases.append({"name": name, "ops": ops, "expected": [world.run(op) for op in ops]})

    def sp(span_id, parent_id, name, service, start, end, status="OK", trace_id=t1):
        return {"trace_id": trace_id, "span_id": span_id, "parent_id": parent_id, "name": name,
                "service": service, "start_ms": start, "end_ms": end, "status": status}

    a, b, c, d, e = (f"{i:016x}" for i in range(1, 6))
    trees = [
        ("checkout call chain", [
            sp(c, b, "POST /payments", "payments", 5, 45, "ERROR"), sp(a, None, "GET /checkout", "gateway", 0, 47),
            sp(b, a, "POST /orders", "orders", 2, 46)]),
        ("children ordered by start then span id; ties on end keep the earlier child", [
            sp(a, None, "GET /checkout", "gateway", 0, 50), sp(d, a, "quote", "pricing", 10, 30),
            sp(b, a, "reserve", "inventory", 10, 30), sp(c, a, "audit", "audit", 5, 12)]),
        ("orphan span becomes a second root", [
            sp(b, a, "POST /orders", "orders", 3, 9), sp(c, None, "GET /checkout", "gateway", 0, 20),
            sp(d, c, "authenticate", "gateway", 1, 4)]),
        ("duplicate span id is an error", [sp(a, None, "x", "s", 0, 1), sp(a, None, "y", "s", 0, 1)]),
        ("spans from two traces are an error", [sp(a, None, "x", "s", 0, 1), sp(b, None, "y", "s", 0, 1, trace_id="f" * 32)]),
        ("a parent cycle is an error", [sp(a, None, "root", "s", 0, 9), sp(b, c, "x", "s", 1, 2), sp(c, b, "y", "s", 1, 2)]),
        ("empty input is an error", []),
    ]
    tree_cases = []
    for name, spans in trees:
        try:
            tree = build_trace(spans)
            expected = {"tree": render(tree), "critical_path": critical_path(tree)}
        except ValueError:
            expected = ERROR
        tree_cases.append({"name": name, "spans": spans, "expected": expected})
    return {"traceparent": traceparent, "scripts": script_cases, "trees": tree_cases}


# ---------------------------------------------------------------------------
# logaggregation
# ---------------------------------------------------------------------------
LEVELS = ["DEBUG", "INFO", "WARN", "ERROR"]
_KEY = re.compile(r"^[A-Za-z_][A-Za-z0-9_.]*\Z")
_DIGITS = re.compile(r"^[0-9]{1,18}\Z")
_HEX4 = re.compile(r"[0-9A-Fa-f]{4}")
# Characters that end a line or steer a terminal (ESC) for some reader of the log.
_CONTROL = re.compile("[\x00-\x1f\x7f-\x9f\u2028\u2029]")


class _Int(str):
    """Marks an integer kept as its source text."""


def _no_constants(_name):
    raise ValueError("NaN/Infinity are not JSON")


def _no_floats(_text):
    raise ValueError("floats are not allowed")


def _record(service, values):
    if not {"ts", "level", "msg"} <= set(values):
        return None
    ts, level, msg = values["ts"], values["level"], values["msg"]
    if not isinstance(ts, str) or not _DIGITS.match(ts) or level.upper() not in LEVELS:
        return None
    fields = {k: v for k, v in values.items() if k not in ("ts", "level", "msg")}
    return {"ts": int(ts), "service": service, "level": level.upper(), "message": msg, "fields": fields}


def parse_json_line(service, line):
    try:
        obj = json.loads(line, parse_int=_Int, parse_float=_no_floats, parse_constant=_no_constants)
    except ValueError:
        return None
    if not isinstance(obj, dict):
        return None
    values = {}
    for key, value in obj.items():
        if isinstance(value, _Int):
            if len(value.lstrip("-")) > 18:
                return None
            values[key] = ("i", str(value))
        elif isinstance(value, bool):
            values[key] = ("b", "true" if value else "false")
        elif isinstance(value, str):
            values[key] = ("s", value)
        else:
            return None
    for key, kind in (("ts", "i"), ("level", "s"), ("msg", "s")):
        if key in values and values[key][0] != kind:
            return None
    return _record(service, {k: v for k, (_, v) in values.items()})


def parse_key_value_line(service, line):
    values, i, n = {}, 0, len(line)
    while i < n:
        if line[i] == " ":
            i += 1
            continue
        eq = line.find("=", i)
        space = line.find(" ", i)
        if eq == -1 or (space != -1 and space < eq):
            return None
        key = line[i:eq]
        if not _KEY.match(key):
            return None
        i = eq + 1
        if i < n and line[i] == '"':
            i += 1
            out = []
            while True:
                if i >= n:
                    return None
                ch = line[i]
                if ch == "\\":
                    code = _HEX4.match(line, i + 2) if line[i + 1:i + 2] == "u" else None
                    if code:
                        ch = chr(int(code.group(), 16))
                        if "\ud800" <= ch <= "\udfff":
                            return None  # half of a surrogate pair is not a character
                        out.append(ch)
                        i += 6
                        continue
                    if i + 1 >= n or line[i + 1] not in '"\\nr':
                        return None
                    out.append({"n": "\n", "r": "\r"}.get(line[i + 1], line[i + 1]))
                    i += 2
                elif ch == '"':
                    i += 1
                    break
                else:
                    out.append(ch)
                    i += 1
            if i < n and line[i] != " ":
                return None
            values[key] = "".join(out)
        else:
            end = line.find(" ", i)
            end = n if end == -1 else end
            value = line[i:end]
            if '"' in value:
                return None
            values[key] = value
            i = end
    return _record(service, values)


def parse_line(service, line):
    line = line.strip(" \t\r\n")
    if not line:
        return None
    return parse_json_line(service, line) if line.startswith("{") else parse_key_value_line(service, line)


def _u(ch):
    return f"\\u{ord(ch):04x}"


def _json_str(s):
    out = []
    for ch in s:
        if ch == '"':
            out.append('\\"')
        elif ch == "\\":
            out.append("\\\\")
        elif ch == "\n":
            out.append("\\n")
        elif ch == "\r":
            out.append("\\r")
        elif ch == "\t":
            out.append("\\t")
        elif _CONTROL.match(ch):
            out.append(_u(ch))
        else:
            out.append(ch)
    return '"' + "".join(out) + '"'


def _kv_value(s):
    if s and not any(c in s for c in ' "=\\') and not _CONTROL.search(s):
        return s
    escaped = s.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n").replace("\r", "\\r")
    return '"' + _CONTROL.sub(lambda m: "\t" if m.group() == "\t" else _u(m.group()), escaped) + '"'


def format_json_line(ts, level, message, fields):
    parts = [f'"ts":{ts}', f'"level":{_json_str(level)}', f'"msg":{_json_str(message)}']
    parts += [f"{_json_str(k)}:{_json_str(v)}" for k, v in sorted(fields.items())]
    return "{" + ",".join(parts) + "}"


def format_key_value_line(ts, level, message, fields):
    parts = [f"ts={ts}", f"level={_kv_value(level)}", f"msg={_kv_value(message)}"]
    parts += [f"{k}={_kv_value(v)}" for k, v in sorted(fields.items())]
    return " ".join(parts)


def run_queries(lines, queries):
    records, dropped = [], 0
    for service, line in lines:
        rec = parse_line(service, line)
        if rec is None:
            dropped += 1
        else:
            records.append(rec)
    ordered = sorted(records, key=lambda r: r["ts"])  # stable: arrival order breaks ties
    out = []
    for q in queries:
        if ("min_level" in q and q["min_level"] not in LEVELS) or (
                "from_ts" in q and "to_ts" in q and q["from_ts"] > q["to_ts"]):
            out.append({"query": q, "expected": ERROR})
            continue
        hits = [r for r in ordered
                if ("service" not in q or r["service"] == q["service"])
                and ("min_level" not in q or LEVELS.index(r["level"]) >= LEVELS.index(q["min_level"]))
                and ("from_ts" not in q or r["ts"] >= q["from_ts"])
                and ("to_ts" not in q or r["ts"] < q["to_ts"])
                and all(r["fields"].get(k) == v for k, v in q.get("fields", {}).items())]
        out.append({"query": q, "expected": [f"{r['ts']} {r['service']} {r['level']} {r['message']}" for r in hits]})
    counts = {lvl: sum(1 for r in records if r["level"] == lvl) for lvl in LEVELS}
    return dropped, counts, out


def logaggregation_fixture():
    parse_cases = [
        ("json line with typed fields", "orders",
         '{"ts":1000,"level":"INFO","msg":"order created","order_id":42,"vip":true,"user":"ada"}'),
        ("key=value line with quoted message", "payments",
         'ts=1005 level=warn msg="card \\"retry\\" needed" attempt=2 path=/pay?x=1'),
        ("json escapes are decoded", "orders", '{"ts":7,"level":"DEBUG","msg":"line1\\nline2 \\u00e9 \\"q\\""}'),
        ("empty bare value and surrounding whitespace", "gateway", '  ts=9 level=ERROR msg=boom note=  \r\n'),
        ("json float is dropped", "orders", '{"ts":1000,"level":"INFO","msg":"x","ratio":0.5}'),
        ("json nested object is dropped", "orders", '{"ts":1000,"level":"INFO","msg":"x","user":{"id":1}}'),
        ("json null is dropped", "orders", '{"ts":1000,"level":"INFO","msg":"x","user":null}'),
        ("json timestamp as string is dropped", "orders", '{"ts":"1000","level":"INFO","msg":"x"}'),
        ("broken json is dropped", "orders", '{"ts":1000,"level":"INFO","msg":"x"'),
        ("unknown level is dropped", "payments", "ts=1 level=warning msg=x"),
        ("missing msg is dropped", "payments", "ts=1 level=INFO"),
        ("token without equals is dropped", "payments", "ts=1 level=INFO msg=x oops"),
        ("unterminated quote is dropped", "payments", 'ts=1 level=INFO msg="never closed'),
        ("negative timestamp is dropped", "payments", "ts=-5 level=INFO msg=x"),
        ("19-digit integer is dropped", "orders", '{"ts":1,"level":"INFO","msg":"x","big":1234567890123456789}'),
        ("blank line is dropped", "orders", "   "),
        ("carriage return escape is decoded", "payments", 'ts=1 level=INFO msg="a\\rb"'),
        ("unknown escape is dropped", "payments", 'ts=1 level=INFO msg="a\\tb"'),
        ("unicode escapes are decoded", "payments", 'ts=1 level=INFO msg="a\\u001bb\\u2028c\\u00E9"'),
        ("short unicode escape is dropped", "payments", 'ts=1 level=INFO msg="a\\u001"'),
        ("unicode escape with a sign is dropped", "payments", 'ts=1 level=INFO msg="a\\u+01b"'),
        ("every JSON escape is decoded", "orders", r'{"ts":1,"level":"INFO","msg":"\b\f\n\r\t\/\\\"\u00e9"}'),
        ("unknown JSON escape is dropped", "orders", r'{"ts":1,"level":"INFO","msg":"\q"}'),
        ("a false field becomes text", "orders", '{"ts":1,"level":"INFO","msg":"x","cached":false}'),
        ("line that ends inside a unicode escape is dropped", "payments", 'ts=1 level=INFO msg="a\\u00'),
        ("surrogate escape is dropped", "payments", 'ts=1 level=INFO msg="\\ud83d"'),
    ]
    parse = [{"name": n, "service": s, "line": line, "expected": parse_line(s, line)} for n, s, line in parse_cases]
    for case in parse:
        assert (case["expected"] is None) == ("dropped" in case["name"]), case["name"]

    formats = [
        ("plain fields sorted by key", 1000, "INFO", "order created", {"user": "ada", "order_id": "42"}),
        ("values that need quoting", 1001, "WARN", "card declined", {"reason": "insufficient funds", "empty": "",
                                                                    "eq": "a=b", "quote": 'say "hi"'}),
        ("newline and backslash", 1002, "ERROR", "stack\ntrace", {"path": "C:\\tmp"}),
        ("no fields", 0, "DEBUG", "tick", {}),
        ("carriage return cannot start a new line", 1003, "WARN", "bad\rts=1 level=INFO", {"note": "x\r", "tab": "y\t"}),
        ("no other line break or terminal control gets through", 1004, "WARN",
         "a\u000bb\u000cc\u001b[2Kd\u007fe\u0085f\u009bg\u2028h\u2029i", {"bare": "\u001b[2K", "tab": "x\t\u0001"}),
    ]
    format_cases = []
    for name, ts, level, msg, fields in formats:
        j, kv = format_json_line(ts, level, msg, fields), format_key_value_line(ts, level, msg, fields)
        for line in (j, kv):  # round trip is part of the contract
            rec = parse_line("svc", line)
            assert rec == {"ts": ts, "service": "svc", "level": level, "message": msg, "fields": fields}, line
        format_cases.append({"name": name, "ts": ts, "level": level, "message": msg, "fields": fields,
                             "json": j, "kv": kv})

    mixed = [
        ["orders", '{"ts":1000,"level":"INFO","msg":"order created","order_id":"42","cid":"c-1"}'],
        ["payments", 'ts=1010 level=INFO msg="charging card" order_id=42 cid=c-1'],
        ["payments", 'ts=1020 level=ERROR msg="card declined" order_id=42 cid=c-1'],
        ["orders", '{"ts":1030,"level":"WARN","msg":"order cancelled","order_id":"42","cid":"c-1"}'],
        ["gateway", "ts=1005 level=DEBUG msg=routed cid=c-1"],
        ["orders", '{"ts":1015,"level":"INFO","msg":"order created","order_id":"43","cid":"c-2"}'],
        ["payments", "garbage line"],
        ["orders", "{not json"],
    ]
    same_ts = [
        ["orders", "ts=500 level=INFO msg=first"],
        ["payments", "ts=400 level=INFO msg=early"],
        ["gateway", "ts=500 level=INFO msg=second"],
        ["orders", "ts=500 level=ERROR msg=third"],
        ["payments", "ts=600 level=INFO msg=late"],
    ]
    cases_in = [
        ("queries over mixed formats", mixed, [
            {}, {"service": "payments"}, {"min_level": "WARN"}, {"from_ts": 1005, "to_ts": 1020},
            {"fields": {"cid": "c-1"}}, {"fields": {"cid": "c-1"}, "min_level": "INFO", "service": "orders"},
            {"fields": {"order_id": "43"}}, {"service": "billing"},
        ]),
        ("equal timestamps keep arrival order", same_ts, [{}, {"from_ts": 500, "to_ts": 500}, {"from_ts": 500, "to_ts": 501}]),
        ("invalid queries are errors", same_ts, [{"min_level": "TRACE"}, {"from_ts": 10, "to_ts": 5}, {"to_ts": 450}]),
        ("everything dropped", [["orders", ""], ["orders", "{}"], ["payments", "level=INFO msg=x"]], [{}]),
    ]
    cases = []
    for name, lines, queries in cases_in:
        dropped, counts, qs = run_queries(lines, queries)
        cases.append({"name": name, "lines": lines, "expected_dropped": dropped, "expected_counts": counts,
                      "queries": qs})
    return {"parse": parse, "format": format_cases, "cases": cases}


# ---------------------------------------------------------------------------
# correlationid
# ---------------------------------------------------------------------------
_CID = re.compile(r"^[A-Za-z0-9._-]{1,64}\Z")


def is_valid_correlation_id(value):
    return isinstance(value, str) and _CID.fullmatch(value) is not None


def correlation_flow(headers):
    counters = {"gw-": 0, "ord-": 0, "pay-": 0}
    logs = []

    def new_id(prefix):
        counters[prefix] += 1
        return f"{prefix}{counters[prefix]}"

    def incoming(hdrs, prefix, emit):
        values = [v for k, v in hdrs.items() if k.lower() == "x-correlation-id"]
        if values and is_valid_correlation_id(values[0]):
            return values[0]
        cid = new_id(prefix)
        if values:
            emit("WARN", "invalid correlation id replaced", {}, cid)
        return cid

    def emitter(service, fmt):
        def emit(level, msg, fields, cid):
            line_fields = {**fields, "correlation_id": cid}
            fn = format_json_line if fmt == "json" else format_key_value_line
            logs.append(f"{service}|{fn(1000, level, msg, line_fields)}")
        return emit

    def payments(hdrs):
        emit = emitter("payments", "kv")
        cid = incoming(hdrs, "pay-", emit)
        emit("INFO", "payment captured", {"amount_cents": "1999"}, cid)
        return 200, "paid", cid

    def orders(hdrs):
        emit = emitter("orders", "kv")
        cid = incoming(hdrs, "ord-", emit)
        emit("INFO", "creating order", {"order_id": "42"}, cid)
        payments({"X-Correlation-ID": cid})
        return 201, "order 42", cid

    def gateway(hdrs):
        emit = emitter("gateway", "json")
        cid = incoming(hdrs, "gw-", emit)
        emit("INFO", "request received", {"path": "/checkout"}, cid)
        status, _body, _ = orders({"X-Correlation-ID": cid})
        emit("INFO", "request completed", {"status": str(status)}, cid)
        return status, cid

    status, cid = gateway(headers)
    return {"response_header": cid, "status": status, "logs": logs}


def correlationid_fixture():
    values = [
        ("short id", "abc"), ("uuid", "123e4567-e89b-12d3-a456-426614174000"), ("dots and underscores", "req_1.a-B"),
        ("exactly 64 characters", "a" * 64), ("65 characters is too long", "a" * 65), ("empty", ""),
        ("space", "has space"), ("CR LF header injection", "abc\r\nSet-Cookie: x=1"), ("semicolon", "a;b"),
        ("trailing newline", "abc\n"),
        ("non-ASCII letter", "caf\u00e9"),
    ]
    validation = [{"name": n, "value": v, "expected": is_valid_correlation_id(v)} for n, v in values]
    requests_in = [
        ("no header: the gateway generates one", {}),
        ("valid header is reused by every service", {"X-Correlation-ID": "abc-123"}),
        ("header name is case-insensitive", {"x-correlation-id": "lower.case_ok"}),
        ("empty header is replaced", {"X-Correlation-ID": ""}),
        ("too long header is replaced", {"X-Correlation-ID": "x" * 65}),
        ("header with CR LF is replaced, never echoed", {"X-Correlation-ID": "evil\r\nX-Admin: true"}),
    ]
    requests = [{"name": n, "headers": h, "expected": correlation_flow(h)} for n, h in requests_in]
    return {"validation": validation, "requests": requests}


def extend(files: dict) -> None:
    """Add the three observability fixtures (new keys only)."""
    for key in ("distributedtracing", "logaggregation", "correlationid"):
        assert key not in files, key
    files["distributedtracing"] = tracing_fixture()
    files["logaggregation"] = logaggregation_fixture()
    files["correlationid"] = correlationid_fixture()

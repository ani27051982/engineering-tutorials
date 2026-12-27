"""Log aggregation: one searchable place for the logs of every service.

Each service writes structured lines in its own format. This lesson has two:

* JSON lines: ``{"ts":1000,"level":"INFO","msg":"order created","order_id":"42"}``
* ``key=value`` text: ``ts=1000 level=INFO msg="order created" order_id=42``

The :class:`Aggregator` receives every line together with the name of the
service that wrote it (a log shipper knows which container it tails), parses
both formats into one :class:`LogRecord` shape, drops and counts lines it
cannot parse, and answers queries by service, minimum level, time range and
field values. Results are sorted by timestamp, then by arrival order, so a
line that arrives late still shows up in the right place.

Behaviour matches ``fixtures/regression/logaggregation.json``; the exact
grammar is in ``designpatterns/contracts/microservices_observability.md``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import re
from collections.abc import Callable, Mapping
from dataclasses import dataclass, field
from enum import IntEnum
from typing import Any


class LogLevel(IntEnum):
    """Severity. ``IntEnum`` so that ``level >= LogLevel.WARN`` just works."""

    DEBUG = 10
    INFO = 20
    WARN = 30
    ERROR = 40

    @classmethod
    def parse(cls, text: LogLevel | str) -> LogLevel:
        """Case-insensitive lookup. Raises ``ValueError`` for anything else."""
        if isinstance(text, LogLevel):
            return text
        try:
            return cls[text.upper()]
        except KeyError:
            raise ValueError(f"unknown log level {text!r}") from None


@dataclass(frozen=True)
class LogRecord:
    """The one shape every line is parsed into."""

    timestamp_ms: int
    service: str
    level: LogLevel
    message: str
    fields: dict[str, str] = field(default_factory=dict)


RESERVED = ("ts", "level", "msg")
_KEY = re.compile(r"[A-Za-z_][A-Za-z0-9_.]*")
_TIMESTAMP = re.compile(r"[0-9]{1,18}")
_UNICODE_ESCAPE = re.compile(r"\\u([0-9A-Fa-f]{4})")
# Characters that end a line, or steer a terminal (ESC), for some reader of the log.
_CONTROL = re.compile("[\x00-\x1f\x7f-\x9f\u2028\u2029]")
_MAX_INT_DIGITS = 18  # fits a signed 64-bit integer in every language of the repo


class _IntText(str):
    """A JSON integer kept as its source text, so 42 stays "42" exactly."""


def _reject(_text: str) -> Any:
    raise ValueError("only strings, integers and booleans are allowed")


def _to_record(service: str, values: dict[str, str]) -> LogRecord | None:
    if any(key not in values for key in RESERVED):
        return None
    if not _TIMESTAMP.fullmatch(values["ts"]):
        return None
    try:
        level = LogLevel.parse(values["level"])
    except ValueError:
        return None
    fields = {k: v for k, v in values.items() if k not in RESERVED}
    return LogRecord(int(values["ts"]), service, level, values["msg"], fields)


def parse_json_line(service: str, line: str) -> LogRecord | None:
    """Parse one JSON object line; None if it breaks any rule of the contract."""
    try:
        # parse_float / parse_constant reject 0.5, 1e3, NaN and Infinity:
        # integers only, as everywhere in this repo.
        obj = json.loads(line, parse_int=_IntText, parse_float=_reject, parse_constant=_reject)
    except (ValueError, RecursionError):  # RecursionError: thousands of nested [ or {
        return None
    if not isinstance(obj, dict):
        return None
    values: dict[str, str] = {}
    kinds: dict[str, str] = {}
    for key, value in obj.items():
        if isinstance(value, _IntText):
            if len(value.lstrip("-")) > _MAX_INT_DIGITS:
                return None
            values[key], kinds[key] = str(value), "int"
        elif isinstance(value, bool):
            values[key], kinds[key] = ("true" if value else "false"), "bool"
        elif isinstance(value, str):
            values[key], kinds[key] = value, "str"
        else:  # null, object, array
            return None
    # "ts":"1000" is a string, not a timestamp; "msg":42 is not a message.
    for key, kind in (("ts", "int"), ("level", "str"), ("msg", "str")):
        if key in kinds and kinds[key] != kind:
            return None
    return _to_record(service, values)


def parse_key_value_line(service: str, line: str) -> LogRecord | None:
    """Parse ``key=value`` tokens separated by spaces; None on any syntax error."""
    values: dict[str, str] = {}
    i, n = 0, len(line)
    while i < n:
        if line[i] == " ":
            i += 1
            continue
        eq = line.find("=", i)
        space = line.find(" ", i)
        if eq == -1 or (space != -1 and space < eq):
            return None  # a token without '='
        key = line[i:eq]
        if not _KEY.fullmatch(key):
            return None
        i = eq + 1
        if i < n and line[i] == '"':
            chars: list[str] = []
            i += 1
            while True:
                if i >= n:
                    return None  # missing closing quote
                ch = line[i]
                if ch == '"':
                    i += 1
                    break
                if ch == "\\":
                    unicode = _UNICODE_ESCAPE.match(line, i)
                    if unicode:
                        ch = chr(int(unicode.group(1), 16))
                        if "\ud800" <= ch <= "\udfff":
                            return None  # half of a surrogate pair is not a character
                        chars.append(ch)
                        i += 6
                        continue
                    if i + 1 >= n or line[i + 1] not in '"\\nr':
                        return None
                    chars.append({"n": "\n", "r": "\r"}.get(line[i + 1], line[i + 1]))
                    i += 2
                    continue
                chars.append(ch)
                i += 1
            if i < n and line[i] != " ":
                return None  # msg="a"b is ambiguous, refuse it
            values[key] = "".join(chars)
        else:
            end = line.find(" ", i)
            end = n if end == -1 else end
            value = line[i:end]
            if '"' in value:
                return None
            values[key] = value
            i = end
    return _to_record(service, values)


def parse_line(service: str, line: str) -> LogRecord | None:
    """Detect the format (``{`` means JSON) and parse; None for an unparseable line."""
    line = line.strip(" \t\r\n")
    if not line:
        return None
    if line.startswith("{"):
        return parse_json_line(service, line)
    return parse_key_value_line(service, line)


def _json_string(text: str) -> str:
    out = []
    for ch in text:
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
            out.append(f"\\u{ord(ch):04x}")
        else:
            out.append(ch)
    return '"' + "".join(out) + '"'


def _kv_value(text: str) -> str:
    # Quote only when a bare value would be misread by the parser.
    if text and not any(c in text for c in ' "=\\') and not _CONTROL.search(text):
        return text
    escaped = text.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n").replace("\r", "\\r")
    return '"' + _CONTROL.sub(lambda m: "\t" if m.group() == "\t" else f"\\u{ord(m.group()):04x}", escaped) + '"'


def format_json_line(ts: int, level: LogLevel | str, message: str, fields: Mapping[str, str]) -> str:
    """``ts``, ``level``, ``msg``, then fields sorted by key, as one compact JSON object."""
    parts = [f'"ts":{ts}', f'"level":{_json_string(LogLevel.parse(level).name)}',
             f'"msg":{_json_string(message)}']
    parts += [f"{_json_string(k)}:{_json_string(v)}" for k, v in sorted(fields.items())]
    return "{" + ",".join(parts) + "}"


def format_key_value_line(ts: int, level: LogLevel | str, message: str, fields: Mapping[str, str]) -> str:
    """``ts=.. level=.. msg=..`` then fields sorted by key, quoting where needed."""
    parts = [f"ts={ts}", f"level={LogLevel.parse(level).name}", f"msg={_kv_value(message)}"]
    parts += [f"{k}={_kv_value(v)}" for k, v in sorted(fields.items())]
    return " ".join(parts)


#: Receives ``(service, line)``; usually ``Aggregator.ingest``.
LogSink = Callable[[str, str], Any]


class ServiceLogger:
    """What a service uses to write structured lines in its chosen format."""

    def __init__(self, service: str, fmt: str, clock: Callable[[], int], sink: LogSink) -> None:
        """``fmt`` is ``"json"`` or ``"kv"``; ``clock`` returns milliseconds."""
        if fmt not in ("json", "kv"):
            raise ValueError(f"unknown log format {fmt!r}")
        self.service = service
        self._format = format_json_line if fmt == "json" else format_key_value_line
        self._clock = clock
        self._sink = sink

    def log(self, level: LogLevel | str, message: str, fields: Mapping[str, str] | None = None) -> str:
        """Format one line, hand it to the sink and return it."""
        line = self._format(self._clock(), level, message, dict(fields or {}))
        self._sink(self.service, line)
        return line


@dataclass(frozen=True)
class LogQuery:
    """Filters combined with AND; ``None`` means "do not filter on this".

    ``from_ts`` is inclusive and ``to_ts`` exclusive, so adjacent windows never
    count a line twice.
    """

    service: str | None = None
    min_level: LogLevel | str | None = None
    from_ts: int | None = None
    to_ts: int | None = None
    fields: Mapping[str, str] = field(default_factory=dict)


class Aggregator:
    """Collects lines from many services and answers queries."""

    def __init__(self) -> None:
        """Start empty."""
        self._records: list[LogRecord] = []
        self._dropped = 0

    def ingest(self, service: str, line: str) -> bool:
        """Parse and store one line. Returns False (and counts it) when unparseable.

        Never raises: one malformed line must not stop the pipeline.
        """
        record = parse_line(service, line)
        if record is None:
            self._dropped += 1
            return False
        self._records.append(record)
        return True

    def records(self) -> list[LogRecord]:
        """Every stored record, in arrival order."""
        return list(self._records)

    def dropped_count(self) -> int:
        """How many lines could not be parsed."""
        return self._dropped

    def query(self, q: LogQuery | None = None) -> list[LogRecord]:
        """Matching records sorted by timestamp, then arrival order.

        Raises:
            ValueError: unknown ``min_level`` or ``from_ts > to_ts``.
        """
        q = q or LogQuery()
        min_level = None if q.min_level is None else LogLevel.parse(q.min_level)
        if q.from_ts is not None and q.to_ts is not None and q.from_ts > q.to_ts:
            raise ValueError("from_ts must not be after to_ts")
        hits = [
            r for r in self._records
            if (q.service is None or r.service == q.service)
            and (min_level is None or r.level >= min_level)
            and (q.from_ts is None or r.timestamp_ms >= q.from_ts)
            and (q.to_ts is None or r.timestamp_ms < q.to_ts)
            and all(r.fields.get(k) == v for k, v in q.fields.items())
        ]
        # sorted() is stable, so records with equal timestamps keep arrival order.
        return sorted(hits, key=lambda r: r.timestamp_ms)

    def count_by_level(self, q: LogQuery | None = None) -> dict[LogLevel, int]:
        """Matching records per level; every level is present, zero included."""
        counts = dict.fromkeys(LogLevel, 0)
        for record in self.query(q):
            counts[record.level] += 1
        return counts


def main() -> None:
    """Demo: two services log in different formats; the aggregator parses both and answers queries.

    Time is a fake millisecond clock, so the timestamps are deterministic.

    Run from ``designpatterns/python``::

        python3 -m microservices.logaggregation.log_aggregation
    """
    print("== Log aggregation ==")
    now = [1_000]
    aggregator = Aggregator()
    orders = ServiceLogger("orders", "json", lambda: now[0], aggregator.ingest)
    payments = ServiceLogger("payments", "kv", lambda: now[0], aggregator.ingest)
    print(f"orders (json) writes -> {orders.log('INFO', 'order placed', {'order_id': 'o-1', 'user': 'ana'})}")
    now[0] = 1_020
    print(f"payments (kv) writes -> {payments.log(LogLevel.WARN, 'card retry', {'order_id': 'o-1', 'attempt': '2'})}")
    now[0] = 1_050
    payments.log("ERROR", "card declined", {"order_id": "o-1"})
    orders.log("DEBUG", "cache miss", {"order_id": "o-2"})
    # A line no parser understands is counted, not silently lost.
    print(f"ingest a broken line -> {aggregator.ingest('legacy', 'oops: not structured')}, "
          f"dropped {aggregator.dropped_count()}")
    print("query(order_id=o-1) across both services ->")
    for record in aggregator.query(LogQuery(fields={"order_id": "o-1"})):
        print(f"  {record.timestamp_ms} {record.service} {record.level.name} {record.message} {record.fields}")
    warn_up = aggregator.query(LogQuery(min_level="warn"))
    print(f"query(min_level=warn) -> {[r.message for r in warn_up]}")
    counts = aggregator.count_by_level()
    print(f"count_by_level -> {{{', '.join(f'{level.name}: {n}' for level, n in counts.items())}}}")
    print(f"query(service='search') (edge case) -> {aggregator.query(LogQuery(service='search'))}")
    try:
        LogLevel.parse("LOUD")
    except ValueError as exc:
        print(f"LogLevel.parse('LOUD') -> error: {exc}")


if __name__ == "__main__":
    main()

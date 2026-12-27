"""Correlation ID: one id that ties together everything one request caused.

A :class:`CorrelationMiddleware` wraps each service's handler. For every
incoming request it

1. reads ``X-Correlation-ID`` (header names are case-insensitive) and keeps it
   if it is valid, or makes a new one with the injected generator;
2. stores it in a :class:`RequestContext` handed to the handler;
3. adds it to every log line the handler writes through that context;
4. adds it to every downstream request made through that context; and
5. echoes it in the response.

An incoming id that is empty, too long or contains other characters than
``[A-Za-z0-9._-]`` is replaced (and a WARN line says so): copying attacker
controlled text into headers and logs invites header and log injection.

Log lines use the same layout as the ``logaggregation`` lesson, so an
aggregator can parse them. Behaviour matches
``fixtures/regression/correlationid.json``.

Python note: production code often keeps the id in a ``contextvars.ContextVar``
so library code can read it without a parameter. This lesson passes the
context explicitly, which is easier to follow and to test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import re
from collections.abc import Callable, Mapping
from dataclasses import dataclass, field, replace
from typing import Any

#: The header that carries the id between services.
CORRELATION_HEADER = "X-Correlation-ID"

_VALID_ID = re.compile(r"[A-Za-z0-9._-]{1,64}")
_LEVELS = ("DEBUG", "INFO", "WARN", "ERROR")
# Characters that end a line, or steer a terminal (ESC), for some reader of the log.
_CONTROL = re.compile("[\x00-\x1f\x7f-\x9f\u2028\u2029]")


def is_valid_correlation_id(value: str | None) -> bool:
    """1 to 64 characters, each a letter, digit, ``.``, ``_`` or ``-``."""
    return value is not None and _VALID_ID.fullmatch(value) is not None


def sequential_ids(prefix: str) -> Callable[[], str]:
    """Deterministic generator: ``prefix1``, ``prefix2``, ... (use UUIDs in production)."""
    counter = 0

    def next_id() -> str:
        nonlocal counter
        counter += 1
        return f"{prefix}{counter}"

    return next_id


def _find_header(headers: Mapping[str, str], name: str) -> str | None:
    wanted = name.lower()
    for key, value in headers.items():
        if key.lower() == wanted:
            return value
    return None


def _with_header(headers: Mapping[str, str], name: str, value: str) -> dict[str, str]:
    # Drop differently-cased copies so the receiver sees exactly one value.
    out = {k: v for k, v in headers.items() if k.lower() != name.lower()}
    out[name] = value
    return out


@dataclass(frozen=True)
class Request:
    """A minimal in-process HTTP request."""

    method: str
    path: str
    headers: dict[str, str] = field(default_factory=dict)
    body: str = ""


@dataclass(frozen=True)
class Response:
    """A minimal in-process HTTP response."""

    status: int
    headers: dict[str, str] = field(default_factory=dict)
    body: str = ""


#: A wrapped service: request in, response out.
Handler = Callable[[Request], Response]
#: Receives ``(service, line)`` for every log line.
LogSink = Callable[[str, str], Any]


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
    if text and not any(c in text for c in ' "=\\') and not _CONTROL.search(text):
        return text
    escaped = text.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n").replace("\r", "\\r")
    return '"' + _CONTROL.sub(lambda m: "\t" if m.group() == "\t" else f"\\u{ord(m.group()):04x}", escaped) + '"'


def format_log_line(fmt: str, ts: int, level: str, message: str, fields: Mapping[str, str]) -> str:
    """One line in ``"json"`` or ``"kv"`` format: ts, level, msg, then fields sorted by key."""
    ordered = sorted(fields.items())
    if fmt == "json":
        parts = [f'"ts":{ts}', f'"level":{_json_string(level)}', f'"msg":{_json_string(message)}']
        parts += [f"{_json_string(k)}:{_json_string(v)}" for k, v in ordered]
        return "{" + ",".join(parts) + "}"
    parts = [f"ts={ts}", f"level={level}", f"msg={_kv_value(message)}"]
    parts += [f"{k}={_kv_value(v)}" for k, v in ordered]
    return " ".join(parts)


class RequestContext:
    """Per-request state: the correlation id plus helpers that carry it along."""

    def __init__(self, correlation_id: str, service: str, logger: Callable[[str, str, Mapping[str, str]], None]):
        """Internal: the middleware creates one per request."""
        self.correlation_id = correlation_id
        self.service = service
        self._logger = logger

    def log(self, level: str, message: str, fields: Mapping[str, str] | None = None) -> None:
        """Write one line that always includes ``correlation_id``.

        A ``correlation_id`` in ``fields`` is overwritten: the context is the
        single source of truth, so a stale id cannot leak into the logs.

        Raises:
            ValueError: for a level other than DEBUG, INFO, WARN, ERROR.
        """
        level = level.upper()
        if level not in _LEVELS:
            raise ValueError(f"unknown log level {level!r}")
        self._logger(level, message, {**(fields or {}), "correlation_id": self.correlation_id})

    def outgoing(self, request: Request) -> Request:
        """A copy of ``request`` that carries this context's id."""
        return replace(request, headers=_with_header(request.headers, CORRELATION_HEADER, self.correlation_id))

    def call(self, downstream: Handler, request: Request) -> Response:
        """Call another (wrapped) service with the id attached."""
        return downstream(self.outgoing(request))


class CorrelationMiddleware:
    """Wraps handlers so every request has a correlation id end to end."""

    def __init__(
        self,
        service: str,
        id_generator: Callable[[], str],
        clock: Callable[[], int],
        sink: LogSink,
        log_format: str = "kv",
    ) -> None:
        """Create the middleware for one service.

        Args:
            service: name passed to ``sink`` with every line.
            id_generator: makes a new id when none (or a bad one) arrives.
            clock: milliseconds for the ``ts`` of each log line.
            sink: receives ``(service, line)``.
            log_format: ``"kv"`` (key=value) or ``"json"``.
        """
        if log_format not in ("kv", "json"):
            raise ValueError(f"unknown log format {log_format!r}")
        self.service = service
        self._ids = id_generator
        self._clock = clock
        self._sink = sink
        self._format = log_format

    def _emit(self, level: str, message: str, fields: Mapping[str, str]) -> None:
        self._sink(self.service, format_log_line(self._format, self._clock(), level, message, fields))

    def resolve_id(self, request: Request) -> tuple[str, bool]:
        """Return ``(id, replaced)``: the incoming id if valid, else a new one."""
        incoming = _find_header(request.headers, CORRELATION_HEADER)
        if is_valid_correlation_id(incoming):
            assert incoming is not None
            return incoming, False
        return self._ids(), incoming is not None

    def wrap(self, handler: Callable[[Request, RequestContext], Response]) -> Handler:
        """Turn ``handler(request, context)`` into a plain ``Handler``."""

        def wrapped(request: Request) -> Response:
            correlation_id, replaced = self.resolve_id(request)
            context = RequestContext(correlation_id, self.service, self._emit)
            if replaced:
                # The bad value is not logged: it may contain CR/LF or forged fields.
                context.log("WARN", "invalid correlation id replaced")
            # The handler sees the id in its headers too, exactly once.
            response = handler(context.outgoing(request), context)
            return replace(response, headers=_with_header(response.headers, CORRELATION_HEADER, correlation_id))

        return wrapped


def main() -> None:
    """Demo: one correlation id flows from the gateway through two services and into every log line.

    Ids are sequential and time is a fake millisecond clock, so the output is deterministic.

    Run from ``designpatterns/python``::

        python3 -m microservices.correlationid.correlation_id
    """
    print("== Correlation ID ==")
    lines: list[str] = []

    def sink(service: str, line: str) -> None:
        lines.append(f"[{service}] {line}")

    ids = sequential_ids("corr-")

    def middleware(service: str) -> CorrelationMiddleware:
        return CorrelationMiddleware(service, ids, clock=lambda: 1_000, sink=sink)

    def payments_handler(request: Request, ctx: RequestContext) -> Response:
        ctx.log("INFO", "card charged", {"amount_cents": "2500"})
        return Response(200, body="paid")

    payments = middleware("payments").wrap(payments_handler)

    def orders_handler(request: Request, ctx: RequestContext) -> Response:
        ctx.log("INFO", "order received")
        # ctx.call attaches the same id to the outgoing request.
        paid = ctx.call(payments, Request("POST", "/charge"))
        return Response(201, body=f"order created, payment {paid.body}")

    orders = middleware("orders").wrap(orders_handler)

    response = orders(Request("POST", "/orders"))
    print(f"POST /orders without an id -> {response.status} {response.body!r} "
          f"[{CORRELATION_HEADER}: {response.headers[CORRELATION_HEADER]}]")
    response = orders(Request("POST", "/orders", headers={"x-correlation-id": "client-42"}))
    print(f"POST /orders with id client-42 -> kept: {response.headers[CORRELATION_HEADER]}")
    # A value that could forge log fields (spaces, CR/LF) is replaced, never logged.
    response = orders(Request("POST", "/orders", headers={CORRELATION_HEADER: "evil\nlevel=ERROR"}))
    print(f"POST /orders with an invalid id -> replaced by {response.headers[CORRELATION_HEADER]}")
    print("log lines ->")
    for line in lines:
        print(f"  {line}")
    print(f"is_valid_correlation_id('a' * 65) (edge case) -> {is_valid_correlation_id('a' * 65)}")
    try:
        CorrelationMiddleware("orders", ids, clock=lambda: 0, sink=sink, log_format="xml")
    except ValueError as exc:
        print(f"CorrelationMiddleware(log_format='xml') -> error: {exc}")


if __name__ == "__main__":
    main()

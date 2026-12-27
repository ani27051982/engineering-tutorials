"""What both HTTP servers of this lesson share: careful request reading.

:mod:`http.server` leaves these to the handler, and each one is a real bug
when it is forgotten:

* **Every body is read, whatever the answer is.** Bytes left on a keep-alive
  connection are parsed as the *next* request, so an unread body could smuggle
  a ``DELETE`` past a proxy.
* **The length is checked.** ``Content-Length: -1`` would read until the client
  hangs up; a huge one would fill the memory. Bad lengths get 400, 411 or 413
  and the connection is closed, because nobody knows where the next request
  would start.
* **A broken header line is refused.** At ``Content-Length : 48`` (a space before
  the colon) or a line without a colon, Python's parser stops: it would see a
  request without a body. That gets 400, and the connection is closed as well.
* **A request has to arrive within** :data:`REQUEST_TIMEOUT_S`, counted for the
  whole request, so one byte every few seconds does not hold a thread. An idle
  connection is closed after the same time.
* **Every request gets an answer.** An unexpected exception is logged and
  answered with 500 instead of a connection that closes without a word.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import io
import json
import socket
import time
from email.errors import FirstHeaderLineIsContinuationDefect, MissingHeaderBodySeparatorDefect
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler
from typing import Any
from urllib.parse import unquote_to_bytes, urlsplit

from sharding.metrics import log_event

MAX_BODY_BYTES = 1_000_000
MAX_JSON_DEPTH = 100
REQUEST_TIMEOUT_S = 10.0

#: Header lines at which Python's parser stops or which it skips: what they, or the lines after them, say is lost.
#: (Its other "defects" are mostly about multipart bodies, which it does not see here.)
_BROKEN_HEADERS = (MissingHeaderBodySeparatorDefect, FirstHeaderLineIsContinuationDefect)


class BadRequest(Exception):
    """The request cannot be served; answered with ``status`` and ``{"error": ...}``."""

    def __init__(self, message: str, status: int = HTTPStatus.BAD_REQUEST, close: bool = False) -> None:
        super().__init__(message)
        self.status, self.close = status, close


class _DeadlineSocketReader(io.RawIOBase):
    """Reads from a socket until ``deadline``; then every read raises ``TimeoutError``."""

    def __init__(self, sock: socket.socket) -> None:
        self._sock = sock
        self._timeout_s = self.deadline = 0.0
        self._idle = True

    def next_request(self, timeout_s: float) -> None:
        """Wait up to ``timeout_s`` for the first byte; from then on the request has ``timeout_s`` again.

        With one deadline for both, a client that was idle for nine seconds
        would have one second left to send its request.
        """
        self._timeout_s, self._idle = timeout_s, True
        self.deadline = time.monotonic() + timeout_s

    def finish_within(self, seconds: float) -> None:
        """No more than ``seconds`` from now, whatever arrives."""
        self._idle = False
        self.deadline = min(self.deadline, time.monotonic() + seconds)

    def readable(self) -> bool:
        return True

    def readinto(self, buffer) -> int:
        left = self.deadline - time.monotonic()
        if left <= 0:
            raise TimeoutError("the request did not arrive in time")
        self._sock.settimeout(left)
        size = self._sock.recv_into(buffer)
        if self._idle:
            self._idle = False
            self.deadline = time.monotonic() + self._timeout_s
        return size


class SafeHandler(BaseHTTPRequestHandler):
    """Base handler: subclasses implement :meth:`route` and :meth:`send_json`."""

    protocol_version = "HTTP/1.1"
    # Headers and body go out in two writes; without TCP_NODELAY, Nagle's
    # algorithm plus the client's delayed ACK adds about 40 ms per request.
    disable_nagle_algorithm = True
    request_timeout_s = REQUEST_TIMEOUT_S

    def setup(self) -> None:
        """Read through the deadline reader instead of the plain socket file."""
        super().setup()
        self.rfile.close()
        self._raw = _DeadlineSocketReader(self.connection)
        self.rfile = io.BufferedReader(self._raw)

    def handle_one_request(self) -> None:
        """Give each request its own deadline."""
        self._raw.next_request(self.request_timeout_s)
        try:
            super().handle_one_request()
        except ConnectionError:  # reset by the client between two requests: nobody left to answer
            self.close_connection = True

    def route(self, method: str, path: str, query: str, body: bytes) -> None:
        """Serve one request whose body has been read."""
        raise NotImplementedError

    def send_json(self, route: str, status: int, body: Any) -> None:
        """Answer with JSON. ``route`` is a fixed name for metrics, never the client's path."""
        raise NotImplementedError

    def write_answer(self, status: int, content_type: str, payload: bytes, headers: dict[str, str]) -> None:
        """Write one complete response; says ``Connection: close`` when this connection ends."""
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(payload)))
        for name, value in headers.items():
            self.send_header(name, value)
        if self.close_connection:
            self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self) -> None:  # noqa: N802 - name fixed by http.server
        """All four methods: read the whole request, serve it, and always answer."""
        self.connection.settimeout(self.request_timeout_s)
        try:
            self._serve()
        except (ConnectionError, TimeoutError):  # the client is gone or does not read its answer
            self.close_connection = True

    do_PUT = do_POST = do_DELETE = do_GET  # noqa: N815

    def _serve(self) -> None:
        try:
            body = self._read_body()
            path, query = self._target()
            self.route(self.command, path, query, body)
        except BadRequest as err:
            self.close_connection = self.close_connection or err.close
            self.send_json("bad_request", err.status, {"error": str(err)})
            if err.close:
                self._drain_and_close()
        except (ConnectionError, TimeoutError):
            raise
        except Exception as err:  # noqa: BLE001 - last resort: log it and answer
            self.close_connection = True
            log_event("internal_error", self.request_id, error=type(err).__name__, detail=str(err))
            self.send_json("internal_error", HTTPStatus.INTERNAL_SERVER_ERROR, {"error": "internal error"})

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
        """No line per request: failures are logged as structured events instead."""

    @property
    def request_id(self) -> str | None:
        """The id for log lines, if this server has one."""
        return None

    def _read_body(self) -> bytes:
        # "Content-Length : 5", a line without a colon or a bare carriage return can end the headers early for the
        # parser (what is left becomes the payload): there may be a body that we do not know of.
        if getattr(self.headers, "get_payload", str)() or any(
                isinstance(defect, _BROKEN_HEADERS) for defect in getattr(self.headers, "defects", ())):
            raise BadRequest("bad header line", close=True)
        # "GET /path" without an HTTP version has no headers; newer Pythons then set a plain dict.
        lengths = (self.headers.get_all("Content-Length") if self.headers else None) or []
        if self.headers.get("Transfer-Encoding") is not None:
            raise BadRequest("send Content-Length, not Transfer-Encoding", HTTPStatus.LENGTH_REQUIRED, close=True)
        if not lengths:
            if self.command == "PUT":
                raise BadRequest("Content-Length is required", HTTPStatus.LENGTH_REQUIRED, close=True)
            return b""
        text = lengths[0].strip()
        if len(lengths) > 1 or not (text.isascii() and text.isdigit()):
            raise BadRequest("bad Content-Length", close=True)
        if len(text) > 18 or int(text) > MAX_BODY_BYTES:
            raise BadRequest(f"the body may have at most {MAX_BODY_BYTES} bytes",
                             HTTPStatus.REQUEST_ENTITY_TOO_LARGE, close=True)
        try:
            body = self.rfile.read(int(text))
        except TimeoutError as err:
            raise BadRequest(str(err), HTTPStatus.REQUEST_TIMEOUT, close=True) from err
        finally:
            self.connection.settimeout(self.request_timeout_s)  # the answer gets its own time
        if len(body) < int(text):
            raise BadRequest("the body is shorter than Content-Length", close=True)
        return body

    def _target(self) -> tuple[str, str]:
        try:
            parts = urlsplit(self.path)
        except ValueError as err:
            raise BadRequest("bad request target") from err
        if "#" in self.path:  # urlsplit would cut it off and serve another key
            raise BadRequest("a request target has no fragment; write # as %23")
        return parts.path, parts.query

    def _drain_and_close(self) -> None:
        # Closing a socket with unread bytes resets it, and the client may then
        # lose the answer. So say "no more from me" and read a little longer.
        self._raw.finish_within(1.0)
        try:
            self.connection.shutdown(socket.SHUT_WR)
            left = 2 * MAX_BODY_BYTES
            while left > 0 and (chunk := self.rfile.read1(65536)):
                left -= len(chunk)
        except OSError:  # TimeoutError is one
            pass


def decode_key(path: str, prefix: str = "/kv/") -> str | None:
    """The key in ``/kv/<key>``, or None if ``path`` is not of that form.

    Bytes that are not UTF-8 are refused. Replacing them, as ``unquote`` does
    by default, would turn different keys into the same one.
    """
    if not path.startswith(prefix) or len(path) == len(prefix):
        return None
    try:
        return unquote_to_bytes(path[len(prefix):].encode("latin-1")).decode("utf-8")
    except UnicodeError as err:
        raise BadRequest("the key is not valid UTF-8") from err


def parse_value(body: bytes) -> Any:
    """``value`` of a JSON body ``{"value": ...}``; anything else is a 400."""
    try:
        value = json.loads(body)["value"]
        # NaN, Infinity and lone surrogates pass json.loads but are not JSON or not UTF-8.
        json.dumps(value, ensure_ascii=False, allow_nan=False).encode("utf-8")
    except (ValueError, KeyError, TypeError, RecursionError) as err:
        raise BadRequest('expected {"value": ...}') from err
    if _deeper_than(value, MAX_JSON_DEPTH):
        # Such a value could be stored, but a later step that walks it (a checksum) might fail on it.
        raise BadRequest(f"the value is nested deeper than {MAX_JSON_DEPTH} levels")
    return value


def _deeper_than(value: Any, limit: int) -> bool:
    level = [value]
    for _ in range(limit + 1):
        level = [child for v in level if isinstance(v, (dict, list))
                 for child in (v.values() if isinstance(v, dict) else v)]
        if not level:
            return False
    return True

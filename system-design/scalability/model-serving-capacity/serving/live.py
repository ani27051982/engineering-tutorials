"""The same system with HTTP between its parts: gateway, router, one port for each model server, and the operators' door.

Every answer is a stream on each of its three ways: model server to router, router to gateway, gateway to customer. A
handler thread waits for the next part, which wakes it, and writes it as one chunk. Every :data:`GLANCE` it also looks
whether the caller is still there. If not, it says so to its door, which hangs up on the next service, and that one looks as
often. So the news is at the model server within a second, and it stops at the next step.

A batch job may wait for hours, and then nothing is said for hours. On every one of the three ways the sender writes an
empty line, or a comment for the customer, whenever it has said nothing for :data:`HEARTBEAT` seconds. So silence always
means that something is broken, and nobody has to guess how long a job may wait. Only a customer who wants the answer in one
piece hears nothing until it is there.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import io
import itertools
import json
import logging
import math
import secrets
import select
import socket
import sys
import threading
import time
from collections.abc import Callable, Mapping
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

from serving.admin import AdminDoor
from serving.autoscaler import Autoscaler
from serving.doors import (
    MAX_BODY, MAX_WORK, CustomerDoor, Door, ModelDoor, Pending, Request, Response, RouterDoor, Stream, end_from_json, work_to_json,
)
from serving.engine import ModelServer, Report
from serving.fleet import Fleet, WeightsStore
from serving.gateway import Gateway
from serving.keys import Keys, sign_call
from serving.loop import Loop
from serving.metrics import Requests, expose
from serving.router import Router
from serving.settings import Settings
from serving.usage import UsageLog, UsageStore
from serving.work import End, Hangup, Listener, Work

LOG = logging.getLogger("serving")

#: After so many real seconds without a word from the other side, a thread stops waiting for the rest of a request, or
#: for a client that does not read its answer.
SILENCE = 10.0
#: So many real seconds a client has for its whole request, however busily it sends one byte after the other.
READING = 30.0
#: After so many real seconds without a word a sender says that it is still there.
HEARTBEAT = 10.0
#: How often a waiting thread looks whether the caller is still there, in real seconds. A word wakes it at once and does not
#: wait for this. Three threads wait for each answer: if they looked fifty times a second, two hundred customers would keep
#: the process so busy that the servers' reports come too late.
GLANCE = 0.25
#: How long a call to another service may say nothing, in real seconds, before it counts as broken. Several times
#: :data:`HEARTBEAT`.
PATIENCE = 60.0
#: The same for a report. Two in a row that do not come take a server out, unless words have come from it in between.
REPORT_PATIENCE = 2.0
#: Seconds between two looks whether lines of the usage log still wait for their store.
FLUSH = 1.0
#: What a published beginning looks like. Everybody may use it, so it holds nothing private.
BEGINNINGS = {"assistant": " ".join(f"rule-{n:03d}" for n in range(300))}


#: What a sender writes to say nothing. A reader of events skips a comment, and :class:`_Exchange` an empty line.
STILL_HERE = {"text/event-stream": b":\n\n", "application/x-ndjson": b"\n"}


class _Threads(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 128  # the usual 5 is too few: the sixth of a crowd that comes at once would get no connection

    def handle_error(self, request: Any, client_address: Any) -> None:
        """A client that breaks off in the middle of its own request is no mistake of ours."""
        if not isinstance(sys.exception(), ConnectionError):
            LOG.exception("a connection")


class Server:
    """One door behind one port on 127.0.0.1."""

    def __init__(self, name: str, door: Door, loop: Loop, requests: Requests, port: int = 0, service: str = "") -> None:
        """``port`` 0 takes a free one. The server answers from now on. ``service`` is what the metrics call it, if that is
        not its name."""
        self._waiting: set[_Waiting] = set()
        self._http = _Threads(("127.0.0.1", port), _handler(service or name, door, loop, requests, self._waiting))
        self.port = self._http.server_address[1]
        self._loop = loop
        self._thread = threading.Thread(target=self._http.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
        self._thread.start()

    def close(self) -> None:
        """Stop listening, and break every connection that still waits."""
        self._http.shutdown()
        self._http.server_close()
        self._thread.join()
        with self._loop.lock:
            for waiting in list(self._waiting):
                waiting.cut()


class _Waiting:
    """A request whose thread waits for the answer. The first answer counts."""

    def __init__(self, loop: Loop, call: str) -> None:
        self._loop, self.call = loop, call
        self._ready = threading.Event()
        self.response: Response | None = None

    def set(self, response: Response) -> bool:
        """The answer, or the beginning of a stream. False if there was one already."""
        if self.response is not None:
            return False
        self.response = response
        if isinstance(response.body, Stream):
            stream, push, close = response.body, response.body.push, response.body.close

            def told(part: bytes) -> None:
                self._loop.answered(self.call)  # every part is a message that somebody has to read
                push(part)

            def closed(state: str = "done") -> None:
                if state == "cut" and stream.state == "open":
                    self._loop.answered(self.call)
                close(state)

            stream.push, stream.close = told, closed  # type: ignore[method-assign]
        else:
            self._loop.answered(self.call)
        self._ready.set()
        return True

    def wait(self, seconds: float) -> bool:
        """Whether it is there, after so many real seconds at the latest."""
        return self._ready.wait(seconds)

    def cut(self) -> None:
        """The process that would have answered is gone."""
        if self.response is None:
            stream = Stream("")
            self.set(Response(0, stream))
            stream.close("cut")
        elif isinstance(self.response.body, Stream):
            self.response.body.close("cut")


def _has_left(connection: socket.socket) -> bool:
    """The caller has closed its side. Whoever only stops sending (a half-closed connection) counts as gone as well.

    What a caller sends after its request is thrown away. Nobody would read it, and it would lie in front of the news that
    the caller has left."""
    try:
        look = select.poll()  # select() cannot look at the 1,024th open file and those after it
        look.register(connection, select.POLLIN)
        return bool(look.poll(0)) and connection.recv(65_536) == b""
    except (OSError, ValueError):
        return True


class _Patient(io.RawIOBase):
    """The bytes of one request, as long as they come before the deadline."""

    def __init__(self, connection: socket.socket, seconds: float) -> None:
        self._connection, self._end = connection, time.monotonic() + seconds

    def readable(self) -> bool:
        return True

    def readinto(self, buffer: Any) -> int:
        """Wait for some bytes. TimeoutError if none come for :data:`SILENCE` seconds, or when the time is over."""
        left = self._end - time.monotonic()
        if left <= 0:
            raise TimeoutError("the request takes too long")
        self._connection.settimeout(min(SILENCE, left))
        return self._connection.recv_into(buffer)


def _drain(connection: socket.socket) -> int:
    """The answer is out. Read a part of what is still coming, and return how much it was.

    Closing a socket with unread bytes can take the answer back from the client. But a client that never stops, or that
    sends one byte a second, must not hold the thread: a megabyte or two seconds are enough.
    """
    read, end = 0, time.monotonic() + 2.0
    try:
        connection.shutdown(socket.SHUT_WR)
        connection.settimeout(0.5)
        while read < 2**20 and time.monotonic() < end and (part := connection.recv(65_536)):
            read += len(part)
    except OSError:
        pass  # it says nothing more, or it has left
    return read


def _handler(name: str, door: Door, loop: Loop, requests: Requests, everybody: set[_Waiting]) -> type[BaseHTTPRequestHandler]:
    """A handler class for one door (http.server wants a class)."""

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        disable_nagle_algorithm = True
        def setup(self) -> None:
            super().setup()
            self.rfile.close()
            self.rfile = io.BufferedReader(_Patient(self.connection, READING))  # type: ignore[assignment]

        def _serve(self) -> None:
            if self.request_version != "HTTP/0.9":  # that is a path alone, without headers and without a body
                lengths = set(self.headers.get_all("Content-Length", ["0"]))
                logins = max(len(self.headers.get_all(header, [])) for header in ("Authorization", "X-Signature"))
                if self.headers.defects or self.headers.get_payload() or len(lengths) > 1 or logins > 1:
                    # A line without a colon or "Content-Length : 5" hides from the parser that a body follows, of two
                    # lengths one is wrong, and of two logins another program might believe the other one.
                    self._refuse(400, "bad_request")
                    return
            length = self.headers.get("Content-Length", "0")
            if "Transfer-Encoding" in self.headers:
                self._refuse(411, "length_required")  # a body in chunks would be read as no body at all
                return
            if not (length.isascii() and length.isdecimal()):
                self._refuse(400, "bad_request")
                return
            if len(length) > 9 or int(length) > (MAX_BODY if name in ("gateway", "admin") else MAX_WORK):
                self._refuse(413, "body_too_large")
                return
            body = self.rfile.read(int(length))
            if len(body) < int(length):
                return  # the client has left in the middle of its own request
            self.connection.settimeout(SILENCE)  # from here on this is how long the client may not read
            request = Request(self.command, self.path, {k.lower(): v for k, v in self.headers.items()}, body)
            call = request.headers.get("x-call", "")
            if name in ("gateway", "admin") and not call.startswith("client-"):
                call = ""  # the numbers of the calls between services are not for customers to use
            self._answer(request, call)

        def _answer(self, request: Request, call: str) -> None:
            waiting = _Waiting(loop, call)

            def respond(response: Response) -> None:
                if waiting.set(response):
                    # Counted before it is sent: whoever has the answer finds it on /metrics.
                    requests.count(name, response.status)

            hang_up: Any = None
            wrong: Exception | None = None
            try:
                door.prepare(request)  # before anybody has to wait for it
            except Exception as mistake:
                wrong = mistake
            with loop.lock:
                everybody.add(waiting)
                try:
                    if wrong is not None:
                        raise wrong
                    hang_up = door.handle(request, respond)
                except Exception:  # a mistake in the code must not leave a customer without an answer
                    LOG.exception("%s %s", request.method, request.path)
                    respond(Response(500, {"error": "internal"}))
                loop.arrived(call)
            begun = time.monotonic()
            try:
                while not waiting.wait(GLANCE):
                    if _has_left(self.connection):
                        raise ConnectionAbortedError
                    if isinstance(hang_up, Pending) and time.monotonic() - begun > HEARTBEAT:
                        begun = math.inf  # once
                        with loop.lock:
                            hang_up.begin()  # a stream begins now, without a word. An answer in one piece has to wait
                self._send(waiting.response)  # type: ignore[arg-type]
            except OSError:  # the caller has left, or does not read
                with loop.lock:
                    if waiting.response is None:
                        requests.count(name, 499)
                    if hang_up is not None:
                        hang_up()
            finally:
                self.close_connection = True
                with loop.lock:
                    everybody.discard(waiting)
                    loop.over(call)

        do_GET = do_POST = _serve

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server refuses by itself, like another method, is answered in JSON and counted as well."""
            if self.request_version == "HTTP/0.9":  # the first line was not understood; send a full answer all the same
                self.request_version = self.protocol_version
            self._refuse(code, "not_supported" if code == 501 else "bad_request")

        def _refuse(self, status: int, error: str) -> None:
            requests.count(name, status)
            try:
                self.connection.settimeout(SILENCE)
                self._send(Response(status, {"error": error}))
            except OSError:
                self.close_connection = True
            _drain(self.connection)

        def _send(self, response: Response) -> None:
            self.close_connection = True
            if isinstance(response.body, Stream):
                self._send_stream(response, response.body)
                return
            text = isinstance(response.body, str)
            data = response.body.encode() if text else (json.dumps(response.body) + "\n").encode()
            self._head(response, "text/plain; version=0.0.4" if text else "application/json", {"Content-Length": str(len(data))})
            if self.command != "HEAD":
                self.wfile.write(data)

        def _head(self, response: Response, kind: str, more: Mapping[str, str]) -> None:
            self.send_response(response.status)
            for header, value in {"Content-Type": kind, "Connection": "close", **more, **response.headers}.items():
                self.send_header(header, value)
            self.end_headers()

        def _send_stream(self, response: Response, stream: Stream) -> None:
            # HTTP/1.0 knows no chunks. There the end of the connection is the end of the answer.
            chunks = self.request_version == "HTTP/1.1"
            if response.status:
                self._head(response, stream.kind, {"Transfer-Encoding": "chunked"} if chunks else {})
            wrote = looked = time.monotonic()
            while True:
                parts, state = stream.take(GLANCE)
                if not parts and state == "open" and time.monotonic() - wrote > HEARTBEAT:
                    parts = STILL_HERE[stream.kind]
                if parts:
                    self.wfile.write(b"%x\r\n%b\r\n" % (len(parts), parts) if chunks else parts)
                    wrote = time.monotonic()
                if state == "cut":
                    # A process that dies does not finish its sentence: the last chunk says 64 bytes, and 4 come.
                    if chunks and response.status:
                        self.wfile.write(b'40\r\n{"n"')
                    return
                if state == "done":
                    if chunks:
                        self.wfile.write(b"0\r\n\r\n")
                    return
                if not parts or time.monotonic() - looked > GLANCE:  # somebody may leave while word comes after word
                    looked = time.monotonic()
                    if _has_left(self.connection):
                        raise ConnectionAbortedError

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002 - the name is fixed by http.server
            """Silent. The gateway writes one line for each answer, without the prompt."""

    return Handler


# -- the callers -------------------------------------------------------------------------------------------------
class _Exchange:
    """One call to another service, on a thread and a connection of its own."""

    def __init__(self, link: Link, path: str, body: Callable[[], bytes], patience: float, line: Callable[[Any], bool],
                 cut: Callable[[], None]) -> None:
        """``body`` writes the request, on the new thread, because a long one takes its time. ``line`` gets each line of the
        answer and says whether it was the last one. ``cut`` is called if there is none."""
        self.link, self.path, self.body, self.patience, self.line, self.cut = link, path, body, patience, line, cut
        self.number = f"{link.to}-{next(link.numbers)}"
        self.known: End | None = None  # what the other side has said about the work before its end
        self._given_up = False
        self._socket: socket.socket | None = None
        link.loop.sent(self.number)
        try:
            threading.Thread(target=self._run, name=f"call {self.number}", daemon=True).start()
        except RuntimeError:  # there are too many already
            link.loop.finished(self.number)
            raise

    def _run(self) -> None:
        link, loop = self.link, self.link.loop
        connection = http.client.HTTPConnection("127.0.0.1", link.port, timeout=self.patience)
        ended = False
        try:
            connection.connect()
            self._socket = connection.sock
            if not self._given_up:
                body = self.body()
                with loop.lock:
                    now = loop.now
                connection.request("POST", self.path, body, {"X-Signature": sign_call(link.key, link.to, self.path, body, now),
                                                             "X-Call": self.number})
                response = connection.getresponse()
                # A line without its end is a part of a sentence, and nobody can say what the rest would have been.
                while response.status == 200 and not ended and (line := response.readline()).endswith(b"\n"):
                    ended = line != b"\n" and self._heard(json.loads(line))
        except (OSError, http.client.HTTPException, ValueError):
            pass  # what matters is only that there was no end
        except Exception:  # a mistake in the code. Without an end the request would stay inside, and its tokens taken
            LOG.exception("the call %s", self.number)
        finally:
            connection.close()
        with loop.lock:
            if loop.finished(self.number) and not ended:
                self.cut()

    def _heard(self, data: Any) -> bool:
        loop = self.link.loop
        # One step under one lock: nobody may see the message read and its effect not there yet.
        with loop.lock:
            if "about" in data:
                self.known = end_from_json(data["about"])
            last = self._given_up or self.line(data)
            loop.received(self.number)
            return last

    def hang_up(self) -> End | None:
        """Give up. The other side notices that the connection is gone."""
        self._given_up = True
        self.link.loop.left(self.number)
        if self._socket is not None:
            try:
                self._socket.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass  # the end came at the same moment
        return self.known


class Link:
    """The way to one service: its address, the key to sign with, and how long it may stay silent."""

    def __init__(self, to: str, path: str, loop: Loop, key: bytes, port: int) -> None:
        """Nothing is sent yet."""
        self.to, self.path, self.loop, self.key, self.port = to, path, loop, key, port
        #: In real seconds, for work and for reports. They catch a peer that has accepted the call and never says anything.
        self.patience, self.report_patience = PATIENCE, REPORT_PATIENCE
        self.numbers = itertools.count(1)

    def send(self, work: Work, listener: Listener) -> Hangup:
        """See :class:`~serving.work.Client`."""
        def line(data: Any) -> bool:
            if "end" in data:
                listener.ended(end_from_json(data["end"]))
                return True
            listener.words(data["n"], data["words"])
            return False

        def body() -> bytes:
            # Letters as they are. Written as \u0928, a prompt in Hindi would be twice as long as the one that was let in.
            return json.dumps(work_to_json(work), ensure_ascii=False).encode()

        return _Exchange(self, self.path, body, self.patience, line, lambda: listener.ended(End("lost"))).hang_up

    def ask(self, done: Callable[[Report | None], None]) -> None:
        """See :class:`~serving.router.ServerClient`."""
        def line(data: Any) -> bool:
            # A field that only the next version of a server knows is no reason to take the server out.
            known = {name: value for name, value in data.items() if name in Report.__dataclass_fields__}
            done(Report(**{**known, "blocks": frozenset(data["blocks"])}))
            return True

        _Exchange(self, "/report", bytes, self.report_patience, line, lambda: done(None))

    def look(self) -> None:
        """None: what a server would say now cannot be known over a network."""


def random_id() -> str:
    """The name of a request. It says nothing about how many there are, and no process gives the name of another one."""
    return f"r-{secrets.token_hex(8)}"


class LiveSystem:
    """Everything in one process and on real ports. Time is the loop's: a test moves it, ``make run`` lets it run."""

    def __init__(self, settings: Settings, keys: Keys, port: int = 0, lab: bool = False, beginnings: Mapping[str, str] = BEGINNINGS,
                 now: float = 0.0, ids: Callable[[], str] | None = None) -> None:
        """Start all servers. ``lab`` opens the calls that break something on purpose. ``now`` is the time at which the clock
        starts, and ``ids`` makes the names of the requests; without it they are random."""
        if not settings.routing.age:
            raise ValueError("over a network the router needs reports: routing.age has to be above 0")
        self.settings, self.keys = settings, keys
        self.loop = Loop(now)
        self.requests = Requests()
        self.ports: dict[str, Server] = {}
        self.router = Router(self.loop, settings.model.name, settings.routing, settings.small.name)
        self._open("router", RouterDoor(self.router, keys))
        self.usage = UsageLog(UsageStore())
        link = Link("router", "/ask", self.loop, keys.hop, self.ports["router"].port)
        self.gateway = Gateway(self.loop, settings, link, self.usage, ids or random_id)
        self.loop.after(FLUSH, self._flush)
        self.weights = WeightsStore(self.loop)
        self.fleet = Fleet(self.loop, self.router, settings.batching, self.weights, self._server_opens, self._server_closes)
        self.autoscaler = Autoscaler(self.loop, settings.scaling, settings.model, self.gateway, self.router, self.fleet)
        with self.loop.lock:
            for model, n in ((settings.model, settings.servers), (settings.small, settings.small_servers)):
                for _ in range(n):
                    self.fleet.order(model, at_once=True)
        self.admin = AdminDoor(self, lab)
        self.back = self._open("admin", self.admin)
        self.front = self._open("gateway", CustomerDoor(self.gateway, keys, self.metrics, beginnings), port)

    def _flush(self) -> None:
        """Lines of the usage log that wait for their store go out as soon as it is back, also if nobody asks anything."""
        self.loop.after(FLUSH, self._flush)
        self.usage.flush()

    def _open(self, name: str, door: Door, port: int = 0, service: str = "") -> Server:
        self.ports[name] = Server(name, door, self.loop, self.requests, port, service)
        return self.ports[name]

    def _server_opens(self, server: ModelServer) -> Link:
        opened = self._open(server.name, ModelDoor(server, self.keys), service=server.model.name)
        return Link(server.name, "/write", self.loop, self.keys.hop, opened.port)

    def _server_closes(self, name: str) -> None:
        server = self.ports.pop(name, None)  # a server that was killed is closed already
        if server is not None:
            server.close()

    def now(self) -> float:
        """The time of the loop."""
        with self.loop.lock:
            return self.loop.now

    def metrics(self) -> str:
        """The Prometheus text for all services."""
        return expose(self, self.requests)

    def close(self) -> None:
        """Close all doors, the front one first. Whoever has a :class:`~serving.loop.RealTime` stops that before."""
        for name in ["gateway", "admin", *[n for n in list(self.ports) if n not in ("gateway", "admin", "router")], "router"]:
            self._server_closes(name)  # a server may be retired at the same moment

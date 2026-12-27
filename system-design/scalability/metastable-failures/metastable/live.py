"""The same shop with HTTP between its parts: four servers on loopback ports, a guard, and the operators' door.

A handler thread takes the lock of the loop, hands the request to its door, and then waits. It waits as long
as the work waits, just like a connection in a real server. A caller that gives up closes its connection, and
the server on the other side does not notice. That is not laziness: it is what makes a server work for nobody.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import itertools
import json
import logging
import socket
import threading
import time
from collections.abc import Callable
from dataclasses import asdict
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

from metastable.admin import AdminDoor
from metastable.database import Database, Row
from metastable.doors import MAX_BODY, CustomerDoor, GatewayControl, PriceDoor, Problem, Request, Response, ShopDoor
from metastable.gateway import Gateway
from metastable.guard import Guard, Plan
from metastable.keys import Keys, sign_call
from metastable.levers import Levers, StaleTerm, Unreachable
from metastable.loop import Loop
from metastable.metrics import Requests, expose
from metastable.price_service import Answer, PriceCall, PriceService
from metastable.settings import Settings
from metastable.shop_service import Page, PageCall, ShopService
from metastable.sim.people import People
from metastable.store import Notebook

LOG = logging.getLogger("metastable")

#: After so many real seconds without a word from the other side, a thread stops waiting for the rest of a request.
SILENCE = 10.0


class Server:
    """One door behind one port on 127.0.0.1."""

    def __init__(self, name: str, door: Any, loop: Loop, requests: Requests, port: int = 0) -> None:
        """``port`` 0 takes a free one. The server answers from now on."""
        self._parked: set[_Parked] = set()
        self._http = ThreadingHTTPServer(("127.0.0.1", port), _handler(name, door, loop, requests, self._parked))
        self._http.daemon_threads = True
        self.port = self._http.server_address[1]
        self._loop = loop
        self._thread = threading.Thread(target=self._http.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
        self._thread.start()

    def close(self) -> None:
        """Stop listening, and let go of everybody who still waits."""
        self._http.shutdown()
        self._http.server_close()
        self._thread.join()
        with self._loop.lock:
            for parked in list(self._parked):
                self._loop.answered(parked.call)
                parked.set(Response(503, {"error": "closing"}))


class _Parked:
    """A request whose thread waits for the answer. The first answer counts."""

    def __init__(self, call: str) -> None:
        self.call = call
        self._ready = threading.Event()
        self.response: Response | None = None

    def set(self, response: Response) -> None:
        if self.response is None:
            self.response = response
            self._ready.set()

    def wait(self) -> Response:
        self._ready.wait()
        assert self.response is not None
        return self.response


def _drain(connection: socket.socket) -> int:
    """The answer is out. Read a part of what is still coming, and return how much it was.

    Closing a socket with unread bytes can take the answer back from the client. But a client that never stops, or
    that sends one byte a second, must not hold the thread: 64 KB or two seconds are enough.
    """
    read, end = 0, time.monotonic() + 2.0
    try:
        connection.shutdown(socket.SHUT_WR)
        connection.settimeout(0.5)
        while read < 16 * MAX_BODY and time.monotonic() < end and (part := connection.recv(4096)):
            read += len(part)
    except OSError:
        pass  # it says nothing more, or it has left
    return read


def _handler(name: str, door: Any, loop: Loop, requests: Requests, parked: set[_Parked]) -> type[BaseHTTPRequestHandler]:
    """A handler class for one door (http.server wants a class)."""

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        disable_nagle_algorithm = True
        timeout = SILENCE  # http.server closes a connection whose client says nothing for so long

        def _serve(self) -> None:
            if self.request_version != "HTTP/0.9":  # that is a path alone, without headers and without a body
                lengths = set(self.headers.get_all("Content-Length", ["0"]))
                if self.headers.defects or self.headers.get_payload() or len(lengths) > 1:
                    # A line without a colon or "Content-Length : 5" hides from the parser that a body follows, and of
                    # two lengths one is wrong. Read on, and three pieces in the body become a checkout of one.
                    self._refuse(400, "bad_request")
                    return
            length = self.headers.get("Content-Length", "0")
            if "Transfer-Encoding" in self.headers:
                self._refuse(411, "length_required")  # a body in chunks would be read as no body at all
                return
            if not length.isdecimal() or len(length) > 9 or int(length) > MAX_BODY:
                self._refuse(413, "body_too_large")
                return
            request = Request(self.command, self.path, {k.lower(): v for k, v in self.headers.items()},
                              self.rfile.read(int(length)))
            call = request.headers.get("x-call", "")
            if name == "gateway" and not call.startswith("client-"):
                call = ""  # the numbers of the calls between services are not for customers to use
            waits = _Parked(call)

            def respond(response: Response) -> None:
                loop.answered(call)
                # Counted before it is sent: whoever has the answer finds it on /metrics.
                requests.count(name, response.status)
                waits.set(response)

            with loop.lock:
                parked.add(waits)
                began = loop.now
                try:
                    door.handle(request, respond)
                except Exception:  # a mistake in the code must not leave a customer without an answer
                    LOG.exception("%s %s", request.method, request.path)
                    respond(Response(500, {"error": "internal"}))
                loop.arrived(call)
            response = waits.wait()
            with loop.lock:
                parked.discard(waits)
                took = loop.now - began
            if name == "gateway":
                LOG.info(json.dumps({"service": name, "request": response.headers.get("X-Request-Id"),
                                     "method": request.method, "path": request.path, "status": response.status,
                                     "reason": response.body.get("error") if isinstance(response.body, dict) else None,
                                     "seconds": round(took, 3)}))
            self._send(response)

        do_GET = do_POST = _serve

        def send_error(self, code: int, message: str | None = None, explain: str | None = None) -> None:
            """What http.server refuses by itself, like another method, is answered in JSON and counted as well."""
            if self.request_version == "HTTP/0.9":  # the first line was not understood; send a full answer all the same
                self.request_version = self.protocol_version
            self._refuse(code, "not_supported" if code == 501 else "bad_request")

        def _refuse(self, status: int, error: str) -> None:
            requests.count(name, status)
            self._send(Response(status, {"error": error}))
            _drain(self.connection)

        def _send(self, response: Response) -> None:
            text = isinstance(response.body, str)
            data = response.body.encode() if text else json.dumps(response.body).encode()
            self.close_connection = True
            try:
                self.send_response(response.status)
                self.send_header("Content-Type", "text/plain; version=0.0.4" if text else "application/json")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Connection", "close")
                for header, value in response.headers.items():
                    self.send_header(header, value)
                self.end_headers()
                if self.command != "HEAD":
                    self.wfile.write(data)
            except OSError:
                pass  # the caller has left; the work was for nobody

        def log_message(self, format: str, *args: Any) -> None:  # noqa: A002 - the name is fixed by http.server
            """Silent: the JSON line above replaces it."""

    return Handler


class _Exchange:
    """One call to another service on a thread and a connection of its own."""

    def __init__(self, link: Link, number: str, path: str, body: bytes, done: Callable[[Any], None]) -> None:
        self._link, self._number, self._path, self._body, self._done = link, number, path, body, done
        self._connection: http.client.HTTPConnection | None = None
        link.loop.sent(number)
        threading.Thread(target=self._run, name=f"call {number}", daemon=True).start()

    def _run(self) -> None:
        link = self._link
        try:
            answer = link.exchange(self._path, self._body, self._number, self._keep)
        except (OSError, http.client.HTTPException, ValueError, Unreachable):
            answer = None
        # One step under one lock: nobody may see the call finished and its effect not there yet.
        with link.loop.lock:
            if link.loop.finished(self._number):
                self._done(answer)

    def _keep(self, connection: http.client.HTTPConnection) -> None:
        self._connection = connection

    def hang_up(self) -> None:
        """Give up. The other side goes on with its work and will write into a closed connection."""
        self._link.loop.finished(self._number)
        sock = getattr(self._connection, "sock", None)  # read once: the other thread sets it to None when it closes
        if sock is not None:
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass  # the answer came at the same moment


class Link:
    """The way to one service: its address, the key to sign with, and how long a socket may stay silent."""

    def __init__(self, to: str, loop: Loop, key: bytes, port: int, patience: float = 60.0) -> None:
        """``patience`` is in real seconds and only catches a dead peer; the services have their own timeouts."""
        self.to, self.loop, self.key, self.port, self.patience = to, loop, key, port, patience
        self._numbers = itertools.count(1)

    def exchange(self, path: str, body: bytes, number: str = "",
                 keep: Callable[[http.client.HTTPConnection], None] = lambda connection: None) -> Any:
        """One signed POST. The decoded answer, or an exception."""
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=self.patience)
        try:
            connection.connect()
            keep(connection)
            with self.loop.lock:
                now = self.loop.now
            connection.request("POST", path, body, {"X-Signature": sign_call(self.key, self.to, path, body, now),
                                                    "X-Call": number, "Content-Type": "application/json"})
            response = connection.getresponse()
            data = json.loads(response.read())
        finally:
            connection.close()
        if response.status == 409:
            raise StaleTerm(data["message"])
        if response.status != 200:
            raise Unreachable(f"{self.to} answered {response.status}")
        return data

    def send(self, path: str, message: Any, done: Callable[[Any], None]) -> Callable[[], None]:
        """Send ``message`` in the background; ``done`` gets the answer, or None. Returns how to hang up."""
        number = f"{self.to}-{next(self._numbers)}"
        return _Exchange(self, number, path, json.dumps(asdict(message)).encode(), done).hang_up


class PriceLink(Link):
    """:class:`~metastable.shop_service.PriceClient` over HTTP."""

    def send(self, call: PriceCall, reply: Callable[[Answer], None]) -> Callable[[], None]:  # type: ignore[override]
        """See :class:`~metastable.shop_service.PriceClient`."""
        def done(data: Any) -> None:
            reply(Answer("down") if data is None else
                  Answer(data["status"], Row(**data["row"]) if data["row"] else None, data["old"]))

        return super().send("/prices", call, done)


class ShopLink(Link):
    """:class:`~metastable.gateway.ShopClient` over HTTP."""

    def send(self, call: PageCall, reply: Callable[[Page], None]) -> Callable[[], None]:  # type: ignore[override]
        """See :class:`~metastable.gateway.ShopClient`."""
        def done(data: Any) -> None:
            reply(Page("down", call.customer, call.product) if data is None else Page(**data))

        return super().send("/pages", call, done)


class HttpFleet:
    """:class:`~metastable.levers.Fleet` over HTTP. Every order is signed with the control key."""

    def __init__(self, links: dict[str, Link]) -> None:
        """Links to ``gateway``, ``shop`` and ``price``."""
        self._links = links
        self._numbers = itertools.count(1)  # each order has one of its own, so that a recorded one is worth nothing

    def _order(self, to: str, what: str, **order: Any) -> Any:
        return self._ask(to, what, number=next(self._numbers), **order)["done"]

    def _ask(self, to: str, what: str, **order: Any) -> Any:
        try:
            return self._links[to].exchange(f"/control/{what}", json.dumps(order).encode())
        except (OSError, http.client.HTTPException, ValueError) as error:
            raise Unreachable(f"{to}: {error}") from None

    def read(self) -> dict[str, dict[str, Any]]:
        """See :class:`~metastable.levers.Fleet`."""
        return {"gateway": self._ask("gateway", "stats"), "shop": self._ask("shop", "stats"), **self._ask("price", "stats")}

    def apply(self, term: int, levers: Levers) -> None:
        """See :class:`~metastable.levers.Fleet`."""
        self.set_limit(term, levers.limit)
        self.set_retries(term, levers.retries)

    def set_limit(self, term: int, limit: float | None) -> None:
        """See :class:`~metastable.levers.Fleet`."""
        self._order("gateway", "limit", term=term, limit=limit)

    def set_retries(self, term: int, on: bool) -> None:
        """See :class:`~metastable.levers.Fleet`."""
        self._order("shop", "retries", term=term, on=on)

    def empty(self, term: int) -> int:
        """See :class:`~metastable.levers.Fleet`."""
        return self._order("shop", "empty", term=term) + self._order("price", "empty", term=term)

    def warm(self, term: int, popular: int, lanes: int) -> int:
        """See :class:`~metastable.levers.Fleet`."""
        return self._order("price", "warm", term=term, popular=popular, lanes=lanes)

    def set_price(self, term: int, product: str, price_cents: int) -> Any:
        """A new price, for the operators. None if there is no such product."""
        return self._order("price", "price", term=term, product=product, price_cents=price_cents)


class LiveShop:
    """Everything in one process and on real ports. Time is the loop's: a test moves it, ``make run`` lets it run."""

    def __init__(self, settings: Settings, keys: Keys, port: int = 0, plan: Plan = Plan(), reloads: float = 1.0,
                 lab: bool = False, patience: float = 60.0) -> None:
        """Start all servers and one guard. ``lab`` opens the calls that break something on purpose. ``patience`` is how
        many real seconds the guard and the operators wait for the answer of a service."""
        self.settings, self.keys, self.plan, self.reloads = settings, keys, plan, reloads
        self.loop = Loop()
        self.requests = Requests()
        self.servers: list[Server] = []
        self.database = Database(self.loop, settings)
        self.prices = PriceService(self.loop, settings, self.database)
        price = self._open("price", PriceDoor(self.prices, keys))
        self.service = ShopService(self.loop, settings, PriceLink("price", self.loop, keys.hop, price.port))
        shop = self._open("shop", ShopDoor(self.service, keys))
        self.gateway = Gateway(self.loop, settings, ShopLink("shop", self.loop, keys.hop, shop.port))
        control = self._open("gateway-control", GatewayControl(self.gateway, keys))
        self.front = self._open("gateway", CustomerDoor(self.gateway, keys, self.metrics), port)
        ports = {"gateway": control.port, "shop": shop.port, "price": price.port}
        self.fleet = HttpFleet({name: Link(name, self.loop, keys.control, p, patience) for name, p in ports.items()})
        self.notebook = Notebook()
        self.guards = [self.new_guard("guard-1")]
        self.people = People(self, 0.0, reloads=round(reloads) - 1, keep=60)
        self.admin = AdminDoor(self.guards[0], keys, self._lab() if lab else None, self.fleet.set_price)
        self.back = Server("admin", self.admin, Loop(), self.requests)
        self.servers.append(self.back)

    def _open(self, name: str, door: Any, port: int = 0) -> Server:
        server = Server(name, door, self.loop, self.requests, port)
        self.servers.append(server)
        return server

    def new_guard(self, name: str) -> Guard:
        """Another guard with the same notebook."""
        return Guard(name, self.settings, self.fleet, self.notebook, self.now, self.plan, self.reloads)

    def now(self) -> float:
        """The time of the loop."""
        with self.loop.lock:
            return self.loop.now

    def metrics(self) -> str:
        """The Prometheus text for all services."""
        return expose(self, self.requests)

    def _lab(self) -> dict[str, Callable[..., Any]]:
        stations = {"price": self.prices.station, "database": self.database.station}
        latest = dict.fromkeys(stations, 0)  # the number of the last shock at each station

        def shock(depth: float = 1.0, seconds: float = 5.0, flush: float = 0.0, where: str = "price") -> Any:
            # Everything is checked before anything is changed. NaN is above and below nothing, so it is refused too.
            if not (0 <= depth <= 1 and 0 <= flush <= 1 and 0 <= seconds <= 600 and where in (*stations, "both")):
                raise Problem(400, "bad_request", "depth and flush are from 0 to 1, seconds from 0 to 600, where is price, database or both")
            with self.loop.lock:
                self.prices.cache.flush(flush)
                if flush and not depth:  # only the cache: whatever is stopped stays stopped
                    return {"where": where, "depth": depth, "seconds": seconds, "flush": flush}
                for name in stations if where == "both" else (where,):
                    latest[name] += 1
                    stations[name].take_workers(depth)
                    self.loop.after(seconds, over, name, latest[name])
            return {"where": where, "depth": depth, "seconds": seconds, "flush": flush}

        def over(name: str, number: int) -> None:
            if number == latest[name]:  # the end of a shock must not end the one that came after it
                stations[name].take_workers(0.0)

        def people(per_second: float = 0.0) -> Any:
            if not 0 <= per_second <= 200:
                raise Problem(400, "bad_request", "per_second is from 0 to 200")
            with self.loop.lock:
                self.people.set_rate(per_second)
            return {"per_second": self.people.rate}

        return {"shock": shock, "people": people}

    def close(self) -> None:
        """Close all doors, the front one first."""
        for server in reversed(self.servers):
            server.close()

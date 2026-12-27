"""Integration: the services over real HTTP on localhost, one request at a time and many at once.

Author: Animesh Kumar Dubey
"""

import http.client
import json
import socket
import threading

import pytest

from metastable import live
from metastable.levers import Levers, StaleTerm, Unreachable
from metastable.loadtest import call
from metastable.loop import Loop
from metastable.metrics import parse
from tests.integration.conftest import SMALL, wait_for

pytestmark = pytest.mark.integration


class Client(threading.Thread):
    """One request on a thread. The test moves the clock while it waits."""

    def __init__(self, stage, method, path, customer="mia", body=None, **headers):
        super().__init__(daemon=True)
        self.answer = None
        Client.count = getattr(Client, "count", 0) + 1
        self._number = f"client-t{Client.count}"
        self._ask = lambda: stage.ask(method, path, customer, body, **{**headers, "X-Call": self._number})
        self._loop = stage.shop.loop
        self._loop.sent(self._number)
        self.start()

    def run(self):
        self.answer = self._ask()
        self._loop.finished(self._number)

    def result(self):
        self.join(30)
        return self.answer


def test_a_page_goes_through_all_services_and_back(stage):
    s = stage()
    page = Client(s, "GET", "/products/p-007")
    s.go(1)
    status, headers, body = page.result()
    assert status == 200 and headers["x-request-id"] == "r-000001"
    assert body == {"product": "p-007", "customer": "mia", "price_cents": 1_049, "stock": 27, "old_price": False}
    metrics = parse(s.ask("GET", "/metrics", None)[2])
    assert metrics['pages_total{result="ok"}'] == 1 and metrics['http_requests_total{service="price",status="200"}'] >= 1
    assert metrics['cache_lookups_total{result="miss"}'] == 1 and metrics["gateway_limit"] == -1


def test_a_client_cannot_give_itself_more_time_or_more_attempts(stage):
    s = stage()
    s.shop.prices.station.take_workers(1.0)
    page = Client(s, "GET", "/products/p-007", **{"X-Attempt": "-20", "X-Deadline": "3600", "X-Retries": "99"})
    s.go(3)
    assert page.result()[0] == 504 and s.shop.service.count["attempts"] == 3
    s.shop.prices.station.take_workers(0.0)
    s.go(1)
    assert s.shop.prices.station.stats.done == 3  # all three were done, for nobody
    wait_for(lambda: not [t for t in threading.enumerate() if t.name.startswith("call price")])
    assert s.shop.service.count["late_answers"] == 0  # it had hung up, so not even an answer comes back


def test_logins_products_and_bodies(stage):
    s = stage()
    assert s.ask("GET", "/products/p-007", None)[0] == 401
    assert s.ask("GET", "/nothing", None)[::2] == (404, {"error": "no_such_page"})
    assert s.ask("POST", "/products/p-007/checkout", body={"quantity": 0})[0] == 400
    assert s.ask("POST", "/products/p-007/checkout", body={"x": "y" * 5_000})[::2] == (413, {"error": "body_too_large"})
    assert s.ask("GET", "/health", None)[2] == {"status": "ok"}
    missing = Client(s, "GET", "/products/p-900")
    s.go(1)
    assert missing.result()[0] == 404


@pytest.mark.parametrize("length", ["x", "-1", "1e3"])
def test_a_length_that_is_not_a_number_is_refused(stage, length):
    connection = http.client.HTTPConnection("127.0.0.1", stage().shop.front.port, timeout=30)
    connection.putrequest("POST", "/products/p-007/checkout")
    connection.putheader("Content-Length", length)
    connection.endheaders()
    assert connection.getresponse().status == 413
    connection.close()


def raw(port, data):
    """What comes back for these bytes until the other side closes: status, body."""
    with socket.create_connection(("127.0.0.1", port), timeout=30) as connection:
        connection.sendall(data)
        answer = b""
        while part := connection.recv(65_536):
            answer += part
    head, _, body = answer.partition(b"\r\n\r\n")
    return (int(head.split()[1]) if head else None), body


def test_a_body_that_is_too_large_is_refused_before_it_has_come(stage):
    port = stage().shop.front.port
    begin = b"POST /products/p-007/checkout HTTP/1.1\r\nHost: x\r\n"
    for length in (b"5000", b"9" * 5_000):  # neither of them ever sends a byte of it
        assert raw(port, begin + b"Content-Length: " + length + b"\r\n\r\n") == (413, b'{"error": "body_too_large"}')
    chunks = begin + b'Transfer-Encoding: chunked\r\n\r\nf\r\n{"quantity": 3}\r\n0\r\n\r\n'
    assert raw(port, chunks) == (411, b'{"error": "length_required"}')  # and not a checkout of one piece


@pytest.mark.parametrize("lines", [b"no colon\r\nContent-Length: 14", b"Content-Length : 14",
                                   b"X: a\r\rX: b\r\nContent-Length: 14", b"Content-Length: 2\r\nContent-Length: 14"],
                         ids=["line without a colon", "space before the colon", "bare carriage returns", "two lengths"])
def test_a_request_whose_length_is_hidden_or_said_twice_is_refused(stage, lines):
    s = stage()
    port = s.shop.front.port
    for begin in (b"GET /health", b"POST /products/p-007/checkout"):  # without a length a checkout is one of one piece
        data = begin + b" HTTP/1.1\r\nHost: x\r\n" + lines + b'\r\n\r\n{"quantity":3}'
        assert raw(port, data) == (400, b'{"error": "bad_request"}')
    assert parse(s.ask("GET", "/metrics", None)[2])['http_requests_total{service="gateway",status="400"}'] == 2


def test_a_path_without_a_version_gets_the_bare_body(stage):
    """HTTP/0.9: no headers in either direction, so there is also none to look into."""
    with socket.create_connection(("127.0.0.1", stage().shop.front.port), timeout=30) as connection:
        connection.sendall(b"GET /health\r\n\r\n")
        assert connection.makefile("rb").read() == b'{"status": "ok"}'


def test_what_the_server_itself_refuses_is_json_and_counted(stage):
    s = stage()
    port = s.shop.front.port
    for method in (b"PUT", b"DELETE"):
        assert raw(port, method + b" /products/p-007 HTTP/1.1\r\nHost: x\r\nContent-Length: 2\r\n\r\n{}") == (501, b'{"error": "not_supported"}')
    assert raw(port, b"HEAD /health HTTP/1.1\r\nHost: x\r\n\r\n") == (501, b"")
    assert raw(port, b"what is this, please\r\n\r\n") == (400, b'{"error": "bad_request"}')
    metrics = parse(s.ask("GET", "/metrics", None)[2])
    assert metrics['http_requests_total{service="gateway",status="501"}'] == 3 and metrics['http_requests_total{service="gateway",status="400"}'] == 1


def test_a_client_that_says_nothing_does_not_hold_a_thread_for_ever(stage, monkeypatch):
    monkeypatch.setattr(live, "SILENCE", 0.05)
    port = stage().shop.front.port
    for beginning in (b"", b"GET /health HT", b"POST /products/p-007/checkout HTTP/1.1\r\nHost: x\r\nContent-Length: 9\r\n\r\n{"):
        assert raw(port, beginning) == (None, b"")


def test_a_client_that_never_stops_is_read_only_for_a_while(monkeypatch):
    class Endless:
        size, asked = 4_096, 0

        def shutdown(self, how):
            pass

        settimeout = shutdown

        def recv(self, most):
            self.asked += 1
            assert self.asked < 1_000, "it is read for ever"
            return b"x" * min(most, self.size)

    assert live._drain(Endless()) == 64 * 1024
    clock = iter(range(1_000))
    monkeypatch.setattr(live.time, "monotonic", lambda: next(clock))
    slow = Endless()
    slow.size = 1
    assert live._drain(slow) <= 2  # one byte a second
    quiet = Endless()
    monkeypatch.setattr(quiet, "recv", lambda most: socket.socket().recv(most))  # an OSError: it is not even connected
    assert live._drain(quiet) == 0


def test_hanging_up_while_the_answer_arrives():
    """The other thread sets the socket to None when it closes, also between two looks at it."""
    class Closing:
        looks = 0

        @property
        def sock(self):
            self.looks += 1
            return socket.socket() if self.looks == 1 else None

    call = live._Exchange.__new__(live._Exchange)
    call._link, call._number, call._connection = live.Link("price", Loop(), b"", 0), "x", Closing()
    call.hang_up()
    assert call._connection.looks == 1


def test_a_customer_cannot_use_the_numbers_of_the_calls_inside(stage):
    s = stage()
    s.shop.loop.sent("shop-1")
    s.ask("GET", "/health", None, **{"X-Call": "shop-1"})
    with pytest.raises(TimeoutError):
        s.shop.loop.settle(limit=0.01)
    s.shop.loop.finished("shop-1")


def test_the_doors_inside_want_a_signature(stage):
    s = stage()
    for server in s.shop.servers[:3]:
        for path in ("/prices", "/pages", "/control/stats", "/control/limit"):
            assert call(server.port, "POST", path, body={"term": 9, "limit": 1})[0] == 401
    assert s.shop.gateway.limit is None


def test_a_mistake_in_the_code_is_an_answer(stage, monkeypatch, caplog):
    s = stage()

    def broken(*args):
        raise RuntimeError("a mistake")

    monkeypatch.setattr(s.shop.gateway, "open", broken)
    assert s.ask("GET", "/products/p-007")[::2] == (500, {"error": "internal"})
    assert "a mistake" in caplog.text


def test_a_price_service_that_is_gone_is_an_answer_too(stage):
    s = stage()
    waiting = Client(s, "GET", "/products/p-007")
    s.shop.loop.settle()
    s.shop.loop.advance(0.01)  # the call sits in the price service now
    s.shop.servers[0].close()
    s.shop.loop.advance(0.01)
    assert waiting.result()[::2] == (503, {"error": "down"})
    late = Client(s, "GET", "/products/p-007")
    s.shop.loop.advance(1.0)
    assert late.result()[2] == {"error": "down"}
    with pytest.raises(Unreachable, match="price"):
        s.shop.fleet.read()
    s.go(1)
    assert s.guards[0].state == "blind" and s.admin("GET", "status", role="viewer")[1]["state"] == "blind"
    s.shop.servers.pop(0)


def test_a_shop_that_is_gone_is_an_answer_too(stage):
    s = stage()
    s.shop.servers.pop(1).close()
    page = Client(s, "GET", "/products/p-007")
    s.shop.loop.advance(0.01)
    assert page.result()[::2] == (503, {"error": "down"})


def test_a_service_that_accepts_and_never_answers_does_not_hold_the_guard(stage):
    s = stage(patience=0.2)
    s.go(2)
    with socket.create_server(("127.0.0.1", 0)) as dumb:
        s.shop.fleet._links["price"].port = dumb.getsockname()[1]
        s.go(1)
        assert s.guards[0].state == "blind"
        assert s.admin("GET", "status", role="viewer")[1]["state"] == "blind"
        status, answer = s.admin("POST", "empty")
        assert status == 503 and answer["error"] == "unreachable"
        assert s.admin("POST", "levers", {"limit": 5}) == (200, {"limit": 5, "ended_a_recovery": False})
    assert s.shop.gateway.limit == 5


def test_the_levers_over_http(stage):
    s = stage(SMALL.but(shop_workers=1))
    fleet = s.shop.fleet
    fleet.apply(5, Levers(3.0, False))
    fleet.warm(5, 1, 1)
    assert s.shop.gateway.limit == 3.0 and not s.shop.service.retries_on
    fleet.set_retries(5, True)
    assert s.shop.gateway.limit == 3.0 and s.shop.service.retries_on
    fleet.set_limit(5, None)
    assert s.shop.gateway.limit is None
    for order in (lambda: fleet.apply(4, Levers()), lambda: fleet.set_retries(4, False), lambda: fleet.empty(4), lambda: fleet.warm(4, 1, 1)):
        with pytest.raises(StaleTerm, match="term 4 is over"):
            order()
    # Everything that waits is thrown away, in the line of the shop itself as well.
    for station in (s.shop.service.station, s.shop.prices.station, s.shop.database.station):
        station.take_workers(1.0)
    pages = [Client(s, "GET", "/products/p-007", f"c-{n}") for n in range(3)]
    s.shop.loop.settle()
    wait_for(lambda: len(s.shop.service.station.waiting) == 3)
    assert fleet.empty(5) == 3 and not s.shop.service.station.waiting
    assert {page.result()[0] for page in pages} == {503}


def test_twenty_customers_at_once_share_one_query_and_nothing_else(stage):
    s = stage(SMALL.but(one_fetch=True, late_fill=True, price_workers=20))
    pages = [Client(s, "GET", "/products/p-003", f"c-{n}") for n in range(20)]
    s.go(1)
    answers = [page.result()[2] for page in pages]
    assert [a["customer"] for a in answers] == [f"c-{n}" for n in range(20)] and {a["price_cents"] for a in answers} == {1_021}
    assert s.shop.prices.count["queries"] == 1


def test_after_a_new_price_nobody_sees_the_old_one(stage):
    s = stage(SMALL.but(one_fetch=True, late_fill=True, serve_old=300.0, price_workers=9, db_limit=3))
    before = Client(s, "GET", "/products/p-003")
    s.shop.loop.advance(0.1)  # its query runs
    assert s.admin("POST", "products/p-003", {"price_cents": 500})[1]["version"] == 2
    after = [Client(s, "GET", "/products/p-003") for _ in range(3)]
    s.go(2)
    assert before.result()[2]["price_cents"] == 1_021  # it asked before the change
    assert {page.result()[2]["price_cents"] for page in after} == {500}
    last = Client(s, "GET", "/products/p-003")
    s.go(1)
    assert last.result()[2]["price_cents"] == 500
    assert s.admin("POST", "products/p-900", {"price_cents": 500}) == (404, {"error": "no_such_product"})


def test_the_lab_breaks_things_only_as_far_as_it_may(stage):
    s = stage()
    s.warm()
    cache, price, database = s.shop.prices.cache, s.shop.prices.station, s.shop.database.station
    full = len(cache._entries)
    assert full > 50 and s.admin("POST", "lab/shock", {"depth": 0.5, "seconds": 2})[0] == 200
    assert (price.away, database.away, len(cache._entries)) == (1, 0, full)
    s.go(2)
    assert price.away == 0
    assert s.admin("POST", "lab/shock", {"seconds": 1, "flush": 0.5, "where": "both"})[1]["where"] == "both"
    assert (price.away, database.away, len(cache._entries)) == (2, 1, full - round(full / 2))
    s.go(1)
    assert (price.away, database.away) == (0, 0)
    assert s.admin("POST", "lab/people", {"per_second": 200}) == (200, {"per_second": 200})
    assert s.admin("POST", "lab/people", {"per_second": 0}) == (200, {"per_second": 0})


@pytest.mark.parametrize("path, body", [
    ("shock", {"depth": 9}), ("shock", {"depth": -1}), ("shock", {"flush": 1.1}), ("shock", {"seconds": -1}), ("shock", {"seconds": 10**400}),
    ("shock", {"seconds": float("nan")}), ("shock", {"depth": float("nan")}), ("shock", {"flush": 1, "seconds": float("inf")}),
    ("shock", {"flush": 1, "where": "xyz"}), ("shock", {"seconds": "long"}), ("shock", {"per_second": 1}), ("people", {"seconds": 1}),
    ("people", {"per_second": 201}), ("people", {"per_second": -1}), ("people", {"per_second": float("nan")})])
def test_the_lab_checks_everything_before_it_breaks_anything(stage, path, body):
    s = stage()
    s.warm()
    before = (len(s.shop.prices.cache._entries), s.shop.people.rate, s.shop.loop.next_time())
    status, answer = s.admin("POST", f"lab/{path}", body)
    assert (status, answer["error"]) == (400, "bad_request")
    assert before == (len(s.shop.prices.cache._entries), s.shop.people.rate, s.shop.loop.next_time())
    assert s.shop.prices.station.away == s.shop.database.station.away == 0


def test_the_end_of_one_shock_does_not_end_the_next_one(stage):
    s = stage()
    s.admin("POST", "lab/shock", {"seconds": 1})
    s.admin("POST", "lab/shock", {"seconds": 3})
    s.admin("POST", "lab/shock", {"seconds": 1, "where": "database"})
    s.go(2)
    assert s.shop.prices.station.away == 2 and s.shop.database.station.away == 0
    s.go(1)
    assert s.shop.prices.station.away == 0


def test_a_flush_alone_leaves_a_stopped_station_stopped(stage):
    s = stage()
    s.warm()
    s.admin("POST", "lab/shock", {"seconds": 3})
    assert s.admin("POST", "lab/shock", {"depth": 0, "flush": 1})[0] == 200
    assert not s.shop.prices.cache._entries and s.shop.prices.station.away == 2
    s.go(3)
    assert s.shop.prices.station.away == 0


def test_every_page_is_one_line_in_the_log(stage, caplog):
    caplog.set_level("INFO", logger="metastable")
    s = stage()
    page = Client(s, "GET", "/products/p-007")
    s.go(1)
    page.result()
    s.ask("GET", "/products/p-007", None)
    lines = [json.loads(record.message) for record in caplog.records]
    assert [(line["status"], line["request"], line["reason"]) for line in lines] == [(200, "r-000001", None), (401, None, "login")]
    assert "Bearer" not in caplog.text


def test_a_door_that_closes_lets_everybody_go(stage):
    s = stage()
    s.shop.prices.station.take_workers(1.0)
    page = Client(s, "GET", "/products/p-007")
    s.shop.loop.settle()
    wait_for(lambda: s.shop.gateway.inside == 1)
    s.shop.servers.remove(s.shop.front)
    s.shop.front.close()
    assert page.result()[0] == 503

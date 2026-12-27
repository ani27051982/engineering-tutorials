"""Integration: odd, broken and hostile requests, sent as raw bytes over a socket.

Every one must get an answer in the service's own shape (JSON with an
``X-Request-ID``), must not be taken for the next request on the connection,
and must leave the server working.

Author: Animesh Kumar Dubey
"""

import json
import socket

import pytest

from caching import FakeClock, FakeDatabase, TTLCache
from caching.http_service import MAX_BODY_BYTES, ProductCatalogService, make_server, serve_in_background

pytestmark = pytest.mark.integration

NEXT = b"GET /products/p2 HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n"


@pytest.fixture
def running():
    db = FakeDatabase({"p1": "kettle", "p2": "toaster"})
    service = ProductCatalogService(db, TTLCache(ttl=60, clock=FakeClock()))
    server = make_server(service)
    serve_in_background(server)
    yield server, service
    server.shutdown()
    server.server_close()


def exchange(server, data):
    """Send ``data``, read until the server closes, return ``[(status, headers, body), ...]``."""
    with socket.create_connection(server.server_address, timeout=20) as conn:
        conn.sendall(data)
        received = b""
        while chunk := conn.recv(65536):
            received += chunk
    answers = []
    while received:
        head, _, rest = received.partition(b"\r\n\r\n")
        status_line, *lines = head.decode().split("\r\n")
        headers = dict(line.split(": ", 1) for line in lines)
        length = int(headers["Content-Length"])
        if rest[:length]:
            body = json.loads(rest[:length])
            rest = rest[length:]
        else:
            body = None  # the answer to HEAD
        answers.append((int(status_line.split()[1]), headers, body))
        received = rest
    return answers


def put(body, path="/products/p1", length=None):
    return (f"PUT {path} HTTP/1.1\r\nHost: x\r\nContent-Length: {len(body) if length is None else length}\r\n\r\n"
            .encode() + body)


@pytest.mark.parametrize(("data", "status"), [
    (put(b"", length="abc"), 400),
    (put(b"", length="-1"), 400),
    (put(b"", length="1_0"), 400),
    (put(b"", length=str(MAX_BODY_BYTES + 1)), 413),
    (put(b"", length="9" * 5000), 413),
    (b"PUT /products/p1 HTTP/1.1\r\nHost: x\r\nContent-Length: 2\r\nContent-Length: 40\r\n\r\n" + NEXT, 400),
    (b"PUT /products/p1 HTTP/1.1\r\nHost: x\r\n\r\n" + NEXT, 411),
    (b"PUT /products/p1 HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\nf\r\n{\"value\": \"xx\"}\r\n0\r\n\r\n", 411),
    (b"GET /products/p1 HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n" + NEXT, 411),
    (b"DELETE /products/p1 HTTP/1.1\r\nHost: x\r\n\r\n" + NEXT, 501),
    (b"HEAD /products/p1 HTTP/1.1\r\nHost: x\r\n\r\n", 501),
    (f"GET /products/p1 HTTP/1.1\r\nno colon\r\nContent-Length: {len(NEXT)}\r\n\r\n".encode() + NEXT, 400),
    (f"GET /products/p1 HTTP/1.1\r\nContent-Length : {len(NEXT)}\r\n\r\n".encode() + NEXT, 400),
    (f"GET /products/p1 HTTP/1.1\r\nX: a\r\rX: b\r\nContent-Length: {len(NEXT)}\r\n\r\n".encode() + NEXT, 400),
    (b"nonsense\r\n\r\n", 400),
    (b"GET /products/p1 HTTP/9.9\r\n\r\n", 505),
    (b"GET /" + b"a" * 70_000 + b" HTTP/1.1\r\n\r\n", 414),
], ids=["length abc", "length -1", "length 1_0", "too large", "5000 digits", "two lengths", "no length",
        "chunked PUT", "chunked GET", "DELETE", "HEAD", "line without a colon", "space before the colon",
        "bare carriage returns", "no HTTP", "HTTP/9.9", "long path"])
def test_request_that_cannot_be_read_gets_one_answer_and_the_connection_is_closed(running, data, status):
    server, service = running
    [(got, headers, body)] = exchange(server, data)  # exactly one: nothing after it was read as a request
    assert got == status
    assert headers["X-Request-ID"].startswith("req-") and headers["Connection"] == "close"
    assert data.startswith(b"HEAD") or body["error"]
    assert sum(value for _, value in service.m_requests._values.items()) == 1
    assert exchange(server, NEXT)[0][0] == 200


def test_request_line_without_a_version_gets_the_bare_body(running):
    """HTTP/0.9: a path and nothing else. ``http.server`` then has a plain dict as headers, which was a 500."""
    server, _ = running
    with socket.create_connection(server.server_address, timeout=20) as conn:
        conn.sendall(b"GET /products/p1\r\n\r\n")
        assert json.loads(conn.makefile("rb").read()) == {"id": "p1", "value": "kettle"}


@pytest.mark.parametrize("data", [
    put(NEXT, path="/nope"),
    f"GET /nope HTTP/1.1\r\nHost: x\r\nContent-Length: {len(NEXT)}\r\n\r\n".encode() + NEXT,
], ids=["PUT", "GET"])
def test_body_is_never_taken_for_the_next_request(running, data):
    server, _ = running
    answers = exchange(server, data + NEXT.replace(b"p2", b"p1"))
    assert [(status, body.get("id")) for status, _, body in answers] == [(404, None), (200, "p1")]


@pytest.mark.parametrize("body", [
    b"", b"[1]", b"5", b"{", b'{"value": null}', b'{"value": NaN}', b'{"value": -Infinity}', b'{"value": 1e999}',
    b'{"value": "\\ud800"}', b'{"value": "\xff"}', b'{"value": ' + b"[" * 30_000 + b"]" * 30_000 + b"}",
], ids=["empty", "list", "number", "cut off", "null", "NaN", "-Infinity", "1e999", "half a surrogate pair",
        "not UTF-8", "30,000 levels"])
def test_put_refuses_what_it_could_not_give_back(running, body):
    server, service = running
    (status, _, answer), (after, _, product) = exchange(server, put(body) + NEXT.replace(b"p2", b"p1"))
    assert (status, answer) == (400, {"error": 'expected {"value": ...}'})
    assert (after, product["value"]) == (200, "kettle")  # same connection, old value untouched
    assert service.db.writes == 0


def test_silent_clients_are_cut_off(running):
    server, _ = running
    server.RequestHandlerClass.timeout = 1.0  # 10 s in the service
    assert exchange(server, b"") == []  # nothing sent: closed without an answer
    [(status, headers, _)] = exchange(server, put(b'{"val', length=100))
    assert status == 408 and headers["Connection"] == "close"


def test_client_that_hangs_up_in_the_middle_of_a_body(running):
    server, service = running
    with socket.create_connection(server.server_address, timeout=20) as conn:
        conn.sendall(put(b'{"value": 1', length=12))
        conn.shutdown(socket.SHUT_WR)
        assert conn.recv(65536).startswith(b"HTTP/1.1 400")
    assert service.db.writes == 0


def test_too_large_body_is_answered_although_the_client_keeps_sending(running):
    server, service = running
    [(status, _, body)] = exchange(server, put(b"x" * 5_000_000))
    assert status == 413 and str(MAX_BODY_BYTES) in body["error"]
    assert service.db.writes == 0


def test_product_id_and_query_string(running):
    server, service = running
    close = NEXT.replace(b"p2", b"p1?utm=mail")
    assert exchange(server, close)[0][2] == {"id": "p1", "value": "kettle"}
    assert exchange(server, NEXT.replace(b"/products/p2", b"/stats?x=1"))[0][0] == 200
    assert exchange(server, NEXT.replace(b"p2", b"a" * 64))[0][2] == {"error": "no such product"}
    assert exchange(server, NEXT.replace(b"p2", b"a" * 65))[0][2] == {"error": "unknown route"}
    assert set(service.db.reads_by_key) == {"p1"}  # unknown ids leave nothing behind


def test_refused_request_does_not_get_the_id_of_the_previous_one(running):
    server, _ = running
    first = b"GET /products/p1 HTTP/1.1\r\nHost: x\r\nX-Request-ID: mine\r\n\r\n"
    ok, bad = exchange(server, first + b"nonsense\r\n\r\n")
    assert ok[1]["X-Request-ID"] == "mine" and bad[0] == 400
    assert bad[1]["X-Request-ID"].startswith("req-")

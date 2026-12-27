"""Integration: what a client can send that an HTTP library would not (raw bytes over a socket).

Author: Animesh Kumar Dubey
"""

import io
import json
import logging
import socket

import pytest

from scaling import http_api
from scaling.http_api import build_service, make_server, serve_in_background
from scaling.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


def exchange(port, data, half_close=False):
    """Send ``data`` and return everything the server answers until it closes the connection."""
    with socket.create_connection(("127.0.0.1", port), timeout=10) as s:
        s.sendall(data)
        if half_close:
            s.shutdown(socket.SHUT_WR)
        out = b""
        while chunk := s.recv(65536):
            out += chunk
        return out


def request(method, target, body=b"", *headers, length=None):
    lines = [f"{method} {target} HTTP/1.1", "Host: x", f"Content-Length: {len(body) if length is None else length}",
             *headers]
    return "\r\n".join(lines).encode() + b"\r\n\r\n" + body


ORDER = b'{"items":[{"product_id":"p1","qty":1}]}'
HIDDEN = request("POST", "/orders", ORDER)


@pytest.mark.parametrize("data,status", [
    (request("POST", "/orders", ORDER, length=-1), 400),
    (request("POST", "/orders", ORDER, length="abc"), 400),
    (request("POST", "/orders", ORDER, "Content-Length: 5"), 400),
    (request("POST", "/orders", ORDER, length=10**9), 413),
    (b"POST /orders HTTP/1.1\r\nHost: x\r\n\r\n", 411),
    (b"POST /orders HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n", 411),
    (b"GET /health HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n", 411),
    (request("BREW", "/orders", ORDER), 501),
    (b"NONSENSE\r\n\r\n", 400),
    # http.server stops at such a line and never sees the length: the body would be served as a second request
    (f"GET /health HTTP/1.1\r\nno colon\r\nContent-Length: {len(HIDDEN)}\r\n\r\n".encode() + HIDDEN, 400),
    (f"GET /health HTTP/1.1\r\nContent-Length : {len(HIDDEN)}\r\n\r\n".encode() + HIDDEN, 400),
    (f"GET /health HTTP/1.1\r\nX: a\r\rX: b\r\nContent-Length: {len(HIDDEN)}\r\n\r\n".encode() + HIDDEN, 400),
], ids=["negative length", "length is no number", "two lengths", "huge length", "no length", "chunked", "chunked GET",
        "unknown method", "no request line", "line without a colon", "space before the colon",
        "bare carriage returns"])
def test_a_body_that_cannot_be_read_gets_an_answer_and_a_closed_connection(running, data, status):
    client, service, _ = running
    client.put("p1", stock=5)
    out = exchange(client.port, data)  # returns only because the server closes
    head, _, body = out.partition(b"\r\n\r\n")
    assert head.startswith(b"HTTP/1.1 %d " % status) and b"X-Request-ID: " in head
    assert set(json.loads(body)) == {"error", "message"}  # one answer, and nothing after it
    assert service.catalog.store.read_primary("p1").value["stock"] == 5
    assert client.call("GET", "/health")[0] == 200


def test_a_body_that_ends_early_is_a_400(running):
    client, _, _ = running
    out = exchange(client.port, request("POST", "/orders", ORDER, length=100), half_close=True)
    assert out.startswith(b"HTTP/1.1 400 ")


@pytest.mark.parametrize("method,target,status", [("PUT", "/orders", 405), ("POST", "/nope", 404),
                                                  ("GET", "/health", 200), ("PUT", "/products/a%20b", 400)])
def test_an_unused_body_is_not_taken_for_the_next_request(running, method, target, status):
    """A hidden order inside the body of a request that does not need one must never be placed."""
    client, service, _ = running
    client.put("p1", stock=5)
    hidden = request("POST", "/orders", ORDER)
    out = exchange(client.port, request(method, target, hidden) + request("GET", "/health", b"", "Connection: close"))
    assert out.startswith(b"HTTP/1.1 %d " % status)
    assert out.count(b"HTTP/1.1 ") == 2 and out.endswith(b'{"status":"ok"}')  # the connection stayed usable
    assert service.catalog.store.read_primary("p1").value["stock"] == 5


def test_a_target_that_is_no_url_is_a_400(running):
    client, _, _ = running
    out = exchange(client.port, request("GET", "http://[x", b"", "Connection: close"))
    assert out.startswith(b"HTTP/1.1 400 ")


def test_a_request_line_without_a_version_gets_the_bare_body(running):
    """HTTP/0.9: a path and nothing else, answered by the body and nothing else."""
    client, _, _ = running
    assert exchange(client.port, b"GET /health\r\n\r\n") == b'{"status":"ok"}'


def test_a_refused_request_line_does_not_take_the_id_of_the_request_before(running):
    client, _, _ = running
    out = exchange(client.port, b"GET /health HTTP/1.1\r\nHost: x\r\nX-Request-ID: first\r\n\r\nNONSENSE\r\n\r\n")
    assert out.count(b"X-Request-ID: first\r\n") == 1 and out.count(b"X-Request-ID: req-") == 1


def test_refused_requests_are_counted_with_labels_from_a_fixed_set(running):
    client, _, _ = running
    for i in range(20):
        exchange(client.port, request(f"METHOD{i}", f"/x{i}"))
    head = exchange(client.port, request("HEAD", "/health", b"", "Connection: close"))
    assert head.startswith(b"HTTP/1.1 405 ") and head.endswith(b"\r\n\r\n")  # headers only
    m = parse_prometheus_text(client.call("GET", "/metrics")[2].decode())
    assert m['http_requests_total{method="other",route="unknown",status="501"}'] == 20
    assert m['http_requests_total{method="HEAD",route="/health",status="405"}'] == 1


def test_a_client_that_stops_sending_is_let_go():
    """Half a body, then silence: the thread must come back after the time for one request."""
    server = make_server(build_service(), request_timeout_s=1.0)
    serve_in_background(server)
    try:
        port = server.server_address[1]
        assert exchange(port, request("POST", "/orders", b"{", length=100)).startswith(b"HTTP/1.1 408 ")
        assert exchange(port, b"GET /health HTT") == b""  # not even a request: closed without an answer
    finally:
        server.shutdown()
        server.server_close()


def test_a_bug_in_a_handler_is_a_counted_and_logged_500(running, monkeypatch, caplog):
    client, service, _ = running

    def broken(*args):
        raise KeyError("boom")

    monkeypatch.setattr(service.catalog, "read_product", broken)
    with caplog.at_level(logging.INFO, logger="scaling.http"):
        status, _, body = client.call("GET", "/products/p1")
    assert status == 500 and body["error"] == "internal_error" and "boom" not in body["message"]
    assert any("handler_error" in r.getMessage() and "boom" in r.getMessage() for r in caplog.records)
    m = parse_prometheus_text(client.call("GET", "/metrics")[2].decode())
    assert m['http_requests_total{method="GET",route="/products/{id}",status="500"}'] == 1


class ScriptedSocket:
    """Delivers ``(seconds of waiting, bytes)`` one after the other and moves the clock by the waiting."""

    def __init__(self, *arrivals):
        self.arrivals, self.now, self.timeout = list(arrivals), 0.0, None

    def monotonic(self):
        return self.now

    def settimeout(self, seconds):
        self.timeout = seconds

    def recv_into(self, buffer):
        wait, data = self.arrivals.pop(0)
        self.now += min(wait, self.timeout)
        if wait > self.timeout:
            raise TimeoutError
        buffer[:len(data)] = data
        return len(data)


def test_a_request_after_an_idle_wait_has_its_full_time(monkeypatch):
    """The 10 s of a request start with its first byte: after nine idle seconds it had one second left."""
    late = ScriptedSocket((9.0, b"POST"), (9.0, b" ..."))
    monkeypatch.setattr(http_api, "time", late)
    assert io.BufferedReader(http_api._Arrival(late, 10.0)).read(8) == b"POST ..."
    drip = ScriptedSocket((9.0, b"P"), *[(3.0, b"x")] * 9)
    monkeypatch.setattr(http_api, "time", drip)
    with pytest.raises(TimeoutError):
        io.BufferedReader(http_api._Arrival(drip, 10.0)).read(10)
    assert drip.now == 19.0  # 9 s idle and 10 s for the request, however many bytes came

"""Integration: requests no HTTP library would send, as raw bytes over a socket.

Whatever arrives gets one clean answer, and the server goes on serving.

Author: Animesh Kumar Dubey
"""

import json
import logging
import socket
from types import SimpleNamespace

import pytest

from sqlnosql import http_api
from sqlnosql.clock import FakeClock
from sqlnosql.http_api import MAX_BODY_BYTES, make_server, serve_in_background

pytestmark = pytest.mark.integration

ORDER = b'{"user_id":"u0054","items":[{"product_id":"p0058","qty":1}]}'


def _raw(port: int, data: bytes) -> bytes:
    """Send ``data``, then read until the server closes the connection."""
    with socket.create_connection(("127.0.0.1", port), timeout=20) as s:
        s.sendall(data)
        out = b""
        while chunk := s.recv(65_536):
            out += chunk
        return out


def _post(*headers: bytes, body: bytes = b"") -> bytes:
    return b"\r\n".join((b"POST /orders HTTP/1.1", b"Host: x", *headers, b"", body))


@pytest.mark.parametrize("data,status,error", [
    (_post(b"Content-Length: abc", body=ORDER), 400, "invalid_content_length"),
    (_post(b"Content-Length: -1", body=ORDER), 400, "invalid_content_length"),
    (_post(b"Content-Length: 5", b"Content-Length: 6", body=ORDER), 400, "invalid_content_length"),
    (_post(b"Content-Length : 61", body=ORDER), 400, "invalid_headers"),
    (_post(b"Content-Length: 9999999999", body=ORDER), 413, "body_too_large"),
    (_post(body=ORDER), 411, "length_required"),
    (_post(b"Content-Length: 60000", b"Connection: close", body=b"[" * 60_000), 400, "invalid_json"),
    (b"GET http://[/x HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n", 400, "invalid_target"),
    (b"GARBAGE\r\n\r\n", 400, "malformed_request"),
    (b"BREW /orders HTTP/1.1\r\nHost: x\r\n\r\n", 501, "unsupported_method"),
    (b"GET /health\r\n\r\n", 505, "malformed_request"),
], ids=["length not a number", "negative length", "two lengths", "space before the colon",
        "huge length", "no length", "nested brackets", "bad target", "no request", "unknown method", "no HTTP version"])
def test_odd_requests_get_one_clean_answer(running, data, status, error):
    client, _, _ = running
    out = _raw(client.port, data)
    head, _, body = out.partition(b"\r\n\r\n")
    assert head.startswith(b"HTTP/1.1 %d " % status) and b"X-Request-ID: req-" in head, out
    assert json.loads(body) == {"error": error}
    assert client.call("GET", "/health")[0] == 200
    text = client.call("GET", "/metrics")[2]
    assert f'status="{status}"' in text and "BREW" not in text  # counted, and no label a client can invent


@pytest.mark.parametrize("header", [b"Content-Length : %d", b"no colon\r\nContent-Length: %d",
                                    b"X: a\r\rX: b\r\nContent-Length: %d"])
def test_an_order_hidden_behind_a_broken_header_line_is_not_placed(running, header):
    """Bug: Python's parser stops at such a line, so the length was lost and the body ran as the next request."""
    client, _, _ = running
    hidden = _post(b"Content-Length: %d" % len(ORDER), body=ORDER)
    before = client.call("GET", "/users/u0054/orders")[2]["result"]
    out = _raw(client.port, b"GET /health HTTP/1.1\r\nHost: x\r\n" + header % len(hidden) + b"\r\n\r\n" + hidden)
    assert out.startswith(b"HTTP/1.1 400 ") and out.count(b"HTTP/1.1 ") == 1 and b"Connection: close" in out
    assert client.call("GET", "/users/u0054/orders")[2]["result"] == before


def test_chunked_body_is_not_read_as_the_next_request(running):
    client, _, _ = running
    out = _raw(client.port, _post(b"Transfer-Encoding: chunked", body=b"GET /health HTTP/1.1\r\nHost: x\r\n\r\n"))
    assert out.startswith(b"HTTP/1.1 411 ") and out.count(b"HTTP/1.1 ") == 1
    assert b"Connection: close" in out


def test_refused_requests_keep_the_connection_when_their_body_was_read(running):
    client, _, _ = running
    put = b"PUT /orders HTTP/1.1\r\nHost: x\r\nContent-Length: %d\r\n\r\n" % len(ORDER) + ORDER
    out = _raw(client.port, put + b"GET /health HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
    assert out.startswith(b"HTTP/1.1 405 ") and b"HTTP/1.1 200 OK" in out


def test_body_at_the_limit_is_read_and_one_byte_more_is_not(running):
    client, _, _ = running
    padded = ORDER + b" " * (MAX_BODY_BYTES - len(ORDER))
    assert client.call("POST", "/orders", padded)[0] == 201
    assert _raw(client.port, _post(b"Content-Length: %d" % (MAX_BODY_BYTES + 1))).startswith(b"HTTP/1.1 413 ")


def test_body_that_never_arrives_is_given_up(running, monkeypatch):
    _, service, _ = running
    monkeypatch.setattr(http_api, "SOCKET_TIMEOUT_S", 1.0)  # long enough for a busy machine to send the head
    server = make_server(service)
    serve_in_background(server)
    try:
        port = server.server_address[1]
        assert _raw(port, _post(b"Content-Length: 100", body=b"{")).startswith(b"HTTP/1.1 408 ")
        assert _raw(port, b"") == b""  # a silent connection is closed without an answer
    finally:
        server.shutdown()
        server.server_close()


def test_one_deadline_for_the_whole_request(monkeypatch):
    """A byte now and then used to restart the time limit, so slow headers held a thread for ever."""
    clock = FakeClock(0)
    monkeypatch.setattr(http_api, "time", SimpleNamespace(monotonic=lambda: clock.now_ms() / 1_000))
    client, sock = socket.socketpair()
    with client, sock:
        reader, buffer = http_api._RequestReader(sock), bytearray(1)
        for wait_s in (9, 4, 4):  # nine idle seconds do not count, the eight after the first byte do
            clock.advance(wait_s * 1_000)
            client.sendall(b"x")
            assert reader.readinto(buffer) == 1
        clock.advance(2_000)
        client.sendall(b"x")
        with pytest.raises(TimeoutError):
            reader.readinto(buffer)


def test_slow_headers_do_not_hold_a_thread(running, monkeypatch):
    _, service, _ = running
    monkeypatch.setattr(http_api, "SOCKET_TIMEOUT_S", 0.5)
    server = make_server(service)
    serve_in_background(server)
    try:
        with socket.create_connection(("127.0.0.1", server.server_address[1]), timeout=0.05) as s:
            s.sendall(b"GET /health HTTP/1.1\r\nX-Slow: ")
            for _ in range(400):  # about 20 s, far more than the limit
                try:
                    s.sendall(b"a")
                    if not s.recv(1):
                        return  # closed
                except TimeoutError:
                    continue
                except ConnectionError:
                    return
            pytest.fail("the connection was still open")
    finally:
        server.shutdown()
        server.server_close()


def test_an_unexpected_error_is_answered_counted_and_logged(running, monkeypatch, caplog):
    client, service, _ = running

    def broken(*_args):
        raise RuntimeError("disk on fire")
    monkeypatch.setattr(service.stores["wide"], "product_page", broken)
    with caplog.at_level(logging.INFO, logger="sqlnosql"):
        status, _, body = client.call("GET", "/products/p0001?model=wide")
    assert status == 500 and body == {"error": "internal_error"}  # no detail for the client
    assert any("disk on fire" in r.getMessage() for r in caplog.records)
    assert client.call("GET", "/products/p0001?model=sql")[0] == 200
    assert 'route="/products/{product}",status="500",model="wide"} 1' in client.call("GET", "/metrics")[2]

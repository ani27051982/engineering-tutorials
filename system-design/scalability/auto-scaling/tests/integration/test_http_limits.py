"""Integration: what the HTTP server does with requests that are broken, too big, too slow or oddly shaped.

Every test sends the raw bytes over a socket, and then checks that the server still answers ``/health``.

Author: Animesh Kumar Dubey
"""

import http.client
import io
import json
import socket
import threading
import time

import pytest

from autoscaler import http_api
from autoscaler.http_api import MAX_BODY_BYTES, make_server, serve_in_background
from autoscaler.live import LiveService
from tests.integration.conftest import Client, fast_config

pytestmark = pytest.mark.integration


@pytest.fixture
def quick():
    """The service behind a server that gives a request 0.5 s to arrive instead of 10 s."""
    service = LiveService(fast_config()).start()
    server = make_server(service, request_timeout_s=0.5)
    serve_in_background(server)
    yield Client(server.server_address[1]), service
    server.shutdown()
    server.server_close()
    service.stop()


def answer(sock, method="POST"):
    """(status, headers, body) of the next answer on ``sock``."""
    resp = http.client.HTTPResponse(sock, method=method)
    resp.begin()
    body = resp.read()
    return resp.status, {k.lower(): v for k, v in resp.getheaders()}, body


def exchange(port: int, data: bytes, method="POST"):
    """Send ``data``; returns the first answer and everything the server sent after it until it closed."""
    with socket.create_connection(("127.0.0.1", port), timeout=20) as sock:
        sock.sendall(data)
        first = answer(sock, method)
        return first, sock.recv(65536)


@pytest.mark.parametrize("head,status,error", [
    (b"Content-Length: abc", 400, "bad_request"),
    (b"Content-Length: -5", 400, "bad_request"),
    (b"Content-Length: +5", 400, "bad_request"),
    (b"Content-Length: 5\r\nContent-Length: 2", 400, "bad_request"),
    (b"Content-Length: 100000000000", 413, "body_too_large"),
    (b"Transfer-Encoding: chunked", 411, "length_required"),
    # http.server stops at such a line and never sees the length: the body was served as a second request
    (b"no colon\r\nContent-Length: 30", 400, "bad_request"),
    (b"Content-Length : 30", 400, "bad_request"),
    (b"X: a\r\rX: b\r\nContent-Length: 30", 400, "bad_request"),
], ids=["no number", "negative", "sign", "two lengths", "huge", "chunked", "line without a colon",
        "space before the colon", "bare carriage returns"])
def test_a_body_of_unclear_or_excessive_length_is_refused_and_the_connection_closed(running, head, status, error):
    client, _ = running
    (code, headers, body), rest = exchange(
        client.port, b"POST /work HTTP/1.1\r\nHost: x\r\n" + head + b"\r\n\r\n12\r\n{\"io_ms\": 99999999}\r\n0\r\n\r\n")
    assert code == status and json.loads(body)["error"] == error
    assert headers["connection"] == "close" and headers["x-request-id"].startswith("req-")
    assert rest == b""  # the body bytes were not taken for a second request
    assert client.call("GET", "/health")[0] == 200


def test_a_body_at_the_limit_is_read_and_one_byte_more_is_413(running):
    client, _ = running
    fits = b'{"io_ms": 0}'.ljust(MAX_BODY_BYTES)
    assert client.call("POST", "/work", raw=fits)[0] == 200
    status, headers, body = client.call("POST", "/work", raw=fits + b" ")
    assert status == 413 and body["error"] == "body_too_large" and headers["connection"] == "close"


@pytest.mark.parametrize("raw", [b"[" * 60_000, b'{"a":' * 10_000, b'{"io_ms": 1, "note": "\\ud800"}',
                                 b"\xff\xfe", b'{"io_ms": ' + b"9" * 5000 + b"}"])
def test_json_that_is_too_deep_or_not_text_is_400_and_the_connection_stays_usable(running, raw):
    client, _ = running
    conn = http.client.HTTPConnection("127.0.0.1", client.port, timeout=20)
    try:
        conn.request("POST", "/work", body=raw)
        resp = conn.getresponse()
        assert resp.status == 400 and json.loads(resp.read())["error"] == "bad_request"
        conn.request("GET", "/health")
        assert conn.getresponse().status == 200
    finally:
        conn.close()


def test_a_target_that_is_no_url_is_400(running):
    client, _ = running
    with socket.create_connection(("127.0.0.1", client.port), timeout=20) as sock:
        sock.sendall(b"GET http://[ HTTP/1.1\r\nHost: x\r\n\r\n")
        status, _, body = answer(sock, "GET")
        assert status == 400 and json.loads(body)["error"] == "bad_request"
        sock.sendall(b"GET /health HTTP/1.1\r\nHost: x\r\n\r\n")
        assert answer(sock, "GET")[0] == 200


@pytest.mark.parametrize("method,status", [("PATCH", 405), ("OPTIONS", 405), ("HEAD", 405), ("BREW", 501)])
def test_other_methods_answer_in_the_api_s_own_shape_and_are_counted(running, method, status):
    client, service = running
    (code, headers, body), _ = exchange(
        client.port, method.encode() + b" /state HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n", method)
    assert code == status and headers["content-type"] == "application/json"
    assert headers["x-request-id"].startswith("req-")
    assert body == b"" if method == "HEAD" else "error" in json.loads(body)
    text = service.registry.expose()
    label = "other" if method == "BREW" else method
    assert f'http_requests_total{{method="{label}"' in text


def test_a_malformed_request_line_is_a_json_400(running):
    client, _ = running
    (code, headers, body), rest = exchange(client.port, b"this is not http at all\r\n\r\n", "GET")
    assert code == 400 and json.loads(body)["error"] == "bad_request" and rest == b""
    assert headers["x-request-id"].startswith("req-")


def test_a_request_line_without_a_version_gets_the_bare_body(running):
    """HTTP/0.9: a path and nothing else, answered by the body and nothing else."""
    client, _ = running
    with socket.create_connection(("127.0.0.1", client.port), timeout=20) as sock:
        sock.sendall(b"GET /health\r\n\r\n")
        assert sock.makefile("rb").read() == b'{"status":"ok"}'


def test_a_request_that_does_not_arrive_in_time_is_cut_off_and_frees_its_thread(quick):
    client, _ = quick
    before = threading.active_count()
    socks = []
    try:
        for data in (b"POST /work HTTP/1.1\r\nContent-Length: 10\r\n\r\n{", b"POST /work HT", b""):
            sock = socket.create_connection(("127.0.0.1", client.port), timeout=20)
            sock.sendall(data)
            socks.append(sock)
        status, headers, body = answer(socks[0])
        assert status == 408 and json.loads(body)["error"] == "request_timeout" and headers["connection"] == "close"
        assert [s.recv(100) for s in socks] == [b"", b"", b""]
    finally:
        for sock in socks:
            sock.close()
    deadline = time.monotonic() + 10
    while threading.active_count() > before and time.monotonic() < deadline:
        time.sleep(0.01)
    assert threading.active_count() <= before


def test_a_client_that_sends_one_byte_at_a_time_gets_no_more_time(quick):
    client, _ = quick
    with socket.create_connection(("127.0.0.1", client.port), timeout=20) as sock:
        sock.sendall(b"POST /work HTTP/1.1\r\nContent-Length: 10000\r\n\r\n")
        stop = threading.Event()

        def trickle():
            while not stop.wait(0.05):
                try:
                    sock.sendall(b" ")
                except OSError:
                    return

        t = threading.Thread(target=trickle)
        t.start()
        try:
            assert answer(sock)[0] == 408  # each byte came well within 0.5 s of the one before
        finally:
            stop.set()
            t.join()


def test_work_that_takes_longer_than_the_request_timeout_is_still_answered(quick):
    client, _ = quick
    status, _, body = client.call("POST", "/work", {"io_ms": 800})
    assert status == 200 and body["service_ms"] >= 800


def test_a_tiny_target_is_refused_before_it_can_overflow_the_formula(running):
    client, service = running
    for raw in (b'{"generation": 0, "target": 1e-310}', b'{"generation": 0, "target": 0.009}',
                b'{"generation": 0, "target": NaN}'):
        assert client.call("PUT", "/config", raw=raw)[0] == 400
    assert client.call("PUT", "/config", {"generation": 0, "target": 0.01})[0] == 200


def test_health_is_503_while_the_control_loop_gets_nothing_done(running):
    client, service = running
    service.stop()                       # no more passes
    service.last_pass = service.clock.now() - 60
    status, _, body = client.call("GET", "/health")
    assert status == 503 and body["status"] == "stalled"


def test_a_third_load_at_the_same_time_is_429(running):
    client, _ = running
    body = {"requests": 40, "concurrency": 4, "io_ms": 500}
    assert [client.call("POST", "/load", body)[0] for _ in range(2)] == [202, 202]
    status, headers, err = client.call("POST", "/load", body)
    assert status == 429 and err["error"] == "too_many_loads" and headers["retry-after"] == "1"
    assert len(client.call("GET", "/state")[2]["loads"]) == 2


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

"""Integration: requests that are cut short, badly framed or malformed get a clean answer.

These send raw bytes over a socket, because a normal HTTP client refuses to
send most of them. What they protect: no byte of one request is ever parsed
as the next one, no client can hold a server thread for long, and every
request that arrived gets an answer in the API's own error shape.

Author: Animesh Kumar Dubey
"""

import io
import json
import logging
import socket
import time

import pytest

from idempotency import ExternalRail, FakeClock, TransferService
from idempotency import http_api
from idempotency.http_api import MAX_BODY, make_server, serve_in_background
from idempotency.metrics import parse_prometheus_text
from tests.integration.conftest import Client

pytestmark = pytest.mark.integration

BODY = {"from_account": "acc-1", "to": "ext-1", "amount": 700, "currency": "USD"}


class Wire:
    """One raw connection: send bytes, read whole responses."""

    def __init__(self, port):
        self.sock = socket.create_connection(("127.0.0.1", port), timeout=10)
        self.stream = self.sock.makefile("rb")

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.stream.close()
        self.sock.close()

    def send(self, data):
        self.sock.sendall(data)

    def response(self):
        """``(status, headers, body)`` of the next response."""
        status = int(self.stream.readline().split()[1])
        headers = {}
        while (line := self.stream.readline().strip()):
            name, _, value = line.decode().partition(":")
            headers[name.lower()] = value.strip()
        return status, headers, self.stream.read(int(headers["content-length"]))

    def closed(self):
        """True when the server closed the connection and sent nothing more."""
        return self.stream.read() == b""


def request(method, path, body=b"", headers=()):
    lines = [f"{method} {path} HTTP/1.1", "Host: x", f"Content-Length: {len(body)}", *headers, "", ""]
    return "\r\n".join(lines).encode() + body


def test_body_of_a_refused_request_is_not_run_as_the_next_request(running):
    """Bug: a 404 was sent without reading the body, and the server then parsed the body as a request."""
    client, service, _ = running
    hidden = request("PUT", "/accounts/smuggled", b'{"balance": 1}', ["X-Client-Id: globex"])
    with Wire(client.port) as wire:
        wire.send(request("POST", "/nope", hidden) + request("GET", "/health"))
        assert wire.response()[0] == 404
        status, _, body = wire.response()
        assert status == 200 and json.loads(body) == {"status": "ok"}
    assert service.get_account("globex", "smuggled") is None


@pytest.mark.parametrize("method, path, headers, status", [
    ("POST", "/transfers", ["X-Client-Id: acme"], 400),       # no Idempotency-Key
    ("POST", "/transfers", ["Idempotency-Key: k1"], 401),     # no client
    ("PUT", "/transfers/x", ["X-Client-Id: acme"], 405),
])
def test_connection_stays_usable_after_a_refusal(running, method, path, headers, status):
    client, _, _ = running
    with Wire(client.port) as wire:
        for _ in range(2):
            wire.send(request(method, path, json.dumps(BODY).encode(), headers))
            assert wire.response()[0] == status
        wire.send(request("GET", "/health"))
        assert wire.response()[0] == 200


@pytest.mark.parametrize("framing, status, error", [
    ([], 411, "length_required"),
    (["Transfer-Encoding: chunked"], 411, "length_required"),
    (["Transfer-Encoding: chunked", "Content-Length: 5"], 411, "length_required"),
    (["Content-Length: -1"], 400, "invalid_content_length"),
    (["Content-Length: ten"], 400, "invalid_content_length"),
    (["Content-Length: 5", "Content-Length: 6"], 400, "invalid_content_length"),
    (["Content-Length: " + "9" * 5000], 400, "invalid_content_length"),
    ([f"Content-Length: {MAX_BODY + 1}"], 413, "body_too_large"),
])
def test_body_that_cannot_be_read_safely_is_refused_and_the_connection_closed(running, framing, status, error):
    client, service, _ = running
    head = ["POST /transfers HTTP/1.1", "Host: x", "X-Client-Id: acme", "Idempotency-Key: k1", *framing, "", ""]
    with Wire(client.port) as wire:
        wire.send("\r\n".join(head).encode() + request("PUT", "/accounts/smuggled", b'{"balance": 1}',
                                                       ["X-Client-Id: acme"]))
        got, headers, body = wire.response()
        assert (got, json.loads(body), headers["connection"]) == (status, {"error": error}, "close")
        assert headers["x-request-id"].startswith("req-") and wire.closed()
    assert service.get_account("acme", "smuggled") is None and service.cluster.count("keys") == 0
    assert client.call("GET", "/health")[0] == 200


@pytest.mark.parametrize("length", ["no colon\r\nContent-Length: {}", "Content-Length : {}",
                                    "X: a\r\rX: b\r\nContent-Length: {}"],
                         ids=["line-without-a-colon", "space-before-the-colon", "bare-carriage-returns"])
def test_headers_that_hide_the_length_of_a_body_are_refused(running, length):
    """``http.server`` drops such a header without a word, and a body nobody knows of would be the next request."""
    client, service, _ = running
    hidden = request("PUT", "/accounts/smuggled", b'{"balance": 1}', ["X-Client-Id: acme"])
    with Wire(client.port) as wire:
        wire.send(f"GET /health HTTP/1.1\r\n{length.format(len(hidden))}\r\n\r\n".encode() + hidden)
        status, headers, body = wire.response()
        assert (status, json.loads(body)) == (400, {"error": "invalid_headers"})
        assert headers["connection"] == "close" and wire.closed()
    assert service.get_account("acme", "smuggled") is None


def test_largest_body_is_read_and_one_byte_more_is_refused_after_it_was_sent(running):
    client, _, _ = running
    assert client.call("POST", "/transfers", key="k1", raw=b" " * MAX_BODY)[0] == 400  # read, then not JSON
    status, _, body = client.call("POST", "/transfers", key="k1", raw=b" " * (MAX_BODY + 1))
    assert status == 413 and json.loads(body) == {"error": "body_too_large"}


def test_body_cut_short_is_400_and_nothing_runs(running):
    client, service, _ = running
    raw = request("POST", "/transfers", json.dumps(BODY).encode() + b" ", ["X-Client-Id: acme", "Idempotency-Key: k"])
    with Wire(client.port) as wire:
        wire.send(raw[:-1])  # the last byte, a harmless space, never comes
        wire.sock.shutdown(socket.SHUT_WR)
        status, _, body = wire.response()
        assert status == 400 and json.loads(body) == {"error": "incomplete_body"}
    assert service.cluster.count("keys") == 0


@pytest.fixture
def impatient():
    """A server that gives a request one second to arrive."""
    service = TransferService(clock=FakeClock(0))
    server = make_server(service, request_timeout_s=1.0)
    serve_in_background(server)
    yield Client(server.server_address[1])
    server.shutdown()
    server.server_close()


def test_body_that_never_arrives_is_408(impatient):
    with Wire(impatient.port) as wire:
        wire.send(request("POST", "/transfers", b"x" * 100, ["X-Client-Id: acme", "Idempotency-Key: k"])[:-50])
        status, headers, body = wire.response()
        assert (status, json.loads(body)) == (408, {"error": "request_timeout"})
        assert headers["connection"] == "close" and wire.closed()


def test_client_that_drips_bytes_cannot_hold_a_thread(impatient):
    """Bug: a socket timeout alone starts again with every byte, so one byte now and then held a thread for ever."""
    with Wire(impatient.port) as wire:
        wire.sock.settimeout(0.02)
        wire.send(b"GET /health HTTP/1.1\r\nX-Slow: ")
        deadline = time.monotonic() + 20
        closed = False
        while not closed and time.monotonic() < deadline:
            try:
                wire.send(b"a")
                closed = wire.sock.recv(1) == b""
            except TimeoutError:
                continue
            except OSError:
                closed = True
        assert closed
    assert impatient.call("GET", "/health")[0] == 200


@pytest.mark.parametrize("raw", [
    b"[]", b"null", b'"text"', b"[" * 50_000, b'{"balance": 5, "currency": ["x", {"y": 1}]}',
    b'{"balance": 5, "currency": "\\ud800"}', b'{"balance": 5, "currency": "usd"}', b'{"balance": "5"}', b"\xff",
], ids=["list", "null", "text", "deep", "currency-list", "currency-surrogate", "currency-lower", "balance-text", "bytes"])
def test_malformed_account_is_400_and_not_stored(running, raw):
    client, service, _ = running
    status, _, body = client.call("PUT", "/accounts/new", raw=raw)
    assert status == 400 and json.loads(body)["error"] == "invalid_request"
    assert service.get_account("acme", "new") is None


@pytest.mark.parametrize("raw", [b"[" * 50_000, b"null", json.dumps({**BODY, "to": "\ud800"}).encode()],
                         ids=["deep", "null", "surrogate"])
def test_malformed_transfer_is_400_and_does_not_use_up_the_key(running, raw):
    client, _, _ = running
    status, _, body = client.call("POST", "/transfers", key="k1", raw=raw)
    assert status == 400 and json.loads(body)["error"] == "invalid_request"
    assert client.call("POST", "/transfers", BODY, key="k1")[0] == 201


def test_wrong_methods_are_405_in_the_apis_own_shape(running):
    client, _, _ = running
    cases = [(m, "/accounts/acc-1") for m in ("DELETE", "PATCH", "OPTIONS", "POST")]
    cases += [("POST", "/health"), ("PUT", "/metrics"), ("DELETE", "/transfers"), ("GET", "/transfers")]
    for method, path in cases:
        status, headers, body = client.call(method, path, {})
        assert (status, json.loads(body)) == (405, {"error": "method not allowed"}), (method, path)
        assert headers["x-request-id"].startswith("req-") and headers["content-type"] == "application/json"
    status, headers, body = client.call("HEAD", "/health")
    assert status == 405 and body == b"" and headers["x-request-id"]
    metrics = parse_prometheus_text(client.call("GET", "/metrics")[2].decode())
    assert metrics['http_requests_total{method="DELETE",route="/accounts/{id}",status="405"}'] == 1


@pytest.mark.parametrize("line, status", [
    (b"BREW /coffee HTTP/1.1", 501), (b"GET /health extra HTTP/1.1", 400), (b"nonsense", 400),
])
def test_requests_the_http_library_refuses_get_json_and_a_request_id(running, line, status):
    client, _, _ = running
    with Wire(client.port) as wire:
        wire.send(line + b"\r\n\r\n")
        got, headers, body = wire.response()
        assert got == status and json.loads(body)["error"] == "bad_request"
        assert headers["x-request-id"].startswith("req-") and wire.closed()
    metrics = parse_prometheus_text(client.call("GET", "/metrics")[2].decode())
    assert metrics[f'http_requests_total{{method="other",route="unknown",status="{status}"}}'] == 1


def test_request_line_without_a_version_is_answered(running):
    """HTTP/0.9 has no headers and no status line; on Python 3.13 ``http.server`` then hands us a plain dict."""
    client, _, _ = running
    with Wire(client.port) as wire:
        wire.send(b"GET /health\r\n\r\n")
        assert wire.stream.read() == b'{"status":"ok"}'


def test_target_that_is_no_url_is_400_and_the_server_goes_on(running):
    """Bug: ``urlsplit`` raised outside the error handling, so the client got a closed connection."""
    client, _, _ = running
    with Wire(client.port) as wire:
        wire.send(request("GET", "http://[/"))
        status, _, body = wire.response()
        assert status == 400 and json.loads(body)["error"] == "invalid_request"
        wire.send(request("GET", "/health"))
        assert wire.response()[0] == 200


def test_unknown_paths_share_one_metric_series(running):
    client, service, _ = running
    with Wire(client.port) as wire:
        for i in range(300):
            wire.send(request("GET", f"/scan-{i}"))
            assert wire.response()[0] == 404
    lines = [line for line in service.m_requests.expose() if 'status="404"' in line]
    assert lines == ['http_requests_total{method="GET",route="unknown",status="404"} 300']


def test_unexpected_rail_error_is_500_and_never_looks_like_a_client_mistake(caplog):
    """Bug: every ValueError became a 400. When the rail paid and its client then failed to parse the
    answer (a ValueError), our client read "invalid request, nothing happened" and could pay again with
    a new key. It is a 500: retry with the same key."""

    class GarbledRail(ExternalRail):
        garbled = True

        def send(self, *args):
            result = super().send(*args)
            if self.garbled:
                self.garbled = False
                json.loads("<html>")
            return result

    clock = FakeClock(0)
    service = TransferService(rail=GarbledRail(), clock=clock, lease_ms=5_000)
    service.put_account("acme", "acc-1", 10_000)
    server = make_server(service)
    serve_in_background(server)
    client = Client(server.server_address[1])
    try:
        with caplog.at_level(logging.INFO, logger="idempotency"):
            status, headers, body = client.call("POST", "/transfers", BODY, key="k")
        assert status == 500 and json.loads(body) == {"error": "internal_error"}
        lines = [json.loads(r.getMessage()) for r in caplog.records]
        failed = [line for line in lines if line["event"] == "handler_failed"]
        assert [line["request_id"] for line in failed] == [headers["x-request-id"]]
        clock.advance(5_000)
        assert client.call("POST", "/transfers", BODY, key="k")[0] == 201
        assert len(service.rail.movements) == 1 and service.get_account("acme", "acc-1").balance == 9_300
    finally:
        server.shutdown()
        server.server_close()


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
    assert io.BufferedReader(http_api._DeadlineReader(late, 10.0)).read(8) == b"POST ..."
    drip = ScriptedSocket((9.0, b"P"), *[(3.0, b"x")] * 9)
    monkeypatch.setattr(http_api, "time", drip)
    with pytest.raises(TimeoutError):
        io.BufferedReader(http_api._DeadlineReader(drip, 10.0)).read(10)
    assert drip.now == 19.0  # 9 s idle and 10 s for the request, however many bytes came

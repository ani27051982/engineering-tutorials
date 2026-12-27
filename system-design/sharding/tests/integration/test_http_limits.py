"""Integration: what both HTTP servers do with requests that are wrong, unfinished or hostile.

The tests write raw bytes to a socket, because a client library would refuse
to send most of these. Each test also checks that the server still answers.

Author: Animesh Kumar Dubey
"""

import json
import socket
import struct
import sys
import threading
from types import SimpleNamespace

import pytest

from sharding import ConsistentHashRing, ShardedKeyValueStore, http_api, http_base, service
from sharding.clock import VirtualClock
from sharding.http_base import _DeadlineSocketReader

pytestmark = pytest.mark.integration


@pytest.fixture(params=["router service", "simple store"])
def server(request):
    if request.param == "router service":
        srv = service.make_server(service.RouterService())
    else:
        srv = http_api.make_server(ShardedKeyValueStore(ConsistentHashRing(["db-a", "db-b"])))
    http_api.serve_in_background(srv)
    yield srv
    srv.shutdown()
    srv.server_close()


def connect(server):
    return socket.create_connection(server.server_address, timeout=10)


def read_answer(stream):
    """``(status, headers, body)`` of one response, or None when the connection was closed."""
    line = stream.readline()
    if not line:
        return None
    headers = {}
    while (header := stream.readline().strip()):
        name, _, value = header.decode().partition(": ")
        headers[name] = value
    return int(line.split()[1]), headers, json.loads(stream.read(int(headers["Content-Length"])))


def exchange(server, raw):
    """Every answer to ``raw`` until the server closes the connection."""
    with connect(server) as sock, sock.makefile("rb") as stream:
        sock.sendall(raw)
        answers = []
        while (answer := read_answer(stream)) is not None:
            answers.append(answer)
        return answers


def put(path, body, *headers):
    lines = [f"PUT {path} HTTP/1.1", "Host: x", f"Content-Length: {len(body)}", *headers]
    return "\r\n".join(lines).encode() + b"\r\n\r\n" + body


LAST = b"GET /kv/victim HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n"


@pytest.mark.parametrize("first", [b"PUT /nope", b"POST /nope", b"DELETE /kv/other", b"GET /kv/other"])
def test_a_body_is_never_read_as_the_next_request(server, first):
    smuggled = b"DELETE /kv/victim HTTP/1.1\r\nHost: x\r\n\r\n"
    exchange(server, put("/kv/victim", b'{"value": 1}', "Connection: close"))
    head = first + b" HTTP/1.1\r\nHost: x\r\nContent-Length: %d\r\n\r\n" % len(smuggled)
    answers = exchange(server, head + smuggled + LAST)
    assert len(answers) == 2  # the request and LAST, nothing in between
    assert answers[1][0] == 200 and answers[1][2]["value"] == 1


@pytest.mark.parametrize("line", ["Content-Length : %d", "no colon\r\nContent-Length: %d",
                                  "X: a\r\rX: b\r\nContent-Length: %d"])
def test_a_header_line_that_hides_the_length_is_refused(server, line):
    """Bug: Python's parser stops at such a line, so the body ran as the next request."""
    smuggled = b"DELETE /kv/victim HTTP/1.1\r\nHost: x\r\n\r\n"
    exchange(server, put("/kv/victim", b'{"value": 1}', "Connection: close"))
    head = f"GET /kv/other HTTP/1.1\r\nHost: x\r\n{line % len(smuggled)}\r\n\r\n".encode()
    (status, headers, _), = exchange(server, head + smuggled)
    assert (status, headers["Connection"]) == (400, "close")
    assert exchange(server, LAST)[0][2]["value"] == 1


def test_a_request_without_a_version_gets_the_plain_answer(server):
    """HTTP/0.9: no status line and no headers, in either direction. The missing headers must not end in a 500."""
    exchange(server, put("/kv/victim", b'{"value": 1}', "Connection: close"))
    with connect(server) as sock, sock.makefile("rb") as stream:
        sock.sendall(b"GET /kv/victim\r\n\r\n")
        assert json.loads(stream.read())["value"] == 1


@pytest.mark.parametrize("headers, status", [
    ("Content-Length: -1", 400), ("Content-Length: ten", 400), ("Content-Length: +5", 400),
    ("Content-Length: 5\r\nContent-Length: 6", 400), ("X-None: 1", 411), ("Transfer-Encoding: chunked", 411),
    ("Content-Length: 1000001", 413), ("Content-Length: " + "9" * 5000, 413),
], ids=lambda v: str(v)[:40])
def test_a_bad_length_is_refused_and_the_connection_closed(server, headers, status):
    answers = exchange(server, f"PUT /kv/a HTTP/1.1\r\nHost: x\r\n{headers}\r\n\r\n".encode() + b'{"value": 1}')
    assert [(a[0], a[1]["Connection"]) for a in answers] == [(status, "close")] and "error" in answers[0][2]
    assert exchange(server, LAST)[0][0] == 404


def test_a_request_that_never_arrives_does_not_hold_its_thread(server):
    server.RequestHandlerClass.request_timeout_s = 0.5
    for unfinished in (b"GET /kv/a HT", b'PUT /kv/a HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\n{"val'):
        with connect(server) as sock, sock.makefile("rb") as stream:
            sock.sendall(unfinished)
            stream.read()  # returns when the server closes; the client's own limit is 10 s


def test_idle_time_before_a_request_does_not_count_against_it(monkeypatch):
    clock = VirtualClock()
    monkeypatch.setattr(http_base, "time", SimpleNamespace(monotonic=clock.now))
    client, sock = socket.socketpair()
    with client, sock:
        reader, buffer = _DeadlineSocketReader(sock), bytearray(1)
        reader.next_request(10)
        for wait in (9, 9):  # nine seconds idle, then a request that needs nine seconds to arrive
            clock.sleep(wait)
            client.sendall(b"x")
            assert reader.readinto(buffer) == 1
        clock.sleep(1)
        client.sendall(b"x")
        with pytest.raises(TimeoutError):  # ten seconds after its first byte the request is late
            reader.readinto(buffer)


def test_a_body_that_does_not_arrive_in_time_is_a_408(server, monkeypatch):
    real = _DeadlineSocketReader.readinto
    reads = []

    def in_time_once(self, buffer):
        reads.append(1)
        if len(reads) == 2:  # the second read is for the rest of the body
            raise TimeoutError("the request did not arrive in time")
        return real(self, buffer)

    monkeypatch.setattr(_DeadlineSocketReader, "readinto", in_time_once)
    with connect(server) as sock, sock.makefile("rb") as stream:
        sock.sendall(b'PUT /kv/a HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\n{"val')
        status, headers, _ = read_answer(stream)
    assert (status, headers["Connection"]) == (408, "close")


def test_a_client_that_stops_half_way_is_answered_400(server):
    with connect(server) as sock, sock.makefile("rb") as stream:
        sock.sendall(b'PUT /kv/a HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\n{"val')
        sock.shutdown(socket.SHUT_WR)
        assert read_answer(stream)[0] == 400


@pytest.mark.parametrize("body", [
    b"", b"[1]", b'"value"', b'{"nope": 1}', b"{", b"\xff\xfe", b'{"value": NaN}', b'{"value": 1e999}',
    b'{"value": "\\ud800"}', b"[" * 100_000, b'{"value": ' + b"[" * 200 + b"]" * 200 + b"}",
], ids=lambda v: repr(v)[:30])
def test_a_body_that_is_not_a_plain_json_value_is_a_400(server, body):
    answers = exchange(server, put("/kv/victim", body) + LAST)
    assert [a[0] for a in answers] == [400, 404]  # nothing stored, connection still usable


@pytest.mark.parametrize("target", ["/kv/%ff", "/kv/%ed%a0%80", "/kv/a#b", "http://[/kv/a"])
def test_a_key_that_is_not_utf8_or_a_broken_target_is_a_400(server, target):
    answers = exchange(server, put(target, b'{"value": 1}') + LAST)
    assert [a[0] for a in answers] == [400, 404]


def test_raw_and_escaped_utf8_name_the_same_key(server):
    raw = "PUT /kv/caf\u00e9 HTTP/1.1\r\nHost: x\r\nContent-Length: 12\r\n\r\n".encode() + b'{"value": 7}'
    answers = exchange(server, raw + b"GET /kv/caf%C3%A9 HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
    assert [(a[0], a[2]["key"]) for a in answers] == [(200, "caf\u00e9")] * 2


def test_an_unexpected_error_is_logged_and_answered(server, monkeypatch, caplog):
    def broken(*_args, **_kwargs):
        raise RuntimeError("disk on fire")

    monkeypatch.setattr("sharding.query_router.QueryRouter.get", broken)
    monkeypatch.setattr("sharding.store.ShardedKeyValueStore.get", broken)
    with caplog.at_level("INFO", logger="sharding"):
        (status, headers, body), = exchange(server, b"GET /kv/a HTTP/1.1\r\nHost: x\r\n\r\n")
    assert status == 500 and headers["Connection"] == "close" and "fire" not in json.dumps(body)
    assert "disk on fire" in caplog.records[-1].getMessage()


def test_a_client_that_hangs_up_early_is_no_error(server, monkeypatch):
    """Bug: each client that reset its connection left a stack trace in the log."""
    errors, finished = [], threading.Semaphore(0)
    real = server.shutdown_request
    monkeypatch.setattr(server, "handle_error", lambda *args: errors.append(sys.exc_info()[1]))
    monkeypatch.setattr(server, "shutdown_request", lambda sock: (real(sock), finished.release()))
    for sent in (b"GET /kv/a HTTP/1.1\r\nHost: x\r\n\r\n" * 20, b"GET /kv/a HT", b""):
        sock = connect(server)
        sock.sendall(sent)
        # Linger 0: close() resets the connection instead of ending it politely.
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
        sock.close()
        assert finished.acquire(timeout=10)  # its thread is done
    assert errors == [] and exchange(server, LAST)[0][0] == 404

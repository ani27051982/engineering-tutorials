"""Integration: broken, slow and hostile requests get a clean answer and never disturb the next one.

The requests are written byte by byte to a socket, because client libraries refuse to send them.

Author: Animesh Kumar Dubey
"""

import json
import logging
import socket
import time

import pytest

from notifications import FakeClock, NotificationService, UserProfile, sample_registry
from notifications.http_api import MAX_BODY_BYTES, make_server, serve_in_background
from notifications.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


@pytest.fixture
def server():
    service = NotificationService(FakeClock(1_767_614_400_000), sample_registry())
    service.preferences.set_profile(UserProfile("ana", phone="+15550100", push_token="t"))
    srv = make_server(service)
    srv.service = service
    serve_in_background(srv)
    yield srv
    srv.shutdown()
    srv.server_close()


def connect(server):
    return socket.create_connection(("127.0.0.1", server.server_address[1]), timeout=10)


def read_answer(reader, head=False):
    """``(status, headers, body)`` of the next answer on a connection; None when it was closed."""
    line = reader.readline()
    if not line:
        return None
    headers = {}
    while (field := reader.readline().strip()):
        name, _, value = field.decode().partition(":")
        headers[name.lower()] = value.strip()
    body = b"" if head else reader.read(int(headers["content-length"]))
    return int(line.split()[1]), headers, body


def exchange(server, raw, head=False):
    """Send raw bytes; return the first answer and what follows it on the same connection."""
    with connect(server) as sock, sock.makefile("rb") as reader:
        sock.sendall(raw)
        return read_answer(reader, head), reader.read() if head else read_answer(reader)


def request(method, target, body=b"", *extra):
    lines = [f"{method} {target} HTTP/1.1", "Host: x", f"Content-Length: {len(body)}", *extra]
    return "\r\n".join(lines).encode() + b"\r\n\r\n" + body


GET_STATS = b"GET /stats HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n"


@pytest.mark.parametrize("method,target,status", [
    ("POST", "/worker/run", 200), ("GET", "/stats", 200), ("GET", "/elsewhere", 404),
    ("POST", "/dead-letters/j9/redrive", 404)])
def test_unread_body_is_not_taken_for_the_next_request(server, method, target, status):
    """Bug: only some routes read the body. The rest stayed in the keep-alive connection and was
    executed as the next request, which lets a caller smuggle one past a proxy."""
    smuggled = b"PUT /users/evil HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\n\r\n"
    first, second = exchange(server, request(method, target, smuggled) + GET_STATS)
    assert first[0] == status
    assert second[0] == 200 and "queued_jobs" in json.loads(second[2])
    with pytest.raises(KeyError):
        server.service.preferences.profile("evil")


@pytest.mark.parametrize("head,status", [
    (b"Transfer-Encoding: chunked", 411), (b"Content-Length: -1", 400), (b"Content-Length: five", 400),
    (b"Content-Length: +2", 400), (b"Content-Length: 2\r\nContent-Length: 40", 400), (b"Content-Length : 2", 400),
    (b"no colon here\r\nContent-Length: 2", 400), (b"Content-Length: %d" % (MAX_BODY_BYTES + 1), 413),
    (b"X: a\r\rX: b\r\nContent-Length: 2", 400), (b"Content-Length: " + b"9" * 5_000, 413)],
    ids=["chunked", "negative", "word", "sign", "two-lengths", "space-in-name", "broken-header", "too-large",
         "bare-returns", "huge"])
def test_body_without_a_usable_length_is_refused_and_the_connection_closed(server, head, status):
    """Bug: a negative length waited for the end of the connection, a chunked body was left in it,
    and any length was read into memory."""
    first, second = exchange(server, b"POST /notifications HTTP/1.1\r\nHost: x\r\n" + head + b"\r\n\r\n{}")
    assert first[0] == status and first[1]["connection"] == "close"
    assert json.loads(first[2])["request_id"] == first[1]["x-request-id"]
    assert second is None  # closed: the two bytes of the body are not read as a request
    assert exchange(server, GET_STATS)[0][0] == 200


def test_body_shorter_than_its_length_is_refused(server):
    with connect(server) as sock, sock.makefile("rb") as reader:
        sock.sendall(b"POST /worker/run HTTP/1.1\r\nHost: x\r\nContent-Length: 50\r\n\r\n{}")
        sock.shutdown(socket.SHUT_WR)
        status, _, body = read_answer(reader)
        assert status == 400 and "shorter" in json.loads(body)["error"]


def test_client_that_sends_too_slowly_is_cut_off(server):
    """Bug: no time limit at all. Every unfinished request kept one thread for ever, and a limit per
    read alone would start again with every byte."""
    server.RequestHandlerClass.timeout = 1.5  # long enough for a busy machine to send a request in
    with connect(server) as sock, sock.makefile("rb") as reader:
        sock.sendall(b"POST /notifications HTTP/1.1\r\nHost: x\r\nContent-Length: 100000\r\n\r\n")
        sock.settimeout(0.02)
        answered, give_up = False, time.monotonic() + 20
        while not answered and time.monotonic() < give_up:
            sock.send(b" ")  # always faster than the limit per read
            try:
                answered = bool(sock.recv(1, socket.MSG_PEEK))
            except TimeoutError:
                continue
        assert answered  # while we were still sending, not because we stopped
        sock.settimeout(10)
        status, headers, _ = read_answer(reader)
        assert status == 408 and headers["connection"] == "close"
    with connect(server) as idle:
        assert idle.recv(1) == b""  # an idle connection is closed too, without an answer


@pytest.mark.parametrize("raw,status", [
    (request("GET", "http://["), 400),
    (request("POST", "/notifications", b"[" * 100_000), 400),
    (request("POST", "/notifications", b'{"user_id": ' * 50_000), 400),
    (request("POST", "/notifications", b"\xff\xfe"), 400),
    (request("POST", "/notifications", b""), 400),
    (request("POST", "/notifications", b'{"template": "login_code"}'), 400),
    (request("POST", "/notifications", b'{"user_id": ["ana"], "template": "login_code"}'), 400),
    (request("POST", "/notifications", b'{"user_id": "ana", "template": "new_follower", '
                                       b'"variables": {"follower": "\\ud800"}}'), 400),
    (request("POST", "/users/ana/opt-outs", b'{"channel": ""}'), 400),
    (request("POST", "/receipts", b'{"provider": "sms", "provider_message_id": "x", "status": "sent", '
                                  b'"event_at": Infinity}'), 400),
    (request("POST", "/receipts", b'{"provider": "sms", "provider_message_id": "x", "status": "sent", '
                                  b'"event_at": 1' + b"0" * 400 + b"}"), 400),
    (request("GET", "//"), 404),
], ids=["target", "deep-array", "deep-object", "not-unicode", "empty", "no-user", "user-is-a-list", "half-a-character",
        "empty-channel", "infinite-time", "time-too-large", "double-slash"])
def test_bad_input_gets_a_json_error_with_the_request_id(server, raw, status):
    """Bug: a target that cannot be parsed and deeply nested JSON closed the connection without an
    answer; a missing user or template was "404 not found: None"."""
    first, second = exchange(server, raw + GET_STATS)
    assert first[0] == status and second[0] == 200
    error = json.loads(first[2])
    assert error["error"] and error["request_id"] == first[1]["x-request-id"]


def test_unknown_methods_and_broken_request_lines_are_answered_counted_and_logged(server, caplog):
    """Bug: http.server answered these itself: an HTML page, no request id, no log line, no metric."""
    with caplog.at_level(logging.INFO, logger="notifications.http"):
        first, _ = exchange(server, request("PATCH", "/stats", b"{}", "X-Request-ID: trace-9"))
        assert first[0] == 501 and first[1]["x-request-id"] == "trace-9"
        assert "Unsupported method" in json.loads(first[2])["error"]
        head, rest = exchange(server, request("HEAD", "/stats"), head=True)
        assert head[0] == 501 and rest == b""  # an answer to HEAD has no body
        first, _ = exchange(server, b"what is this\r\n\r\n")
        assert first[0] == 400 and first[1]["x-request-id"].startswith("req-")
        for i in range(30):
            assert exchange(server, request(f"X{i}", "/stats"))[0][0] == 501
        text = exchange(server, b"GET /metrics HTTP/1.1\r\nConnection: close\r\n\r\n")[0][2].decode()
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "notifications.http"]
    assert any(line["request_id"] == "trace-9" and line["status"] == 501 for line in lines)
    series = [k for k in parse_prometheus_text(text) if k.startswith("http_requests_total") and '"other"' in k]
    assert len(series) == 2  # one per status, not one per invented method


def test_request_line_without_a_version_gets_the_bare_answer(server):
    """HTTP/0.9: no headers in either direction, so there is no length to check."""
    with connect(server) as sock, sock.makefile("rb") as reader:
        sock.sendall(b"GET /stats\r\n\r\n")
        assert json.loads(reader.read())["queued_jobs"] == 0


def test_unexpected_error_is_a_logged_500_and_the_connection_goes_on(server, caplog):
    """Bug: any other exception closed the connection without an answer."""
    def broken(job, now):
        raise RuntimeError("the observer broke")
    server.service.observers.append(broken)
    server.service.send("ana", "login_code", {"code": "1"}, ["sms"], "urgent")
    with caplog.at_level(logging.INFO, logger="notifications.http"):
        first, second = exchange(server, request("POST", "/worker/run") + GET_STATS)
    assert first[0] == 500 and json.loads(first[2])["error"] == "internal error"  # no details for the client
    assert second[0] == 200
    assert any("the observer broke" in r.getMessage() for r in caplog.records)

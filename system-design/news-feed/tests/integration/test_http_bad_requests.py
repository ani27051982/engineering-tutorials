"""Integration: requests that are broken, hostile or cut short, sent as raw bytes over a socket.

Each one must get a clean JSON answer, must not be able to pose as a second
request, and must leave the server working.

Author: Animesh Kumar Dubey
"""

import json
import logging
import socket
import time

import pytest

from newsfeed import FakeClock, NewsFeedService, scaled_fanout
from newsfeed.http_api import MAX_BODY_BYTES, demo_service, make_server, serve_in_background

pytestmark = pytest.mark.integration


def serve(**options):
    service = NewsFeedService(FakeClock(1_700_000_000_000), fanout_factory=scaled_fanout())
    server = make_server(service, **options)
    serve_in_background(server)
    return server, service


@pytest.fixture
def running():
    server, service = serve()
    yield server.server_address[1], service
    server.shutdown()
    server.server_close()


def request(method, target, body=b"", *headers):
    lines = [f"{method} {target} HTTP/1.1", "Host: test", *headers]
    if not any(h.lower().startswith(("content-length", "transfer-encoding")) for h in headers):
        lines.append(f"Content-Length: {len(body)}")
    return "\r\n".join(lines).encode() + b"\r\n\r\n" + body


def exchange(port, data):
    """Send ``data``, say that nothing more follows, and return every answer as ``(status, headers, body)``."""
    with socket.create_connection(("127.0.0.1", port), timeout=20) as conn:
        conn.sendall(data)
        conn.shutdown(socket.SHUT_WR)
        return read_answers(conn)


def read_answers(conn):
    raw = b""
    while chunk := conn.recv(65_536):
        raw += chunk
    answers = []
    while raw:
        head, _, raw = raw.partition(b"\r\n\r\n")
        status_line, *lines = head.decode().split("\r\n")
        headers = dict(line.split(": ", 1) for line in lines)
        length = int(headers["Content-Length"])
        body, raw = raw[:length], raw[length:]
        answers.append((int(status_line.split()[1]), headers, body.decode()))
    return answers


def one_error(port, data):
    [(status, headers, body)] = exchange(port, data)
    assert headers["Content-Type"] == "application/json" and headers["X-Request-ID"]
    assert isinstance(json.loads(body)["error"], str)
    return status


def still_serves(port):
    [(status, _, _)] = exchange(port, request("GET", "/stats"))
    return status == 200


def test_delete_must_name_the_author_of_the_post(running):
    port, service = running
    post = service.publish("ana", "mine")
    path = f"/posts/{post.post_id}"
    assert one_error(port, request("DELETE", path)) == 400
    assert one_error(port, request("DELETE", f"{path}?author=")) == 400
    assert one_error(port, request("DELETE", f"{path}?author=bo")) == 403
    assert service.store.get(post.post_id) == post
    [(status, _, _)] = exchange(port, request("DELETE", f"{path}?author=ana"))
    assert status == 200 and service.store.get(post.post_id) is None


@pytest.mark.parametrize("method,target,status", [
    ("POST", "/sessions/bo", 200), ("PUT", "/follows/bo/ana", 200), ("DELETE", "/follows/bo/ana", 200),
    ("GET", "/feed/bo", 200), ("POST", "/nowhere", 404), ("DELETE", "/posts/99?author=bo", 404),
])
def test_unread_body_is_never_taken_for_the_next_request(running, method, target, status):
    port, service = running
    post = service.publish("ana", "keep me")
    hidden = f"DELETE /posts/{post.post_id}?author=ana HTTP/1.1\r\nHost: x\r\n\r\n".encode()
    answers = exchange(port, request(method, target, hidden) + request("GET", "/stats"))
    assert [a[0] for a in answers] == [status, 200]  # the two requests we sent, no third one
    assert json.loads(answers[1][2])["posts"] == 1 and service.store.get(post.post_id) == post


@pytest.mark.parametrize("header,status", [
    ("Content-Length: -1", 400), ("Content-Length: abc", 400), ("Content-Length: 1e3", 400),
    ("Content-Length: 5\r\nContent-Length: 6", 400), ("Content-Length: 999", 400),  # longer than what follows
    (f"Content-Length: {MAX_BODY_BYTES + 1}", 413), ("Content-Length: " + "9" * 5_000, 413),
    ("Transfer-Encoding: chunked", 411), ("Transfer-Encoding: chunked\r\nContent-Length: 5", 411),
    ("Content-Length : 30", 400), ("no colon here\r\nContent-Length: 30", 400),
    ("X: a\r\rX: b\r\nContent-Length: 30", 400),
    ("Transfer-Encoding : chunked", 400),  # the parser stops at a broken line and never sees the length
])
def test_body_of_unclear_or_excessive_length_is_refused_and_the_connection_closed(running, header, status):
    port, _ = running
    data = request("POST", "/posts", b'{"author": "ana", "text": "x"}', header)
    answers = exchange(port, data + request("GET", "/stats"))
    assert [a[0] for a in answers] == [status] and answers[0][1]["Connection"] == "close"
    assert "error" in json.loads(answers[0][2]) and still_serves(port)


def test_a_request_without_a_version_gets_the_plain_answer(running):
    """HTTP/0.9: no status line and no headers, in either direction. The missing headers must not end in a 500."""
    port, _ = running
    with socket.create_connection(("127.0.0.1", port), timeout=20) as conn, conn.makefile("rb") as stream:
        conn.sendall(b"GET /stats\r\n\r\n")
        assert json.loads(stream.read())["posts"] == 0
    assert still_serves(port)


def test_answer_reaches_a_client_that_sends_a_huge_body(running):
    port, _ = running
    body = b"x" * 600_000
    assert one_error(port, request("POST", "/posts", body)) == 413


def test_client_that_stops_in_the_middle_of_a_body_gets_a_timeout():
    server, _ = serve(request_timeout_s=1.0)
    port = server.server_address[1]
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=20) as conn:
            conn.sendall(request("POST", "/posts", b'{"author"', "Content-Length: 40"))
            [(status, _, _)] = read_answers(conn)  # we wait, the server gives up
        with socket.create_connection(("127.0.0.1", port), timeout=20) as conn:
            conn.sendall(b"GET /stats HT")
            assert conn.recv(100) == b""  # half a request line: closed without an answer
        assert status == 408 and still_serves(port)
    finally:
        server.shutdown()
        server.server_close()


def test_client_that_drips_its_headers_is_cut_off():
    """Bug: the time limit was one per read. A byte every few seconds started it again, so one
    client could hold a server thread for hours."""
    server, _ = serve(request_timeout_s=1.0)
    port = server.server_address[1]
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=20) as conn:
            conn.sendall(b"GET /stats HTTP/1.1\r\nX-Slow: ")
            conn.settimeout(0.02)
            closed, give_up = False, time.monotonic() + 20
            while not closed and time.monotonic() < give_up:
                try:
                    conn.send(b"a")  # always sooner than the limit
                    closed = conn.recv(1) == b""
                except TimeoutError:
                    continue
                except ConnectionError:
                    closed = True
        assert closed and still_serves(port)
    finally:
        server.shutdown()
        server.server_close()


@pytest.mark.parametrize("body", [
    b"[" * 50_000, b"\xff\xfe", b"not json", b"[]", b"{}", b'{"author": "ana"}',
    b'{"author": "\\ud800", "text": "x"}', b'{"author": "ana", "text": "\\ud800"}',
    b'{"author": "' + b"a" * 101 + b'", "text": "x"}', b'{"author": ["ana"], "text": "x"}',
])
def test_bad_post_body_is_a_400_and_stores_nothing(running, body):
    port, service = running
    assert one_error(port, request("POST", "/posts", body)) == 400
    assert len(service.store) == 0 and still_serves(port)


@pytest.mark.parametrize("body", [
    {"post_id": 1}, {"user": "", "post_id": 1}, {"user": "bo"}, {"user": "bo", "post_id": 1.9},
    {"user": "bo", "post_id": True}, {"user": "bo", "post_id": "1"}, {"user": "bo", "post_id": [1]},
])
def test_like_needs_a_user_and_a_whole_post_id(running, body):
    port, service = running
    service.publish("ana", "x")
    assert one_error(port, request("POST", "/likes", json.dumps(body).encode())) == 400
    assert one_error(port, request("POST", "/likes", b'{"user": "bo", "post_id": 1e999}')) == 400
    assert service.ranker.affinity.interactions("bo", "ana") == 0


def test_targets_that_cannot_be_parsed_and_names_that_nobody_can_have(running):
    port, _ = running
    assert one_error(port, request("GET", "http://[/feed/bo")) == 400
    assert one_error(port, request("GET", "/feed/a%2Fb")) == 400
    assert one_error(port, request("GET", f"/feed/{'a' * 101}")) == 400
    assert one_error(port, request("POST", "/sessions/a%2Fb")) == 400


def test_what_http_server_refuses_itself_is_answered_logged_and_counted_like_our_errors(running, caplog):
    port, service = running
    with caplog.at_level(logging.INFO, logger="newsfeed.http"):
        assert one_error(port, request("PATCH", "/posts", b"{}", "X-Request-ID: patch-1")) == 501
        assert one_error(port, request("BREW1", "/posts")) == 501
        assert one_error(port, b"nonsense\r\n\r\n") == 400
        # Broken second request on a connection: it must not be reported under the first one's id.
        answers = exchange(port, request("GET", "/stats", b"", "X-Request-ID: first") + b"nonsense\r\n\r\n")
    assert [a[0] for a in answers] == [200, 400] and answers[1][1]["X-Request-ID"].startswith("req-")
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "newsfeed.http"]
    assert lines[0]["request_id"] == "patch-1" and lines[0]["status"] == 501
    requests = service.m_requests
    assert requests.value(method="other", route="unknown", status="501") == 2  # not one series per invented method
    assert requests.value(method="other", route="unknown", status="400") == 2


def test_a_bug_in_the_service_is_a_logged_500_and_the_connection_goes_on(running, caplog):
    port, service = running
    service.stats = lambda: 1 / 0
    answers = exchange(port, request("GET", "/stats") + request("GET", "/feed/bo"))
    assert [a[0] for a in answers] == [500, 200]
    assert json.loads(answers[0][2]) == {"error": "internal error"}
    assert any(r.exc_info and r.exc_info[0] is ZeroDivisionError for r in caplog.records)


def test_make_run_serves_the_hot_cache_the_30_ms_timeout_and_the_breaker():
    service = demo_service()
    try:
        assert service.fanout.hot.ttl_ms == 250
        assert service.pipeline.timeout_ms == 30
        assert (service.pipeline.breaker.failures, service.pipeline.breaker.cooldown_ms) == (5, 1_000)
    finally:
        service.stop_workers()

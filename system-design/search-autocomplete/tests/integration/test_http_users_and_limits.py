"""Integration: who may read a history, and requests that a browser would not send, over real HTTP.

The raw requests go over a plain socket, byte for byte.

Author: Animesh Kumar Dubey
"""

import http.client
import json
import logging
import socket
import urllib.parse

import pytest

from autocomplete.aggregation import DAY_MS
from autocomplete.clock import FakeClock
from autocomplete.http_api import MAX_BODY_BYTES, make_server, serve_in_background
from autocomplete.identity import UserTokens
from autocomplete.metrics import parse_prometheus_text
from autocomplete.scaled import ScaledAutocomplete
from autocomplete.workload import DAY0_MS, query_log

pytestmark = pytest.mark.integration

TOKENS = UserTokens.random()
FOLLOW_UP = b"GET /suggest?q=wea HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n"
#: Rides in the body of a request whose length is hidden: it must never run.
HIDDEN = b"POST /rollback HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\n\r\n"


def start(**kw):
    service = ScaledAutocomplete(FakeClock(DAY0_MS + 7 * DAY_MS - 3_600_000), shards=4, replicas_per_shard=2)
    service.ingest(query_log())
    service.rebuild()
    server = make_server(service, tokens=TOKENS, **kw)
    serve_in_background(server)
    return service, server


@pytest.fixture
def running():
    service, server = start()
    yield service, server.server_address[1]
    server.shutdown()
    server.server_close()


def call(port, path, body=None, user=None, headers=None):
    """One request; ``user`` adds that user's token. Returns (status, headers, JSON body)."""
    auth = {"Authorization": f"Bearer {TOKENS.issue(user)}"} if user else {}
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
    conn.request("GET" if body is None else "POST", path, body=None if body is None else json.dumps(body),
                 headers={**auth, **(headers or {})})
    resp = conn.getresponse()
    out = resp.status, dict(resp.headers), json.loads(resp.read())
    conn.close()
    return out


def raw(port, *parts):
    """Send ``parts`` on one connection and return everything the server says until it closes."""
    with socket.create_connection(("127.0.0.1", port), timeout=30) as s:
        for part in parts:
            s.sendall(part)
        out = b""
        while chunk := s.recv(65_536):
            out += chunk
    return out


def sources(body):
    return {s["query"]: s["source"] for s in body["suggestions"]}


# -- users ------------------------------------------------------------------------------------
def test_only_the_user_s_own_token_opens_a_history(running):
    """Bug: the user was whatever ?user= said, so anybody could read ana's searches by typing her name."""
    _, port = running
    assert call(port, "/queries", {"query": "weather in paris", "user": "ana"}, user="ana")[0] == 202
    status, _, mine = call(port, "/suggest?q=we&user=ana", user="ana")
    assert status == 200 and sources(mine)["weather in paris"] == "history"
    for kw in ({}, {"user": "bo"}, {"headers": {"Authorization": "Bearer "}},
               {"headers": {"Authorization": "Basic " + TOKENS.issue("ana")}}):
        for path in ("/suggest?q=we&user=ana", "/suggest?q=&user=ana"):
            status, headers, body = call(port, path, **kw)
            assert status == 401 and headers["WWW-Authenticate"] == "Bearer" and "suggestions" not in body
    assert "weather in paris" not in sources(call(port, "/suggest?q=we")[2])


def test_made_up_names_cannot_push_a_phrase_into_trending(running):
    """Bug: trending counts distinct users, and the names were chosen by the caller: one script was a crowd."""
    service, port = running
    for i in range(30):
        assert call(port, "/queries", {"query": "buy pills cheap", "user": f"crowd-{i}"})[0] == 401
        assert call(port, "/queries", {"query": "buy pills cheap", "user": f"crowd-{i}"}, user="mallory")[0] == 401
    assert call(port, "/queries", {"query": "buy pills cheap"})[0] == 202  # without a user: counted for the log only
    service.clock.advance(60_000)
    assert service.trending.trending() == [] and call(port, "/suggest?q=buy")[2]["suggestions"] == []


def test_a_user_name_has_a_length_limit(running):
    service, port = running
    assert call(port, "/queries", {"query": "x", "user": "u" * 64}, user="u" * 64)[0] == 202
    assert call(port, "/queries", {"query": "x", "user": "u" * 65}, user="u" * 65)[0] == 400
    assert len(service.history) == 1


# -- requests that need care ------------------------------------------------------------------
@pytest.mark.parametrize("request_bytes, status", [
    (b"GET http://[/suggest?q=w HTTP/1.1\r\nHost: x\r\n\r\n", 400),
    (b"POST /queries HTTP/1.1\r\nHost: x\r\nContent-Length: abc\r\n\r\n{\"query\":\"x\"}", 400),
    (b"POST /queries HTTP/1.1\r\nHost: x\r\nContent-Length: -5\r\n\r\n{\"query\":\"x\"}", 400),
    (b"POST /queries HTTP/1.1\r\nHost: x\r\nContent-Length: 3\r\nContent-Length: 13\r\n\r\n{\"query\":\"x\"}", 400),
    (b"POST /queries HTTP/1.1\r\nHost: x\r\nContent-Length : 55\r\n\r\n" + HIDDEN, 400),
    (b"POST /queries HTTP/1.1\r\nHost: x\r\nno colon\r\nContent-Length: 55\r\n\r\n" + HIDDEN, 400),
    (b"POST /queries HTTP/1.1\r\nX: a\r\rX: b\r\nContent-Length: 55\r\n\r\n" + HIDDEN, 400),
    (b"POST /queries HTTP/1.1\r\n Content-Length: 55\r\n\r\n" + HIDDEN, 400),
    (b"POST /queries HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\nd\r\n{\"query\":\"x\"}\r\n0\r\n\r\n", 411),
    (b"POST /queries HTTP/1.1\r\nHost: x\r\nContent-Length: 1000000000\r\n\r\n{", 413),
    (b"POST /queries HTTP/1.1\r\nHost: x\r\nContent-Length: 200000\r\n\r\n" + b"x" * 200_000, 413),
])
def test_a_body_that_cannot_be_read_is_answered_and_ends_the_connection(running, request_bytes, status):
    """Bug: the bytes left in the socket were parsed as the next request, or the request got no answer at all."""
    _, port = running
    out = raw(port, request_bytes, FOLLOW_UP)
    assert out.startswith(b"HTTP/1.1 %d " % status) and out.count(b"HTTP/1.1") == 1
    head, _, body = out.partition(b"\r\n\r\n")
    assert b"Connection: close" in head and b"X-Request-ID: req-" in head and json.loads(body)["error"]
    assert call(port, "/suggest?q=wea")[0] == 200


def test_a_request_without_a_version_gets_the_plain_answer(running):
    """HTTP/0.9: no status line and no headers, in either direction. The missing headers must not end in a 500."""
    _, port = running
    assert json.loads(raw(port, b"GET /suggest?q=wea\r\n\r\n"))["suggestions"]


def test_a_multipart_request_is_not_a_broken_header(running):
    """Python's parser also calls it a defect when it sees no multipart body: that says nothing about the headers."""
    _, port = running
    kind = {"Content-Type": "multipart/form-data; boundary=x"}
    assert call(port, "/queries", {"query": "weather"}, headers=kind)[0] == 202


def test_deeply_nested_json_gets_a_400(running):
    """Bug: the parser's RecursionError ended the connection without an answer, a log line or a count."""
    service, port = running
    body = b"[" * MAX_BODY_BYTES
    out = raw(port, b"POST /queries HTTP/1.1\r\nHost: x\r\nContent-Length: %d\r\n\r\n" % len(body) + body, FOLLOW_UP)
    answers = out.split(b"HTTP/1.1 ")[1:]
    assert [a[:3] for a in answers] == [b"400", b"200"]  # the body was read, so the connection goes on
    m = parse_prometheus_text(service.registry.expose())
    assert m['http_requests_total{method="POST",route="/queries",status="400"}'] == 1


def test_text_that_is_not_valid_unicode_gets_an_answer(running):
    _, port = running
    odd = {"query": "weather", "user": "\ud800"}
    assert call(port, "/queries", odd, headers={"Authorization": "Bearer x"})[0] == 400
    assert call(port, "/queries", {"query": "wea\ud800ther"})[2] == {"logged": "wea ther"}


def test_an_unexpected_error_is_a_logged_500(running, caplog, monkeypatch):
    service, port = running

    def broken(*args, **kwargs):
        raise KeyError("boom")

    monkeypatch.setattr(service, "suggest", broken)
    with caplog.at_level(logging.INFO, logger="autocomplete.http"):
        status, headers, body = call(port, "/suggest?q=w")
    assert status == 500 and body == {"error": "internal error"} and headers["X-Request-ID"]
    assert any(r.exc_info for r in caplog.records)  # the reason is in the log, not in the answer


@pytest.mark.parametrize("drip", [False, True])
def test_a_request_that_does_not_arrive_in_time_frees_its_thread(drip):
    """Bug: a client that announced a body and sent one byte held a server thread for ever.
    With a timeout per read, one more byte now and then would still hold it."""
    _, server = start(request_timeout_s=1.0)
    try:
        with socket.create_connection(server.server_address, timeout=0.1) as s:
            s.sendall(b"POST /queries HTTP/1.1\r\nHost: x\r\nContent-Length: 60000\r\n\r\n{")
            out, open_ = b"", True
            for _ in range(600):  # ends as soon as the server closes; about a minute at most
                try:
                    chunk = s.recv(65_536)
                    out += chunk
                    open_ = bool(chunk)
                    if not open_:
                        break
                except TimeoutError:
                    if drip:
                        s.sendall(b"x")
                except ConnectionError:  # closed while the last byte was on its way
                    open_ = False
                    break
        assert not open_ and out.startswith(b"HTTP/1.1 408 ")
    finally:
        server.shutdown()
        server.server_close()


def test_suggest_latency_has_its_own_histogram_without_edge_hits(running):
    """Bug: the only latency histogram mixed /suggest with rebuilds and scrapes, so the p99 objective had no metric."""
    service, port = running
    call(port, "/suggest?q=we")  # a miss
    call(port, "/suggest?q=we")  # an edge hit: the origin did no work
    call(port, "/suggest?" + urllib.parse.urlencode({"q": "weather r"}))
    call(port, "/shards")
    m = parse_prometheus_text(service.registry.expose())
    assert m["suggest_origin_duration_seconds_count"] == 2 and m["http_request_duration_seconds_count"] == 4

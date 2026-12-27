"""Integration: requests that used to end without an answer, hang a thread or stop the whole service.

Every one of them is ordinary bad input. It must get a clean error, be counted and logged, and
leave the server answering.

Author: Animesh Kumar Dubey
"""

import json
import logging
import re
from urllib.parse import quote

import pytest

from stores import http_api, linregex
from stores.metrics import parse_prometheus_text
from tests.integration.conftest import T0

pytestmark = pytest.mark.integration


def statuses(reply: bytes) -> list[int]:
    return [int(status) for status in re.findall(rb"HTTP/1\.1 (\d{3}) ", reply)]  # a second answer starts in mid-line


@pytest.mark.parametrize("method,path,body", [
    ("POST", "/write", b'{"series":[{"labels":{"__name__":"m"},"samples":[[1,1%s]]}]}' % (b"0" * 400)),
    ("POST", "/write", {"series": [{"labels": {"__name__": "m", "a": "\ud800"}, "samples": [[T0, 1]]}]}),
    ("POST", "/write", {"series": [{"labels": {"__name__": "m"}, "samples": [[10**30, 1]]}]}),
    ("POST", "/docs", b"[" * 100_000),
    ("POST", "/docs", {"id": "a", "body": "x", "routing": "\udfff"}),
    ("GET", "/query?q=" + quote("quantile(2, m)"), None),
    ("GET", "/query?q=" + quote("sum(" * 2_000 + "m" + ")" * 2_000), None),
    ("GET", "/query?q=" + quote("increase(m[" + "9" * 400 + "d])") + f"&time={T0 + 1}", None),
    ("GET", "/query?q=" + quote('m{a=~"(a+)+b|\\1"}'), None),
    pytest.param("GET", "/query?q=" + quote("m{" + 'a=~"b.*",' * 100 + "}"), None, id="100-matchers"),
])
def test_bad_input_is_answered_with_400(running, method, path, body):
    client, service, _ = running
    client.call("POST", "/write", {"series": [{"labels": {"__name__": "m", "a": "b"}, "samples": [[T0, 1], [T0 + 1, 2]]}]})
    status, headers, out = client.call(method, path, body)
    assert status == 400 and out["error"] and headers["x-request-id"]
    assert client.call("GET", "/health")[0] == 200 and service.tsdb.active_series == 1


def test_a_target_that_is_no_url_is_answered_with_400(running):
    client, _, _ = running
    reply = client.raw(b"GET http://[ HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
    assert statuses(reply) == [400] and b"bad_target" in reply


def test_a_label_pattern_must_not_take_exponential_time(running):
    """Bug: =~ used re, which backtracks. (a+)+b against 40 letters held the service lock for days."""
    client, _, _ = running
    client.call("POST", "/write", {"series": [{"labels": {"__name__": "m", "a": "a" * 40}, "samples": [[T0, 1]]}]})
    assert client.call("GET", "/query?q=" + quote('m{a=~"(a+)+b"}'))[2]["data"]["result"] == []
    assert len(client.call("GET", "/query?q=" + quote('m{a=~"(a+)+"}'))[2]["data"]["result"]) == 1


def test_a_pattern_that_needs_too_many_steps_is_refused(running, monkeypatch):
    """Time that only grows with the text is still too long when each letter means a new set of places."""
    monkeypatch.setattr(linregex, "MAX_WORK", 200)
    client, _, _ = running
    client.call("POST", "/write", {"series": [{"labels": {"__name__": "m", "id": i}, "samples": [[T0, 1]]}
                                              for i in ("3fa8c0de91b7", "b07d5e21ffac", "9c44ab0e7d18")]})
    status, _, out = client.call("GET", "/query?q=" + quote('m{id=~".*[a-f].{0,30}x"}'))
    assert status == 422 and out["error"] == "query_limit"
    assert len(client.call("GET", "/query?q=" + quote('m{id=~".*c.*"}'))[2]["data"]["result"]) == 3


def test_bytes_that_are_not_utf_8_store_nothing_of_the_request(running):
    """Python's json reads half a surrogate pair out of raw bytes too; the first series was stored, then came the 400."""
    client, service, _ = running
    body = (b'{"series":[{"labels":{"__name__":"m"},"samples":[[%d,1]]},'
            b'{"labels":{"__name__":"m","a":"\xed\xa0\x80"},"samples":[[%d,1]]}]}' % (T0, T0))
    assert client.call("POST", "/write", body)[0] == 400 and service.tsdb.active_series == 0
    assert client.call("POST", "/docs", b'{"id":"a","title":"\xed\xa0\x80"}')[0] == 400


@pytest.mark.parametrize("head,status", [
    (b"Content-Length: abc", 400), (b"Content-Length: -1", 400), (b"Content-Length: +2", 400),
    (b"Content-Length: 2\r\nContent-Length: 3", 400), (b"Content-Length: " + b"9" * 5_000, 413),
    (b"Content-Length : 48", 400), (b"no colon\r\nContent-Length: 48", 400),  # Python's parser stops there
    (b"X: a\r\rX: b\r\nContent-Length: 48", 400),
    (b"Content-Length: 8388609", 413), (b"Transfer-Encoding: chunked", 411),
])
def test_a_body_without_a_usable_length_is_refused_and_the_connection_closed(running, head, status):
    """The bytes after such a head could be anything, so they must not be read as a second request."""
    client, _, _ = running
    reply = client.raw(b"POST /write HTTP/1.1\r\nHost: x\r\n" + head + b"\r\n\r\n",
                       b"1c\r\nGET /health HTTP/1.1\r\nHost: x\r\n\r\n0\r\n\r\n", half_close=True)
    assert statuses(reply) == [status] and b"connection: close" in reply.lower()


def test_a_delete_hidden_behind_a_broken_header_line_is_not_carried_out(running):
    """Bug: the length of the body was lost, so the body ran as the next request."""
    client, _, _ = running
    client.call("POST", "/docs", {"id": "a", "title": "kept"})
    hidden = b"DELETE /docs/a HTTP/1.1\r\nHost: x\r\n\r\n"
    head = b"GET /health HTTP/1.1\r\nHost: x\r\nContent-Length : %d\r\n\r\n" % len(hidden)
    assert statuses(client.raw(head, hidden, half_close=True)) == [400]
    assert client.call("GET", "/docs/a")[0] == 200


def test_a_request_without_a_version_gets_the_plain_answer(running):
    """HTTP/0.9: no status line and no headers, in either direction. It used to end without an answer."""
    client, _, _ = running
    assert json.loads(client.raw(b"GET /health\r\n\r\n"))["status"] == "ok"


def test_a_large_refused_body_still_gets_its_answer(running):
    client, _, _ = running
    head = b"POST /write HTTP/1.1\r\nHost: x\r\nContent-Length: 9000000\r\n\r\n"
    assert statuses(client.raw(head, b"x" * 9_000_000)) == [413]


def test_a_body_that_stops_arriving_is_given_up(make_running, monkeypatch):
    """Bug: without a timeout every half-sent request kept its thread for ever."""
    monkeypatch.setattr(http_api, "REQUEST_TIMEOUT_S", 1.0)
    client, _, _ = make_running()
    head = b"POST /write HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\nab"
    assert statuses(client.raw(head)) == [408]
    assert client.raw(b"POST /wri") == b""  # not even a whole request line: closed without an answer
    assert statuses(client.raw(head, half_close=True)) == [400]


def test_requests_that_cannot_be_parsed_get_our_error_shape_and_are_counted(running):
    client, _, _ = running
    for request, status in ((b"BREW /tea HTTP/1.1\r\nHost: x\r\n\r\n", 501), (b"what is this\r\n\r\n", 400)):
        reply = client.raw(request)
        assert f" {status} ".encode() in reply and json.loads(reply.split(b"\r\n\r\n")[1])["error"] == "bad_request"
        assert b"X-Request-ID: req-" in reply
    m = parse_prometheus_text(client.call("GET", "/metrics")[2])
    assert m['http_requests_total{method="other",route="unknown",status="501"}'] == 1


def test_an_unexpected_error_is_answered_with_500_and_logged(running, caplog, monkeypatch):
    client, service, _ = running

    def broken():
        raise RuntimeError("a bug")

    monkeypatch.setattr(service, "status", broken)
    with caplog.at_level(logging.INFO, logger="stores"):
        status, _, out = client.call("GET", "/health", headers={"X-Request-ID": "r-1"})
    assert status == 500 and out["error"] == "internal" and "a bug" not in json.dumps(out)
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "stores.http"]
    assert [(x["event"], x["request_id"]) for x in lines] == [("unhandled_error", "r-1"), ("http_request", "r-1")]
    assert "a bug" in lines[0]["trace"] and client.call("GET", "/metrics")[0] == 200

"""Integration: odd, broken and hostile requests get a clean answer and never stop the server.

Raw sockets, because an HTTP library refuses to send most of these.

Author: Animesh Kumar Dubey
"""

import json
import socket
import threading

import pytest

from photofeed import http_api
from photofeed.client import sample_photo
from tests.integration.conftest import signed

pytestmark = pytest.mark.integration


def raw(client, data, half_close=False):
    """Send bytes, read until the server closes; returns the whole answer."""
    with socket.create_connection(("127.0.0.1", client.port), timeout=10) as s:
        s.sendall(data)
        if half_close:
            s.shutdown(socket.SHUT_WR)
        out = b""
        while chunk := s.recv(65_536):
            out += chunk
        return out


def answers(out):
    """Status codes of every answer in ``out``."""
    return [int(part[:3]) for part in out.split(b"HTTP/1.1 ")[1:]]


def head(line, *headers):
    return ("\r\n".join([line, "Host: x", *headers]) + "\r\n\r\n").encode()


HIDDEN = head("POST /users HTTP/1.1", "Content-Length: 19") + b'{"username": "eve"}'


@pytest.mark.parametrize("request_bytes,status,code", [
    (head("GET http://[ HTTP/1.1"), 400, "bad_target"),
    (head("POST /users HTTP/1.1", "Content-Length: -5"), 400, "bad_content_length"),
    (head("POST /users HTTP/1.1", "Content-Length: ten"), 400, "bad_content_length"),
    (head("POST /users HTTP/1.1", "Content-Length: 1_0"), 400, "bad_content_length"),
    (head("POST /users HTTP/1.1", "Content-Length: 2", "Content-Length: 30"), 400, "bad_content_length"),
    (head("POST /users HTTP/1.1", "Content-Length: 99999999999999"), 413, "body_too_large"),
    (head("POST /users HTTP/1.1", "Transfer-Encoding: chunked") + b"0\r\n\r\n", 411, "length_required"),
    (head("PUT /uploads/up1?expires=1&max=1&sig=x HTTP/1.1"), 411, "length_required"),
    (head("BREW /health HTTP/1.1"), 501, "unknown_method"),
    (head("GET /health HTTP/1.1 and more"), 400, "bad_request"),
    (b"GET /health\r\n\r\n", 400, "bad_request"),
    # http.server stops at such a line and never sees the length: the body would be served as a second request
    (head("GET /health HTTP/1.1", "no colon", f"Content-Length: {len(HIDDEN)}") + HIDDEN, 400, "bad_headers"),
    (head("GET /health HTTP/1.1", f"Content-Length : {len(HIDDEN)}") + HIDDEN, 400, "bad_headers"),
    (head("GET /health HTTP/1.1", "X: a\r\rX: b", f"Content-Length: {len(HIDDEN)}") + HIDDEN, 400, "bad_headers"),
], ids=["target", "negative", "text", "underscore", "two lengths", "huge", "chunked", "no length", "verb", "line",
        "HTTP/0.9", "line without a colon", "space before the colon", "bare carriage returns"])
def test_a_request_that_cannot_be_read_is_refused_and_the_connection_closed(running, request_bytes, status, code):
    client, _, _ = running
    out = raw(client, request_bytes)
    top, _, body = out.partition(b"\r\n\r\n")
    assert answers(out) == [status] and json.loads(body)["error"] == code
    assert b"X-Request-ID: req-" in top and b"Connection: close" in top
    assert client.call("GET", "/health")[0] == 200
    metrics = client.call("GET", "/metrics")[2].decode()
    assert f'status="{status}"' in metrics and "BREW" not in metrics  # counted, without a label of the client's


def test_a_chunked_body_is_never_taken_for_the_next_request(running):
    client, _, _ = running
    hidden = head("POST /users HTTP/1.1", "Transfer-Encoding: chunked") + head("GET /health HTTP/1.1")
    assert answers(raw(client, hidden)) == [411]


def test_an_upload_that_breaks_off_is_not_stored(running):
    client, svc, _ = running
    ann = client.user("ann")
    photo = sample_photo("cut")
    up = client.call("POST", "/uploads", {"user_id": ann, "size_bytes": len(photo)})[2]
    out = raw(client, head(f"PUT {up['url']} HTTP/1.1", f"Content-Length: {len(photo)}") + photo[:200],
              half_close=True)
    assert answers(out) == [400] and b"incomplete_body" in out
    assert svc.uploads[up["upload_id"]]["state"] == "pending" and svc.store.keys("uploads/") == []
    assert client.call("PUT", up["url"], raw=photo)[0] == 200  # the phone sends it again


def test_a_client_that_stops_in_the_middle_is_cut_off(monkeypatch, make_running):
    monkeypatch.setattr(http_api, "SOCKET_TIMEOUT_S", 1.0)
    client, _, _ = make_running()
    out = raw(client, head("POST /users HTTP/1.1", "Content-Length: 100") + b"{")  # returns only if the server closes
    assert answers(out) == [408]
    assert raw(client, b"POST /users HT") == b""  # not even a request line: closed without an answer
    assert client.call("GET", "/health")[0] == 200


def test_an_oversized_upload_gets_its_answer(make_running):
    client, svc, _ = make_running(max_upload_bytes=200_000)
    ann = client.user("ann")
    assert client.call("POST", "/uploads", {"user_id": ann, "size_bytes": 200_001})[0] == 413
    up = client.call("POST", "/uploads", {"user_id": ann, "size_bytes": 200_000})[2]
    st, _, body = client.call("PUT", up["url"], raw=b"x" * 3_000_000)  # far more than fits in the socket buffers
    assert st == 413 and body["error"] == "body_too_large"
    assert svc.m_uploads.value(result="too_large") == 2
    metrics = client.call("GET", "/metrics")[2].decode()
    assert 'http_requests_total{method="PUT",route="/uploads/{id}",status="413"} 1' in metrics
    assert client.call("PUT", up["url"], raw=b"x" * 200_000)[0] == 200  # exactly what was signed


@pytest.mark.parametrize("method,path,status", [
    ("GET", "/feed?viewer_id=1&limit=%C2%B2", 400),  # superscript two: a digit for isdigit(), not for int()
    ("GET", "/feed?viewer_id=1&limit=--5", 400),
    ("GET", "/feed?viewer_id=%C2%B2", 400),
    ("GET", "/feed/new?viewer_id=1&since=" + "9" * 5_000, 400),
    ("GET", "/posts/" + "9" * 5_000 + "?viewer_id=1", 404),
    ("DELETE", "/posts/1/likes?user_id=1&seq=%C2%B2", 400),
    ("PUT", "/uploads/up1?expires=99&max=5&sig=%C3%A9", 403),
    ("GET", "/media/" + "a" * 64 + "/feed?expires=99&sig=%C3%A9", 403),
], ids=["limit", "two signs", "viewer", "long since", "long id", "seq", "upload sig", "media sig"])
def test_strange_digits_and_signatures_are_client_errors(running, method, path, status):
    client, _, _ = running
    assert client.call(method, path, raw=b"x" if method == "PUT" else None)[0] == status


@pytest.mark.parametrize("body", [b"[" * 100_000, b'{"username": "\\ud800"}', b'{"username": ' + b"1" * 5_000 + b"}"],
                         ids=["nested", "half a surrogate pair", "5,000 digits"])
def test_json_that_is_no_usable_text_is_400(running, body):
    client, _, _ = running
    st, _, out = client.call("POST", "/users", raw=body)
    assert st == 400 and out["error"] in ("bad_json", "bad_username")


@pytest.mark.parametrize("body", [{}, {"privat": True}, {"private": "false"}, {"private": 1}, {"private": None}])
def test_privacy_needs_a_real_boolean(running, body):
    client, svc, _ = running
    ann = client.user("ann", private=True)
    st, _, out = client.call("POST", f"/users/{ann}/privacy", body)
    assert (st, out["error"]) == (400, "bad_private")
    assert svc.graph.get(int(ann)).private  # a mistake must never open a private account
    assert client.call("POST", "/users", {"username": "bob", "private": "false"})[0] == 400


def test_a_bad_node_name_does_not_break_rebalancing(running):
    client, _, _ = running
    client.user("ann")
    assert [client.call("POST", "/admin/rebalance", {"add_node": n})[0] for n in (["x"], 7, "db-0")] == [400, 400, 409]
    assert client.call("POST", "/admin/rebalance")[0] == 200


def test_head_answers_like_get_without_the_body(running):
    client, _, _ = running
    out = raw(client, head("HEAD /health HTTP/1.1", "Connection: close"))
    assert answers(out) == [200] and out.endswith(b"\r\n\r\n") and b"Content-Length: 15\r\n" in out
    assert client.call("OPTIONS", "/feed")[0] == 405


def test_the_background_thread_survives_an_error(running, monkeypatch):
    _, svc, _ = running
    rounds, again = [], threading.Event()

    def tick():
        rounds.append(1)
        if len(rounds) == 1:
            raise KeyError("a bug")
        again.set()

    monkeypatch.setattr(svc, "tick", tick)
    stop = http_api.start_workers(svc, 0.001)
    try:
        assert again.wait(10)
    finally:
        stop.set()


def test_the_served_secret_is_not_the_one_in_the_repository(running):
    _, svc, _ = running
    one, two = http_api.demo_service(), http_api.demo_service()
    path = "/media/" + "a" * 64 + "/feed"
    signatures = {signed(s.cdn.signed_url(path, 0))[2] for s in (svc, one, two)}
    assert len(signatures) == 3

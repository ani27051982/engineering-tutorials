"""Integration: requests that are broken, unfinished or too large, written byte by byte to a real socket.

Each of them must get one clean JSON answer with a request id, and must not
hold a server thread or be read as the start of the next request.

Author: Animesh Kumar Dubey
"""

import json
import socket

import pytest

from hotel.http_api import MAX_BODY_BYTES, make_server, serve_in_background
from hotel.live import LiveService
from tests.integration.conftest import Client, booking, fast_config

pytestmark = pytest.mark.integration


@pytest.fixture(scope="module")
def server():
    """One server for the whole file; a request has 2 s to arrive (10 s in the real one)."""
    live = LiveService(fast_config()).start()
    srv = make_server(live, request_timeout_s=2.0)
    serve_in_background(srv)
    yield Client(srv.server_address[1])
    srv.shutdown()
    srv.server_close()
    live.stop()


def raw(client, data: bytes):
    """Send ``data`` and read until the server closes: the answers as (status, headers, payload)."""
    with socket.create_connection(("127.0.0.1", client.port), timeout=20) as s:
        s.sendall(data)
        got = b""
        while chunk := s.recv(65_536):
            got += chunk
    answers = []
    while got:
        head, _, got = got.partition(b"\r\n\r\n")
        lines = head.decode().split("\r\n")
        headers = {k.lower(): v for k, v in (line.split(": ", 1) for line in lines[1:])}
        n = int(headers["content-length"])
        payload, got = got[:n], got[n:]
        answers.append((int(lines[0].split()[1]), headers, json.loads(payload)))
    return answers


def post(headers: str, data: bytes = b"", target: str = "/holds") -> bytes:
    return f"POST {target} HTTP/1.1\r\nHost: x\r\n{headers}\r\n".encode() + data


def hides_its_length(headers: str) -> bytes:
    """A harmless GET whose body is a second request; ``http.server`` stops at the bad line and misses the length."""
    hidden = post("Content-Length: 22\r\n", b'{"payment_down": true}', "/admin/faults")
    return f"GET /health HTTP/1.1\r\nHost: x\r\n{headers.format(len(hidden))}\r\n\r\n".encode() + hidden


@pytest.mark.parametrize("request_bytes,status", [
    (post("Content-Length: -1\r\n"), 400),
    (post("Content-Length: abc\r\n", b"GET /health HTTP/1.1\r\n\r\n"), 400),
    (post("Content-Length: 5\r\nContent-Length: 2\r\n", b"{}"), 400),
    (post(f"Content-Length: {MAX_BODY_BYTES + 1}\r\n", b"GET /health HTTP/1.1\r\n\r\n"), 413),
    (post("Transfer-Encoding: chunked\r\n", b"2\r\n{}\r\n0\r\n\r\n"), 411),
    (post("Content-Length: 10\r\n", b"{"), 408),  # the other nine bytes never come
    (b"PATCH /reservations HTTP/1.1\r\nHost: x\r\n\r\n", 501),
    (b"one-word\r\n", 400),
    (hides_its_length("no colon\r\nContent-Length: {}"), 400),
    (hides_its_length("Content-Length : {}"), 400),
    (hides_its_length("X: a\r\rX: b\r\nContent-Length: {}"), 400),
], ids=["negative", "not-a-number", "two-lengths", "too-large", "chunked", "unfinished", "patch", "bad-line",
        "line-without-a-colon", "space-before-the-colon", "bare-carriage-returns"])
def test_a_refused_request_gets_one_json_answer_and_the_connection_closes(server, request_bytes, status):
    answers = raw(server, request_bytes)
    assert [a[0] for a in answers] == [status]  # one answer: what follows is not read as a second request
    _, headers, payload = answers[0]
    assert headers["connection"] == "close" and headers["x-request-id"].startswith("req-")
    assert set(payload) == {"error", "message"}


@pytest.mark.parametrize("request_bytes", [
    b"GET http://[ HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n",
    post("Connection: close\r\nContent-Length: 60000\r\n", b"[" * 60_000),
    post("Connection: close\r\nContent-Length: 2\r\n", b"[]"),
    post("Connection: close\r\n"),  # no body at all
    post("Connection: close\r\nContent-Length: 21\r\n", b'{"guest_id":"\\udc00"} '),
], ids=["bad-target", "deep-nesting", "not-an-object", "no-body", "lone-surrogate"])
def test_a_request_that_cannot_be_understood_is_a_400(server, request_bytes):
    assert [(a[0], a[2]["error"]) for a in raw(server, request_bytes)] == [(400, "bad_request")]


def test_head_is_answered_without_a_body_and_every_refusal_is_counted(server):
    with socket.create_connection(("127.0.0.1", server.port), timeout=20) as s:
        s.sendall(b"HEAD /health HTTP/1.1\r\nHost: x\r\nX-Request-ID: head-1\r\n\r\n")
        got = b""
        while chunk := s.recv(65_536):
            got += chunk
    assert got.startswith(b"HTTP/1.1 501") and got.endswith(b"\r\n\r\n") and b"X-Request-ID: head-1" in got
    for method in ("BREW", "STEEP"):
        raw(server, f"{method} /health HTTP/1.1\r\n\r\n".encode())
    text = server.call("GET", "/metrics")[2]
    assert 'http_requests_total{method="HEAD",route="unknown",status="501"}' in text
    assert 'http_requests_total{method="other",route="unknown",status="501"}' in text and "BREW" not in text


def test_a_request_line_without_a_version_is_answered_with_the_body_alone(server):
    with socket.create_connection(("127.0.0.1", server.port), timeout=20) as s:
        s.sendall(b"GET /health\r\n\r\n")  # HTTP/0.9: no status line, no headers
        got = b""
        while chunk := s.recv(65_536):
            got += chunk
    assert json.loads(got) == {"hotels": 40, "shards": 4, "status": "ok"}


def test_ids_with_a_newline_and_week_dates_are_400(server):
    for bad in (booking(guest="nl\n"), {**booking(), "room_type": "std\n"}, booking(card="tok_visa\n"),
                booking(ci="2027-W17-5", co="2027-W17-7"), booking(ci="2027-W17-5")):
        status, _, payload = server.call("POST", "/reservations", bad, headers={"Idempotency-Key": "k"})
        assert (status, payload["error"]) == (400, "bad_request")


def test_a_hotel_room_type_or_night_that_is_not_on_sale_is_404_and_not_sold_out(server):
    missing = [booking(hotel="nope"), {**booking(), "room_type": "penthouse"},
               booking(ci="2027-08-01", co="2027-08-02")]
    for i, req in enumerate(missing):
        for path in ("/reservations", "/holds"):
            status, _, payload = server.call("POST", path, req, headers={"Idempotency-Key": f"n{i}"})
            assert (status, payload["error"]) == (404, "not_found")
    query = "?check_in=2027-08-01&check_out=2027-08-02"
    assert "no inventory" in server.call("GET", f"/hotels/lis-001/availability{query}")[2]["message"]
    assert "no hotel" in server.call("GET", f"/hotels/nope/availability{query}")[2]["message"]

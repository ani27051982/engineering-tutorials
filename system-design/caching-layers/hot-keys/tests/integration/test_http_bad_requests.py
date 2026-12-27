"""Integration: requests an ordinary client never sends, as raw bytes over a socket.

Each one must get a clean answer (or a closed connection) and leave the
server able to answer the next client.

Author: Animesh Kumar Dubey
"""

import json
import logging
import socket

import pytest

from hotkeys import http_api

pytestmark = pytest.mark.integration


def raw(port, data, hang_up=False):
    """Send ``data`` and read until the server closes; returns the answers as ``[(status, headers, body), ...]``."""
    with socket.create_connection(("127.0.0.1", port), timeout=10) as sock:
        sock.sendall(data)
        if hang_up:
            sock.shutdown(socket.SHUT_WR)
        received = b""
        while chunk := sock.recv(65_536):
            received += chunk
    answers = []
    while received:
        head, _, received = received.partition(b"\r\n\r\n")
        status, *lines = head.decode().split("\r\n")
        headers = {k.lower(): v for k, v in (line.split(": ", 1) for line in lines)}
        length = int(headers["content-length"])
        answers.append((int(status.split()[1]), headers, json.loads(received[:length])))
        received = received[length:]
    return answers


@pytest.mark.parametrize("header, status, error", [
    ("Content-Length: abc", 400, "invalid_content_length"),
    ("Content-Length: -1", 400, "invalid_content_length"),
    ("Content-Length: 3\r\nContent-Length: 5", 400, "invalid_content_length"),
    ("Content-Length : 34", 400, "invalid_headers"),  # Python's parser stops at such a line: the length was lost
    ("no colon\r\nContent-Length: 34", 400, "invalid_headers"),
    ("X: a\r\rX: b\r\nContent-Length: 34", 400, "invalid_headers"),
    ("Content-Length: 9999999999", 413, "body_too_large"),
    ("Transfer-Encoding: chunked", 411, "length_required"),
])
def test_body_that_cannot_be_read_away_is_refused_and_the_connection_closed(running, header, status, error):
    client, service, _ = running
    # What follows is part of the unread body; it must not be answered as a second request.
    data = f"PUT /items/a HTTP/1.1\r\nHost: x\r\n{header}\r\n\r\nPUT /items/b HTTP/1.1\r\nHost: x\r\n\r\n"
    (answer,) = raw(client.port, data.encode())
    assert answer[0] == status and answer[2] == {"error": error} and answer[1]["connection"] == "close"
    assert service.stats["writes"] == 0
    assert client.call("GET", "/health")[0] == 200


def test_client_that_still_sends_a_large_body_gets_the_413(running):
    """Closing at once would reset the connection, and the answer would be lost."""
    client, service, _ = running
    data = b"PUT /items/a HTTP/1.1\r\nHost: x\r\nContent-Length: 5000000\r\n\r\n" + b"x" * 5_000_000
    assert [a[0] for a in raw(client.port, data)] == [413] and service.stats["writes"] == 0


def test_small_body_is_read_away_so_the_next_request_is_understood(running):
    client, service, _ = running
    data = (b"PUT /items/a HTTP/1.1\r\nHost: x\r\nContent-Length: 5\r\n\r\nhello"
            b"GET /items/a?min_version=2 HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
    assert [a[0] for a in raw(client.port, data)] == [200, 200] and service.stats["writes"] == 1


def test_multipart_body_is_read_away_like_any_other(running):
    """Python's parser reports a defect for every multipart request, though its headers are fine."""
    client, service, _ = running
    kind = "Content-Type: multipart/form-data; boundary=x"
    data = f"PUT /items/a HTTP/1.1\r\nHost: x\r\n{kind}\r\nContent-Length: 5\r\nConnection: close\r\n\r\n--x--"
    assert [a[0] for a in raw(client.port, data.encode())] == [200] and service.stats["writes"] == 1


def test_request_without_a_version_gets_the_plain_answer(running):
    """HTTP/0.9: no status line and no headers, in either direction. It used to end without an answer."""
    client, _, _ = running
    with socket.create_connection(("127.0.0.1", client.port), timeout=10) as sock:
        sock.sendall(b"GET /health\r\n\r\n")
        assert sock.makefile("rb").read() == b'{"status":"ok"}'


def test_client_that_hangs_up_or_stops_in_the_middle_of_a_body_writes_nothing(running, monkeypatch):
    client, service, _ = running
    data = b"PUT /items/a HTTP/1.1\r\nHost: x\r\nContent-Length: 5\r\n\r\nhe"
    assert raw(client.port, data, hang_up=True)[0][2] == {"error": "incomplete_body"}
    monkeypatch.setattr(client.handler, "timeout", 1.0)
    assert raw(client.port, data)[0][0] == 408
    assert raw(client.port, b"") == []  # an idle connection is closed as well, without an answer
    assert service.stats["writes"] == 0


def test_every_connection_has_a_timeout(running):
    client, _, _ = running
    assert client.handler.timeout == http_api.SOCKET_TIMEOUT_S == 10


def test_target_that_is_no_url_and_unknown_methods_get_a_json_answer(running):
    client, _, _ = running
    (bad, health) = raw(client.port, b"GET http://[/x HTTP/1.1\r\nHost: x\r\n\r\n"
                                     b"GET /health HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
    assert bad[0] == 400 and bad[2] == {"error": "invalid_target"} and health[0] == 200
    (brew,) = raw(client.port, b"BREW /items/a HTTP/1.1\r\nHost: x\r\nX-Request-ID: tea-1\r\n\r\n")
    assert brew[0] == 501 and brew[2]["error"] == "bad_request" and brew[1]["x-request-id"] == "tea-1"
    (garbage,) = raw(client.port, b"GET /items/a b c HTTP/1.1\r\n\r\n")
    assert garbage[0] == 400 and garbage[2]["error"] == "bad_request"
    assert 'http_requests_total{method="other",route="unknown",status="501"} 1' in client.call("GET", "/metrics")[2]


def test_unexpected_failure_answers_500_and_is_logged(running, monkeypatch, caplog):
    client, service, _ = running

    def broken(*args, **kwargs):
        raise RuntimeError("boom")

    monkeypatch.setattr(service, "get_item", broken)
    with caplog.at_level(logging.INFO, logger="hotkeys"):
        status, _, body = client.call("GET", "/items/a")
    assert status == 500 and body == {"error": "internal"}  # the reason stays in the log
    assert any(r.exc_info for r in caplog.records)
    monkeypatch.undo()
    assert client.call("GET", "/items/a")[0] == 200

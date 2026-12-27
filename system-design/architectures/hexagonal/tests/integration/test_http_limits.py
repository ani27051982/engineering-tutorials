"""What the HTTP adapter does with requests no normal client sends: raw bytes over a socket.

Every one of them gets an answer in the API's own error shape or a closed connection, never a crash without an
answer, never a thread held for ever, and never a second request hidden in the first one's body.

Author: Animesh Kumar Dubey
"""

import json
import logging
import socket
import threading
import time

import pytest

from bank.adapters import http_api
from bank.adapters.http_api import start_workers
from bank.bootstrap import Config, build
from bank.domain.commands import OpenAccount
from bank.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


def talk(port, data):
    """Send bytes, stop sending, read until the server closes; returns [(status, headers, parsed body), ...]."""
    with socket.create_connection(("127.0.0.1", port), timeout=10) as s:
        s.sendall(data)
        s.shutdown(socket.SHUT_WR)
        raw = b""
        while chunk := s.recv(65536):
            raw += chunk
    answers = []
    while raw:
        head, _, rest = raw.partition(b"\r\n\r\n")
        lines = head.decode().split("\r\n")
        headers = {k.lower(): v for k, v in (line.split(": ", 1) for line in lines[1:])}
        n = int(headers["content-length"])
        answers.append((int(lines[0].split()[1]), headers, rest[:n]))
        raw = rest[n:]
    return answers


def post(path, body=b"", *headers, length=None):
    head = [f"POST {path} HTTP/1.1", "Host: x", "Idempotency-Key: k", *headers]
    if length is None:
        length = len(body)
    if length != "none":
        head.append(f"Content-Length: {length}")
    return "\r\n".join(head).encode() + b"\r\n\r\n" + body


T = b'{"from":"alice","to":"bob","amount":5,"currency":"USD"}'

HIDDEN = post("/transfers", T)

BAD = [
    ("header line without a colon", b"GET /health HTTP/1.1\r\nno colon\r\nContent-Length: %d\r\n\r\n" % len(HIDDEN)
     + HIDDEN, 400, "invalid_request"),
    ("bare carriage returns", b"GET /health HTTP/1.1\r\nX: a\r\rX: b\r\nContent-Length: %d\r\n\r\n" % len(HIDDEN)
     + HIDDEN, 400, "invalid_request"),
    ("space before the colon", b"GET /health HTTP/1.1\r\nContent-Length : %d\r\n\r\n" % len(HIDDEN) + HIDDEN, 400,
     "invalid_request"),
    ("length is not a number", post("/transfers", T, length="abc"), 400, "invalid_request"),
    ("negative length", post("/transfers", T, length=-1), 400, "invalid_request"),
    ("two lengths", post("/transfers", T, "Content-Length: 3"), 400, "invalid_request"),
    ("huge length", post("/transfers", T, length=10**12), 413, "body_too_large"),
    ("length with 5,000 digits", post("/transfers", T, length="9" * 5_000), 413, "body_too_large"),
    ("body too large", post("/transfers", b" " * 70_000), 413, "body_too_large"),
    ("no length", post("/transfers", T, length="none"), 411, "length_required"),
    ("chunked", post("/transfers", b"0\r\n\r\n", "Transfer-Encoding: chunked", length="none"), 411,
     "length_required"),
    ("body shorter than its length", post("/transfers", T, length=len(T) + 5), 400, "invalid_request"),
    ("target that is no URL", b"GET http://[/x HTTP/1.1\r\nHost: x\r\n\r\n", 400, "invalid_request"),
    ("method no route has", b"PUT /accounts HTTP/1.1\r\nHost: x\r\nContent-Length: 2\r\n\r\n{}", 501,
     "not_implemented"),
    ("broken request line", b"GET /health\tHTTP/1.1 extra words\r\n\r\n", 400, "bad_request"),
]


@pytest.mark.parametrize("data, status, code", [b[1:] for b in BAD], ids=[b[0] for b in BAD])
def test_an_unreadable_request_gets_an_error_and_the_connection_ends(api, running, data, status, code):
    answers = talk(running.port, data)
    got, headers, body = answers[0]
    assert (got, json.loads(body)["error"]) == (status, code) and json.loads(body)["message"]
    assert headers["connection"] == "close" and headers["x-request-id"].startswith("req-")
    assert len(answers) == 1  # what was left of the body did not become a request
    assert api.call("GET", "/accounts/alice")[1]["balance"] == 10_000


@pytest.mark.parametrize("body", [
    b'{"id":"x","owner":"X","currency":[]}', b'{"id":"x","owner":"X","currency":{}}',
    b'{"id":"x","owner":"X","currency":"USD","opening_balance":' + str(2**63).encode() + b"}",
    b'{"id":"x","owner":"\\ud800","currency":"USD"}', b'{"id":"x","owner":"X","currency":"USD","opening_balance":NaN}',
    b"[" * 60_000, b'"text"', b"\xff\xfe",
], ids=["currency list", "currency object", "2^63", "lone surrogate", "NaN", "60,000 brackets", "a string", "not UTF-8"])
def test_odd_json_is_invalid_command_and_the_connection_goes_on(api, body):
    assert api.call("POST", "/accounts", raw_body=body)[:2][0] == 400
    assert api.call("POST", "/accounts", raw_body=body)[1]["error"] == "invalid_command"
    assert api.call("GET", "/health")[0] == 200


def test_a_request_in_the_body_of_another_one_is_not_run(running, api):
    """Bug: a route that needs no body left it on the connection, where it was read as the next request."""
    for path, status in (("/nope", 404), ("/admin/notifications", 200)):
        answers = talk(running.port, post(path, HIDDEN) + b"GET /health HTTP/1.1\r\nHost: x\r\n\r\n")
        assert [a[0] for a in answers] == [status, 200]
    assert api.call("GET", "/accounts/alice")[1]["balance"] == 10_000


def test_an_unexpected_exception_is_answered_with_500_and_logged(running, api, caplog):
    def broken(*_):
        raise RuntimeError("boom")

    running.app.service.get_account = broken
    with caplog.at_level(logging.INFO, logger="bank.http"):
        status, body, headers, _ = api.call("GET", "/accounts/alice")
    assert (status, body["error"]) == (500, "internal_error") and "boom" not in body["message"]
    logged = [json.loads(r.getMessage()) for r in caplog.records if "boom" in r.getMessage()]
    assert [(e["event"], e["request_id"]) for e in logged] == [("request_failed", headers["x-request-id"])]
    assert api.call("GET", "/health")[0] == 200


def test_unknown_paths_add_one_metric_series(running, api):
    for i in range(300):
        api.call("GET", f"/nope-{i}")
        api.call("GET", f"/accounts/alice/nope-{i}")
    series = parse_prometheus_text(api.call("GET", "/metrics")[1])
    assert [k for k in series if k.startswith("http_requests_total") and 'status="404"' in k] == [
        'http_requests_total{method="GET",route="unknown",status="404"}']


@pytest.fixture
def impatient(monkeypatch):
    """The address of a server that gives headers and body one second each to arrive."""
    monkeypatch.setattr(http_api, "REQUEST_TIMEOUT_S", 1.0)
    app = build(Config(payments="fake"))
    server = http_api.make_server(app)
    http_api.serve_in_background(server, poll_interval=0.01)
    yield server.server_address
    server.shutdown()
    server.server_close()
    app.close()


@pytest.mark.parametrize("unfinished, answer", [(post("/transfers", b"", length=5), b"408"), (b"POST /transf", b"")],
                         ids=["body", "request line"])
def test_a_request_that_never_arrives_does_not_hold_its_thread(impatient, unfinished, answer):
    """Bug: no timeout on the socket, so half a request held a thread and a socket for ever."""
    with socket.create_connection(impatient, timeout=10) as s:
        s.sendall(unfinished)  # and then nothing
        raw = b""
        while chunk := s.recv(65536):  # ends when the server closes
            raw += chunk
        assert raw[9:12] == answer


@pytest.mark.parametrize("start", [b"GET /health HTTP/1.1\r\nX-Slow: ", post("/transfers", b"", length=60_000)],
                         ids=["headers", "body"])
def test_a_client_that_sends_a_byte_now_and_then_does_not_hold_its_thread(impatient, start):
    """Bug: a socket timeout alone starts again with every byte."""
    with socket.create_connection(impatient, timeout=0.02) as s:
        s.sendall(start)
        give_up, closed = time.monotonic() + 15, False
        while not closed and time.monotonic() < give_up:
            try:
                s.sendall(b"a")
                closed = s.recv(65536) == b""
            except TimeoutError:
                continue
            except OSError:
                closed = True
        assert closed


class OneRound(threading.Event):
    """Lets every worker loop run once."""

    def __init__(self):
        super().__init__()
        self.ran = set()

    def wait(self, timeout=None):
        me = threading.get_ident()
        if me in self.ran:
            return True
        self.ran.add(me)
        return False


def test_one_round_of_the_outbox_worker_sends_everything_that_waits():
    """Bug: the worker sent at most 100 events per round, 500 a second; above 250 transfers/s the outbox only grew."""
    app = build(Config(payments="fake"))
    for i in range(350):
        app.service.open_account(OpenAccount(f"a{i}", "A", "USD", 1))
    for thread in start_workers(app, OneRound()):
        thread.join(30)
    assert len(app.notifier.delivered) == 350


def test_the_age_of_the_oldest_unsent_event_is_on_metrics(running, api):
    name = "bank_outbox_oldest_age_seconds"
    now_ms = running.app.clock.now_ms()
    running.app.clock = type("Later", (), {"now_ms": staticmethod(lambda: now_ms + 60_000)})
    assert 60 <= parse_prometheus_text(api.call("GET", "/metrics")[1])[name] < 120
    api.call("POST", "/admin/notifications")
    assert parse_prometheus_text(api.call("GET", "/metrics")[1])[name] == 0

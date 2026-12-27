"""Integration: what a broken, slow or hostile client sends, as raw bytes over a socket.

Every case must end in a clean JSON answer with a request id, must be
counted, and must leave the server able to answer the next client.

Author: Animesh Kumar Dubey
"""

import io
import json
import logging
import socket
import threading

import pytest

from latency import http_api
from latency.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


def _exchange(client, raw: bytes, timeout: float = 30.0) -> bytes:
    """Send ``raw`` and read until the server closes the connection."""
    with socket.create_connection(("127.0.0.1", client.port), timeout=timeout) as s:
        s.sendall(raw)
        out = b""
        try:
            while chunk := s.recv(65_536):
                out += chunk
        except ConnectionResetError:  # closed with bytes of ours unread: the answer came first
            pass
    return out


def _status(answer: bytes) -> int:
    return int(answer.split(b" ", 2)[1])


def _post(path: str, body: bytes, *extra: str) -> bytes:
    head = [f"POST {path} HTTP/1.1", "Host: x", f"Content-Length: {len(body)}", "Connection: close", *extra]
    return "\r\n".join(head).encode() + b"\r\n\r\n" + body


@pytest.mark.parametrize("body", [
    b'{"series":"s","host":"h","latencies_ms":[1e306]}',
    b'{"series":"s","host":"h","latencies_ms":[' + b"9" * 400 + b"]}",
    b'{"series":"s","host":"h","latencies_ms":[1],"timestamp_ms":' + b"9" * 400 + b"}",
    b'{"series":"s","host":"h","latencies_ms":[1],"expected_interval_ms":' + b"9" * 400 + b"}",
    b'{"series":"s","host":"h","latencies_ms":[1],"expected_interval_ms":0.0001}',
    b"[" * 200_000,
    b'{"series":1,"batch_id":' + b"[" * 700 + b"]" * 700 + b"}",
    b'{"series":"\\ud800","host":"h","latencies_ms":[1]}',
    b"\xff\xfe",
], ids=["infinite in us", "400 digits", "timestamp of 400 digits", "interval of 400 digits", "interval below 1 us",
        "200,000 brackets", "nested batch id", "lone surrogate", "not UTF-8"])
def test_numbers_and_nesting_that_python_cannot_handle_are_answered_400(running, body):
    client, _, _ = running
    answer = _exchange(client, _post("/samples", body))
    assert _status(answer) == 400 and b"X-Request-ID: req-" in answer
    m = parse_prometheus_text(client.call("GET", "/metrics")[2])
    assert m['http_requests_total{method="POST",route="/samples",status="400"}'] == 1


@pytest.mark.parametrize("params", [
    {"slo_quantile": 99}, {"slo_quantile": 0}, {"slo_quantile": 1}, {"workers_per_instance": 20_000_000},
    {"workers_per_instance": 0}, {"workers_per_instance": 2.5}, {"months": 100_000},
    {"monthly_growth": 10, "months": 600},
    {"current_peak_qps": -5}, {"current_peak_qps": "many"}, {"regions": 2.5}, {"spare_instances": -200},
    {"slo_latency_ms": 10}, {"survive_region_loss": "no"}, {"mean_service_ms": True},
])
def test_plan_refuses_values_that_make_no_sense(running, params):
    client, _, _ = running
    status, _, body = client.call("POST", "/plan", params)
    assert status == 400 and body["error"] == "bad_request"
    assert "division" not in body["message"]  # the message has to say what is wrong


def test_plan_refuses_a_number_too_large_for_a_float(running):
    client, _, _ = running
    assert _status(_exchange(client, _post("/plan", b'{"current_peak_qps":1e400}'))) == 400
    assert _status(_exchange(client, _post("/plan", b'{"current_peak_qps":' + b"9" * 400 + b"}"))) == 400


@pytest.mark.parametrize("header,status", [
    ("Transfer-Encoding: chunked", 411), ("X-None: 1", 411), ("Content-Length: -1", 400), ("Content-Length: 1_0", 400),
    ("Content-Length: ten", 400), ("Content-Length: 5\r\nContent-Length: 6", 400), ("Content-Length: 1000001", 413),
    (f"Content-Length: {'9' * 5_000}", 413),
], ids=["chunked", "missing", "negative", "underscore", "word", "two lengths", "one byte too many", "5,000 digits"])
def test_a_body_without_a_usable_length_is_refused_and_never_read_as_the_next_request(running, header, status):
    client, _, _ = running
    smuggled = b"GET /health HTTP/1.1\r\nHost: x\r\n\r\n"
    answer = _exchange(client, f"POST /samples HTTP/1.1\r\nHost: x\r\n{header}\r\n\r\n".encode() + smuggled)
    assert _status(answer) == status
    assert answer.count(b"HTTP/1.1 ") == 1 and b"Connection: close" in answer


@pytest.mark.parametrize("lines", ["no colon\r\nContent-Length: {}", "Content-Length : {}",
                                   "X: a\r\rX: b\r\nContent-Length: {}"],
                         ids=["line without a colon", "space before the colon", "bare carriage returns"])
def test_a_header_line_that_hides_the_length_is_refused_and_the_body_never_runs(running, lines):
    """``http.server`` stops at such a line: the length was lost and the samples in the body were counted."""
    client, service, _ = running
    hidden = _post("/samples", b'{"series":"s","host":"h","latencies_ms":[1]}')
    answer = _exchange(client, f"GET /health HTTP/1.1\r\n{lines.format(len(hidden))}\r\n\r\n".encode() + hidden)
    assert _status(answer) == 400 and answer.count(b"HTTP/1.1 ") == 1 and b"Connection: close" in answer
    assert service.series_view() == []
    assert service.m_requests.value(method="GET", route="/health", status="400") == 1


def test_a_request_target_that_is_no_url_is_answered_400(running):
    client, _, _ = running
    answer = _exchange(client, b"GET http://[ HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
    assert _status(answer) == 400 and b"X-Request-ID" in answer
    assert client.call("GET", "/health")[0] == 200


def test_every_refused_path_is_counted_as_route_unknown(running):
    client, _, _ = running
    for i in range(300):
        client.call("POST", f"/x{i}", headers={"Content-Length": "2000000"}, raw=b"")
    client.call("GET", "/x?q=1", headers={"Content-Length": "no"}, raw=b"")
    m = parse_prometheus_text(client.call("GET", "/metrics")[2])
    series = [k for k in m if k.startswith("http_requests_total")]
    assert m['http_requests_total{method="POST",route="unknown",status="413"}'] == 300
    assert len(series) == 2


@pytest.mark.parametrize("raw,status,method", [
    (b"PATCH /samples HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n", 405, "PATCH"),
    (b"OPTIONS /samples HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n", 405, "OPTIONS"),
    (b"HEAD /health HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n", 405, "HEAD"),
    (b"BREW /health HTTP/1.1\r\nHost: x\r\n\r\n", 501, "other"),
    (b"nonsense\r\n\r\n", 400, "other"),
])
def test_unusual_methods_get_a_request_id_a_log_line_and_a_count(running, caplog, raw, status, method):
    client, _, _ = running
    with caplog.at_level(logging.INFO, logger="latency"):
        answer = _exchange(client, raw)
    head, _, body = answer.partition(b"\r\n\r\n")
    assert _status(answer) == status and b"X-Request-ID: req-" in head and b"application/json" in head
    assert body == b"" if method == "HEAD" else "error" in json.loads(body)
    lines = [json.loads(r.getMessage()) for r in caplog.records]
    assert [(r["status"], r["method"]) for r in lines if r["event"] == "http_request"] == [(status, method)]
    m = parse_prometheus_text(client.call("GET", "/metrics")[2])
    assert sum(v for k, v in m.items() if k.startswith(f'http_requests_total{{method="{method}"')
               and f'status="{status}"' in k) == 1


def test_a_client_that_stops_in_the_middle_of_a_request_is_let_go(make_running):
    client, service, _ = make_running()
    client.server.RequestHandlerClass.timeout = 0.2  # 10 s in production
    unfinished_body = b"POST /samples HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\n{"
    assert _status(_exchange(client, unfinished_body)) == 408
    assert _exchange(client, b"GET /health HTTP/1.1\r\nHost:") == b""  # closed by the server, nothing to answer
    assert service.m_requests.value(method="POST", route="/samples", status="408") == 1


def test_a_client_that_sends_a_byte_now_and_then_gets_no_more_time(make_running):
    client, _, _ = make_running()
    client.server.RequestHandlerClass.timeout = 0.5  # 10 s in production
    stop = threading.Event()
    with socket.create_connection(("127.0.0.1", client.port), timeout=10) as s:
        s.sendall(b"POST /samples HTTP/1.1\r\nHost: x\r\nContent-Length: 100000\r\n\r\n")

        def trickle():
            while not stop.wait(0.05):  # each byte comes well within the time after the one before
                try:
                    s.sendall(b" ")
                except OSError:
                    return

        t = threading.Thread(target=trickle)
        t.start()
        try:
            assert _status(s.recv(65_536)) == 408
        finally:
            stop.set()
            t.join()


def test_a_client_still_sending_a_refused_body_can_read_the_answer(running, monkeypatch):
    """Closing at once with bytes unread resets the connection, and most clients then never see the 413."""
    monkeypatch.setattr("latency.http_api.DISCARD_S", 30.0)  # 1 s in production; a busy test machine may need more
    client, _, _ = running
    with socket.create_connection(("127.0.0.1", client.port), timeout=10) as s:
        s.sendall(b"POST /samples HTTP/1.1\r\nHost: x\r\nContent-Length: 1200000\r\n\r\n")
        answer = b""
        while chunk := s.recv(65_536):
            answer += chunk
        assert _status(answer) == 413
        for _ in range(12):
            s.sendall(b"x" * 100_000)  # raises if the server has already closed


def test_a_client_that_goes_away_in_the_middle_of_a_body_is_not_counted_as_a_server_error(running):
    client, service, _ = running
    with socket.create_connection(("127.0.0.1", client.port), timeout=30) as s:
        s.sendall(b"POST /samples HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\n{}")
        s.shutdown(socket.SHUT_WR)
        assert b" 400 " in s.recv(65_536)
    assert service.m_requests.value(method="POST", route="/samples", status="400") == 1


def test_an_unexpected_exception_is_answered_500_and_logged(running, caplog, monkeypatch):
    client, service, _ = running

    def broken():
        raise RuntimeError("disk on fire")

    monkeypatch.setattr(service, "series_view", broken)
    with caplog.at_level(logging.INFO, logger="latency"):
        status, headers, body = client.call("GET", "/series")
    assert (status, body) == (500, {"error": "internal_error"}) and "disk" not in json.dumps(body)
    line = next(json.loads(r.getMessage()) for r in caplog.records if "unhandled_exception" in r.getMessage())
    assert line["request_id"] == headers["x-request-id"] and "disk on fire" in line["traceback"]
    assert service.m_requests.value(method="GET", route="/series", status="500") == 1
    assert client.call("GET", "/health")[0] == 200


def test_windows_longer_than_the_ring_and_fractional_servers_are_refused(running):
    client, _, _ = running
    client.call("POST", "/samples", {"series": "s", "host": "h", "latencies_ms": [1.0]})
    assert client.call("GET", "/percentiles?series=s&window_s=600")[0] == 200
    assert client.call("GET", "/percentiles?series=s&window_s=601")[0] == 400
    assert client.call("GET", "/slo?series=s&window_s=86400")[0] == 400
    assert client.call("GET", "/queueing?servers=2.7")[0] == 400


def test_no_samples_answer_null_not_zero_milliseconds(running):
    client, _, clock = running
    client.call("POST", "/samples", {"series": "s", "host": "h", "latencies_ms": [1.0]})
    clock.advance(120_000)  # two silent minutes
    q = client.call("GET", "/percentiles?series=s&q=99&window_s=60&per_host=1")[2]
    assert (q["count"], q["percentiles_ms"], q["max_ms"], q["mean_ms"]) == (0, {"p99": None}, None, None)
    assert q["average_of_host_percentiles_ms"] == {"p99": None}
    s = client.call("GET", "/slo?series=s&window_s=60")[2]
    assert (s["total"], s["good_ratio"], s["burn_rate"], s["meets_objective"]) == (0, None, None, None)
    assert s["stale_hosts"] == ["h"]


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
    assert io.BufferedReader(http_api._Arrival(late, 10.0)).read(8) == b"POST ..."
    drip = ScriptedSocket((9.0, b"P"), *[(3.0, b"x")] * 9)
    monkeypatch.setattr(http_api, "time", drip)
    with pytest.raises(TimeoutError):
        io.BufferedReader(http_api._Arrival(drip, 10.0)).read(10)
    assert drip.now == 19.0  # 9 s idle and 10 s for the request, however many bytes came

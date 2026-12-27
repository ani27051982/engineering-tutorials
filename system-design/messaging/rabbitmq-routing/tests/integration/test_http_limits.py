"""Integration: requests an HTTP client library would not send, as raw bytes over a socket.

A body that is not read stays in the connection and would be taken for the next
request, so every case also counts the answers that come back.

Author: Animesh Kumar Dubey
"""

import json
import socket
import threading

import pytest

from amqp_broker import Broker, FakeClock
from amqp_broker.http_api import (
    CHANNEL_IDLE_MS,
    MAX_BODY_BYTES,
    MAX_CHANNELS,
    demo_broker,
    make_server,
    serve_in_background,
    start_ticker,
)
from amqp_broker.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration

INNER = b"DELETE /queues/audit HTTP/1.1\r\nHost: a\r\n\r\n"  # must never be read as a request


def _raw(port: int, data: bytes, half_close: bool = True) -> list[tuple[int, dict, bytes]]:
    """Send ``data``, read until the server closes; returns every answer as (status, headers, body)."""
    with socket.create_connection(("127.0.0.1", port), timeout=10) as s:
        try:
            s.sendall(data)
            if half_close:
                s.shutdown(socket.SHUT_WR)
        except OSError:
            pass  # the server had already answered and closed
        got = b""
        while chunk := s.recv(65_536):
            got += chunk
    answers = []
    while got:
        head, _, rest = got.partition(b"\r\n\r\n")
        lines = head.decode().split("\r\n")
        headers = {k.lower(): v for k, v in (line.split(": ", 1) for line in lines[1:])}
        length = int(headers["content-length"])
        answers.append((int(lines[0].split()[1]), headers, rest[:length]))
        got = rest[length:]
    return answers


def _request(line: str, *headers: str, body: bytes = b"") -> bytes:
    return "\r\n".join([line + " HTTP/1.1", "Host: a", *headers, "", ""]).encode() + body


@pytest.mark.parametrize("line,headers,status", [
    ("POST /ack", ("X-Channel: bad channel!", f"Content-Length: {len(INNER)}"), 400),
    ("GET /metrics", (f"Content-Length: {len(INNER)}",), 200),
    ("GET /nothing", (f"Content-Length: {len(INNER)}",), 400),  # the body is no JSON
])
def test_a_body_is_read_even_when_the_answer_does_not_need_it(running, line, headers, status):
    client, broker, _ = running
    answers = _raw(client.port, _request(line, *headers, body=INNER))
    assert [a[0] for a in answers] == [status]
    assert "audit" in broker.queues  # the body used to run as a second request and delete the queue


@pytest.mark.parametrize("headers,status", [
    (("Content-Length: abc",), 400),
    (("Content-Length: -1",), 400),
    (("Content-Length: 5", "Content-Length: 6"), 400),
    ((f"Content-Length : {len(INNER)}",), 400),  # Python's parser stops at such a line, so the length was lost
    (("no colon", f"Content-Length: {len(INNER)}"), 400),
    (("X: a\r\rX: b", f"Content-Length: {len(INNER)}"), 400),
    ((f"Content-Length: {MAX_BODY_BYTES + 1}",), 413),
    (("Content-Length: " + "9" * 5_000,), 413),
    (("Transfer-Encoding: chunked",), 411),
    (("Transfer-Encoding: chunked", "Content-Length: 3"), 411),
])
def test_a_body_without_a_certain_end_is_refused_and_the_connection_closed(running, headers, status):
    client, broker, _ = running
    answers = _raw(client.port, _request("POST /queues/audit/get", *headers, body=INNER), half_close=False)
    assert [a[0] for a in answers] == [status]
    assert answers[0][1]["connection"] == "close" and "x-request-id" in answers[0][1]
    assert "audit" in broker.queues
    assert client.call("GET", "/health")[0] == 200


def test_a_large_body_is_accepted_up_to_the_limit_and_the_sender_still_sees_the_413():
    broker = Broker(FakeClock(0))
    broker.declare_queue("q")
    server = make_server(broker)
    serve_in_background(server)
    try:
        frame = len(json.dumps({"routing_key": "q", "body": ""}))
        for extra, status in ((0, 200), (1, 413), (3 * MAX_BODY_BYTES, 413)):
            body = json.dumps({"routing_key": "q", "body": "x" * (MAX_BODY_BYTES - frame + extra)}).encode()
            answers = _raw(server.server_address[1], _request("POST /exchanges/amq.default/publish",
                                                              f"Content-Length: {len(body)}", body=body))
            assert [a[0] for a in answers] == [status]
    finally:
        server.shutdown()
        server.server_close()


def test_a_client_that_stops_in_the_middle_gets_408_and_frees_its_thread():
    server = make_server(Broker(FakeClock(0)), request_timeout_s=1)
    serve_in_background(server)
    try:
        answers = _raw(server.server_address[1], _request("POST /ack", "Content-Length: 50", body=b'{"del'),
                       half_close=False)
        assert [a[0] for a in answers] == [408]
        assert _raw(server.server_address[1], b"POST /ack HT", half_close=False) == []  # no whole request: just closed
    finally:
        server.shutdown()
        server.server_close()


def test_a_body_that_ends_early_is_a_400(running):
    client, _, _ = running
    assert [a[0] for a in _raw(client.port, _request("POST /ack", "Content-Length: 50", body=b"{}"))] == [400]


@pytest.mark.parametrize("request_line,status,error", [
    ("PATCH /queues/audit", 501, "not_implemented"),
    ("HEAD /health", 501, None),  # an answer to HEAD has no body
    ("GET /queues/audit/get/more now", 400, "bad_request"),
])
def test_what_http_server_refuses_by_itself_has_the_same_shape(running, request_line, status, error):
    client, _, _ = running
    ((got, headers, body),) = _raw(client.port, _request(request_line, "X-Request-ID: mine"))
    assert got == status and headers["content-type"] == "application/json" and headers["connection"] == "close"
    assert headers["x-request-id"] == "mine" if status == 501 else headers["x-request-id"].startswith("req-")
    assert (json.loads(body)["error"] if body else None) == error


@pytest.mark.parametrize("line", ["NONSENSE", "GET / HTTP/one", "GET /health"])  # the last one is HTTP/0.9
def test_a_request_line_without_a_usable_version_still_gets_a_whole_answer(running, line):
    client, _, _ = running
    ((status, headers, body),) = _raw(client.port, f"{line}\r\n\r\n".encode())
    assert status == 400 and headers["x-request-id"].startswith("req-")
    assert json.loads(body)["error"] == "bad_request"


@pytest.mark.parametrize("method,path,allow", [
    ("POST", "/health", "GET"), ("PUT", "/metrics", "GET"), ("GET", "/bindings", "POST, DELETE"),
    ("DELETE", "/queues/audit/get", "POST"), ("POST", "/queues/audit", "GET, PUT, DELETE"),
])
def test_wrong_method_is_405_and_names_the_right_ones(running, method, path, allow):
    client, _, _ = running
    status, headers, _ = client.call(method, path)
    assert status == 405 and headers["allow"] == allow


def test_unusual_request_targets_get_an_answer(running):
    client, _, _ = running
    for target, status in (("http://[", 400), ("//", 404), ("/queues/%2F", 404), ("/" + "/" * 60_000, 404),
                           ("/queues/audit#x", 200), ("/queues/a/b/c", 404)):
        ((got, _, _),) = _raw(client.port, _request("GET " + target))
        assert got == status, target[:20]


BAD_BODIES = {
    "deep list": b"[" * 100_000,
    "deep object": b'{"a":' * 100_000,
    "33 levels": b'{"routing_key": "audit", "properties": {"headers": {"h": ' + b"[" * 30 + b"]" * 30 + b"}}}",
    "lone surrogate": b'{"routing_key": "audit", "body": "\\ud800"}',
    "NaN": b'{"routing_key": "audit", "properties": {"headers": {"h": NaN}}}',
    "infinite number": b'{"routing_key": "audit", "properties": {"headers": {"h": 1e999}}}',
    "endless TTL": b'{"routing_key": "audit", "properties": {"expiration_ms": 1' + b"0" * 400 + b"}}",
    "properties not an object": b'{"routing_key": "audit", "properties": [["delivery_mode", 2]]}',
    "x-death of another shape": b'{"routing_key": "audit", "properties": {"headers": {"x-death": "abc"}}}',
    "key of 256 bytes": b'{"routing_key": "' + b"k" * 256 + b'"}',
    "flag as text": b'{"routing_key": "audit", "mandatory": "false"}',
    "not UTF-8": b"\xff\xfe",
}


@pytest.mark.parametrize("name", BAD_BODIES)
def test_bodies_the_broker_cannot_use_are_400_and_change_nothing(running, name):
    client, broker, _ = running
    status, _, body = client.call("POST", "/exchanges/amq.default/publish", raw=BAD_BODIES[name])
    assert status == 400 and body["error"] == "bad_request"
    assert broker.queue_stats("audit")["ready"] == 0


@pytest.mark.parametrize("method,path,body", [
    ("POST", "/ack", {"delivery_tag": 2, "multiple": "false"}),
    ("POST", "/nack", {"delivery_tag": 2, "requeue": "false"}),
    ("POST", "/nack", {"delivery_tag": 2, "requeue": 0}),
    ("PUT", "/queues/q", {"durable": "false"}),
    ("PUT", "/queues/q", {"arguments": "abc"}),
    ("PUT", "/queues/q", {"arguments": {"x-dead-letter-exchange": ["a"]}}),
    ("PUT", "/exchanges/e", {"type": "direct", "alternate_exchange": ["a"]}),
    ("PUT", "/exchanges/e", {"type": "direct", "durable": 1}),
    ("POST", "/bindings", {"exchange": "events", "queue": "audit", "arguments": "abc"}),
])
def test_a_field_of_the_wrong_type_is_refused_not_guessed(running, method, path, body):
    """``bool("false")`` is true: ``"multiple": "false"`` used to ack every earlier delivery as well."""
    client, broker, _ = running
    for i in range(2):
        client.call("POST", "/exchanges/amq.default/publish", {"routing_key": "audit", "body": f"m{i}"})
    client.call("POST", "/queues/audit/get", {"count": 2})
    assert client.call(method, path, body)[0] == 400
    assert broker.queue_stats("audit")["unacked"] == 2


def test_300_unknown_paths_add_one_metric_series(running):
    client, _, _ = running

    def series():
        return {k for k in parse_prometheus_text(client.call("GET", "/metrics")[2]) if k.startswith("http_requests")}

    client.call("GET", "/metrics")
    before = series()
    for i in range(300):
        client.call("POST", f"/queues/x/rnd{i}", raw=b"{bad")
    assert series() - before == {'http_requests_total{method="POST",route="unknown",status="400"}'}


def test_a_worker_that_vanished_gives_its_messages_back_after_the_idle_time(running):
    client, broker, clock = running
    api = client.api
    client.call("POST", "/exchanges/amq.default/publish", {"routing_key": "audit", "body": "job"})
    clock.advance(1)
    old = client.call("POST", "/queues/audit/get", {}, channel="worker")[2]["messages"][0]["delivery_tag"]
    clock.advance(CHANNEL_IDLE_MS - 1)
    client.call("GET", "/health", channel="worker")  # does not use the channel
    assert api.close_idle_channels() == 1  # the publisher's channel "test" is 1 ms older
    clock.advance(1)
    assert api.close_idle_channels() == 1
    assert broker.channels == {} and broker.queue_stats("audit")["ready"] == 1
    (again,) = client.call("POST", "/queues/audit/get", {}, channel="worker")[2]["messages"]
    assert again["redelivered"] and again["delivery_tag"] > old
    # The first delivery's ack comes after all: it must not count for the second delivery.
    assert client.call("POST", "/ack", {"delivery_tag": old}, channel="worker")[0] == 400
    assert broker.queue_stats("audit")["unacked"] == 1


def test_the_number_of_channels_is_bounded_and_publishes_leave_nothing_behind(running):
    client, broker, clock = running
    api = client.api
    for _ in range(3):
        body = {"routing_key": "cash", "body": "x" * 100, "mandatory": True}
        assert client.call("POST", "/exchanges/payments/publish", body)[2]["returned"] is True
    channel = api.channels["test"]
    assert len(channel.confirms) == len(channel.returns) == 0  # nobody reads them, so they are not kept
    for i in range(MAX_CHANNELS - 1):
        api.channel(f"c{i}")
    status, headers, _ = client.call("POST", "/queues/audit/get", {}, channel="one-more")
    assert status == 503 and headers["retry-after"] == "1"
    clock.advance(CHANNEL_IDLE_MS)
    api.close_idle_channels()
    assert client.call("POST", "/queues/audit/get", {}, channel="one-more")[0] == 200


def test_the_ticker_survives_an_exception_and_closes_idle_channels():
    clock = FakeClock(0)
    broker = Broker(clock)
    broker.declare_queue("q", arguments={"x-message-ttl": 10})
    server = make_server(broker)
    server.api.channel("idle").basic_publish("", "q", "m")
    real_tick, seen, done = broker.tick, [], threading.Event()

    def tick():
        seen.append(1)
        if len(seen) == 1:
            raise RuntimeError("a bug in the broker")
        real_tick()
        if not server.api.channels:
            done.set()

    broker.tick = tick
    clock.advance(CHANNEL_IDLE_MS)
    stop = start_ticker(broker, 0.001, api=server.api)
    try:
        assert done.wait(10)
    finally:
        stop.set()
        server.server_close()
    assert broker.queue_stats("q")["ready"] == 0


def test_the_demo_retry_loop_does_not_lose_a_job_that_keeps_failing():
    """With an ``x-delivery-limit`` on ``work``, the loop took such a job for a TTL cycle and dropped it."""
    broker, clock = demo_broker(), FakeClock(0)
    broker.clock = clock
    ch = broker.channel()
    ch.basic_publish("", "work", "job")
    for _ in range(3):
        for _ in range(10):
            ch.basic_nack(ch.basic_get("work").delivery_tag, requeue=True)
        ch.basic_reject(ch.basic_get("work").delivery_tag, requeue=False)
        assert broker.queue_stats("work.retry")["ready"] == 1
        clock.advance(5_000)
        broker.tick()
    assert ch.basic_get("work").body == b"job"

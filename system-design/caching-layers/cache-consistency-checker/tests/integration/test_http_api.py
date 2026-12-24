"""Integration: the HTTP API of the fleet and of the checker, over real localhost HTTP.

Author: Animesh Kumar Dubey
"""

import http.client
import json
import logging
import socket

import pytest

from cachecheck import FakeClock, StreamGap, Unreachable
from cachecheck.http_api import HttpSystem
from cachecheck.loadtest import wait_until
from cachecheck.metrics import parse_metrics
from cachecheck.service import Service, demo_fleet

pytestmark = pytest.mark.integration


@pytest.fixture
def running(open_server):
    clock = FakeClock(0)
    service = Service(demo_fleet(clock), clock)
    return open_server(service), service, clock


def test_the_application_reads_writes_and_deletes(running):
    client, _, clock = running
    assert client.put("x", "v")["version"] == 1
    status, _, body = client.call("GET", "/items/x?replica=r2")
    assert (status, body) == (200, {"key": "x", "value": "v", "version": 1})
    clock.advance(1_000)
    assert client.call("GET", "/replicas/r2/items/x")[2]["state"] == "hit"
    assert client.call("GET", "/replicas/r1/items/x")[2]["state"] == "miss", "a plain cache read never fills"
    assert client.call("DELETE", "/items/x")[2]["version"] == 2
    status, _, body = client.call("GET", "/items/x?replica=r1")
    assert (status, body["value"]) == (404, None)
    assert client.call("GET", "/database/x")[2] == {"value": None, "version": 2}


def test_the_stream_and_the_trace(running):
    client, service, clock = running
    client.put("x", "v")
    client.put("y", "v")
    events = client.call("GET", "/stream?from=1&limit=5")[2]["events"]
    assert [(e["offset"], e["key"], e["version"]) for e in events] == [(1, "y", 1)]
    clock.advance(1_000)
    actions = [r["action"] for r in client.call("GET", "/trace/x")[2]["records"]]
    assert actions == ["commit", "sent", "received", "received", "received"]
    service.fleet.stream.first_offset = 9
    status, _, body = client.call("GET", "/stream?from=1")
    assert (status, body) == (410, {"error": "trimmed", "first_offset": 9})


def test_resizing_and_faults(running):
    client, service, _ = running
    assert client.call("GET", "/replicas")[2] == {"replicas": ["r1", "r2", "r3"]}
    assert client.call("POST", "/replicas/r4")[::2] == (201, {"replicas": ["r1", "r2", "r3", "r4"]})
    assert client.call("POST", "/replicas/r4")[0] == 409
    assert client.call("PUT", "/faults/torn_fill")[2] == {"fault": "torn_fill", "on": True}
    assert service.fleet.bugs == {"torn_fill"}
    assert client.call("DELETE", "/faults/torn_fill")[2]["on"] is False and service.fleet.bugs == set()
    assert client.call("PUT", "/faults/typo")[0] == 404
    client.call("PUT", "/faults/replica_down:r1")
    assert client.call("GET", "/replicas/r1/items/x")[::2] == \
        (503, {"error": "unreachable", "message": "r1 does not answer"})


@pytest.mark.parametrize(("method", "path", "body", "status", "error"), [
    ("GET", "/nothing/here", None, 404, "unknown_route"),
    ("POST", "/report", None, 404, "unknown_route"),
    ("GET", "/items/bad%20key", None, 400, "invalid_name"),
    ("GET", "/stream?from=-1", None, 400, "invalid_from"),
    ("GET", "/replicas/r1/items/x?offset=abc", None, 400, "invalid_offset"),
    ("PUT", "/items/x", "not json", 400, "invalid_body"),
    ("PUT", "/items/x", "[1]", 400, "invalid_body"),
    ("PUT", "/items/x", '{"value": 7}', 400, "invalid_body"),
    ("PUT", "/items/x", "x" * 70_000, 413, "body_too_large"),
])
def test_bad_requests_get_an_error_and_change_nothing(running, method, path, body, status, error):
    client, service, _ = running
    got, _, answer = client.call(method, path, body)
    assert (got, answer["error"]) == (status, error)
    assert service.fleet.stream.end_offset == 0


def test_a_malformed_content_length_is_refused(running):
    client, _, _ = running
    connection = http.client.HTTPConnection("127.0.0.1", client.port, timeout=10)
    connection.putrequest("PUT", "/items/x")
    connection.putheader("Content-Length", "ten")
    connection.endheaders()
    assert connection.getresponse().status == 413
    connection.close()


def test_request_ids_logs_and_metrics(running, caplog):
    client, _, _ = running
    with caplog.at_level(logging.INFO, logger="cachecheck.http"):
        _, given, _ = client.call("GET", "/items/secret-7", headers={"X-Request-ID": "demo-1"})
        _, made, _ = client.call("GET", "/health", headers={"X-Request-ID": "bad id!"})
    assert given["x-request-id"] == "demo-1" and made["x-request-id"] == "req-000001"
    first = json.loads(caplog.messages[0])
    assert (first["request_id"], first["route"], first["status"]) == ("demo-1", "/items/{key}", 404)
    client.call("GET", "/wp-login")
    status, headers, text = client.call("GET", "/metrics")
    assert status == 200 and headers["content-type"].startswith("text/plain; version=0.0.4")
    m = parse_metrics(text)
    assert m['http_requests_total{method="GET",route="/items/{key}",status="404"}'] == 1
    assert m['http_requests_total{method="GET",route="refused",status="404"}'] == 1
    assert m["http_request_duration_seconds_count"] == 3 and "secret-7" not in text


def test_http_system_speaks_the_client_protocol(running):
    client, service, clock = running
    system = HttpSystem(client.port, timeout_s=5)
    client.put("x", "v")
    service.fleet.read("x", "r1", fill_ms=0)
    assert system.replicas() == ["r1", "r2", "r3"]
    assert system.get("r1", "x", 0) == service.fleet.get("r1", "x", 0)
    assert system.read_stream(0, 10) == service.fleet.read_stream(0, 10)
    assert system.read_database("x") == service.fleet.read_database("x")
    assert system.trace("x") == service.fleet.trace("x")
    service.fleet.stream.first_offset = 4
    with pytest.raises(StreamGap):
        system.read_stream(0, 10)
    service.fleet.database_up = False
    with pytest.raises(Unreachable, match="status 503"):
        system.read_database("x")


def test_http_system_opens_a_new_connection_when_the_old_one_was_closed(running):
    client, _, _ = running
    system = HttpSystem(client.port, timeout_s=5)
    assert system.replicas() == ["r1", "r2", "r3"]
    system._connection.sock.shutdown(socket.SHUT_RDWR)  # what an idle timeout on the way does
    assert system.replicas() == ["r1", "r2", "r3"]


def test_http_system_gives_up_after_its_timeout():
    with socket.create_server(("127.0.0.1", 0)) as deaf:  # accepts the connection and never answers
        system = HttpSystem(deaf.getsockname()[1], timeout_s=0.05)
        with pytest.raises(Unreachable, match="/replicas"):
            system.replicas()


def test_every_planted_bug_is_found_and_named_over_http(watched):
    """The whole way: writes over HTTP, a checker that only knows a port, the finding over HTTP."""
    for bug, replica, cause in (("lost_delete", "r1", "lost_delete"), ("wrong_compare", "r1", "wrong_compare"),
                                ("torn_fill", "r2", "torn_fill"), ("stale_fill", "r2", "stale_fill"),
                                ("skip_new_replica", "r4", "replica_skipped")):
        key = f"item-{bug}"
        watched.fleet.load(key, 9, "old")
        watched.system.call("PUT", f"/faults/{bug}")
        if bug == "skip_new_replica":
            watched.system.call("POST", "/replicas/r4")
        for name in ("r1", "r4") if bug == "skip_new_replica" else ("r1",):
            watched.fleet.read(key, name, fill_ms=0)
        watched.fleet.read(key, "r2", fill_ms=200)
        watched.clock.advance(1)
        watched.system.put(key, "new")
        watched.run(1_500)
        watched.system.call("DELETE", f"/faults/{bug}")
        findings = watched.api.call("GET", "/findings")[2]["findings"]
        assert [(f["replica"], f["cause"]) for f in findings if f["key"] == key] == [(replica, cause)]
    assert watched.report()["state"] == "inconsistent"


def test_wait_until_gives_up():
    assert wait_until(lambda: True) and not wait_until(lambda: False, timeout_s=0.05)

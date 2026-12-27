"""Integration: /metrics, request ids, structured logs and database failures over real HTTP.

Author: Animesh Kumar Dubey
"""

import json
import logging
import urllib.error
import urllib.request

import pytest

from caching import FakeClock, FakeDatabase, TTLCache
from caching.http_service import ProductCatalogService, make_server, serve_in_background
from caching.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


class FailingReads:
    """``on_read`` hook that raises the given errors for the next reads."""

    def __init__(self):
        self.errors = []

    def __call__(self, key):
        if self.errors:
            raise self.errors.pop(0)


@pytest.fixture
def running():
    failing = FailingReads()
    db = FakeDatabase({"p1": "kettle", "p2": "toaster"}, on_read=failing)
    sleeps = []
    service = ProductCatalogService(db, TTLCache(ttl=60, clock=FakeClock()), sleep=sleeps.append, seed=3)
    server = make_server(service)
    serve_in_background(server)
    base = f"http://127.0.0.1:{server.server_address[1]}"
    yield base, service, db, failing, sleeps
    server.shutdown()
    server.server_close()


def get(url, headers=None):
    req = urllib.request.Request(url, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, dict(resp.headers), resp.read().decode()
    except urllib.error.HTTPError as err:
        return err.code, dict(err.headers), err.read().decode()


def test_metrics_endpoint_is_prometheus_text_and_counts_requests(running):
    base, *_ = running
    for _ in range(3):
        get(f"{base}/products/p1")
    get(f"{base}/products/missing")
    status, headers, body = get(f"{base}/metrics")
    assert status == 200 and headers["Content-Type"].startswith("text/plain; version=0.0.4")
    assert "# TYPE http_requests_total counter" in body
    assert "# TYPE http_request_duration_seconds histogram" in body
    m = parse_prometheus_text(body)
    assert m['http_requests_total{method="GET",route="/products/{id}",status="200"}'] == 3
    assert m['http_requests_total{method="GET",route="/products/{id}",status="404"}'] == 1
    assert m['cache_lookups_total{result="hit"}'] == 2
    assert m['cache_lookups_total{result="load"}'] == 2
    assert m["db_reads_total"] == 2
    assert m["cache_entries"] == 1  # the missing product is not cached
    assert m['http_request_duration_seconds_bucket{le="+Inf"}'] == 4
    assert m["single_flight_executions_total"] == 2
    assert m["db_retries_total"] == 0  # unlabelled counters are exposed from the start


def test_request_id_is_echoed_or_generated_and_logged(running, caplog):
    base, *_ = running
    with caplog.at_level(logging.INFO, logger="caching.http"):
        _, headers, _ = get(f"{base}/products/p2", {"X-Request-ID": "abc-123"})
        _, generated, _ = get(f"{base}/products/p2", {"X-Request-ID": "bad id with spaces"})
    assert headers["X-Request-ID"] == "abc-123"
    assert generated["X-Request-ID"].startswith("req-")
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "caching.http"]
    first = next(x for x in lines if x["request_id"] == "abc-123")
    assert first["event"] == "http_request" and first["status"] == 200 and first["cache"] == "load"
    second = next(x for x in lines if x["request_id"] == generated["X-Request-ID"])
    assert second["cache"] == "hit" and second["route"] == "/products/{id}"


def test_transient_database_timeout_is_retried_with_backoff(running):
    base, _, db, failing, sleeps = running
    failing.errors = [TimeoutError("slow replica")]
    status, _, body = get(f"{base}/products/p1")
    assert status == 200 and json.loads(body)["value"] == "kettle"
    assert len(sleeps) == 1 and 0 <= sleeps[0] <= 0.005  # first full-jitter delay is at most base
    m = parse_prometheus_text(get(f"{base}/metrics")[2])
    assert m["db_reads_total"] == 2 and m["db_retries_total"] == 1
    assert m['db_errors_total{kind="TimeoutError"}'] == 1


def test_database_down_gives_503_with_request_id_and_is_not_cached(running):
    base, service, db, failing, sleeps = running
    failing.errors = [ConnectionError("refused")] * 3
    status, headers, body = get(f"{base}/products/p2", {"X-Request-ID": "down-1"})
    assert status == 503 and json.loads(body) == {"error": "database unavailable", "request_id": "down-1"}
    assert len(sleeps) == 2  # 3 attempts, 2 backoffs
    # The failure was not cached: the next request goes to the (recovered) database.
    assert get(f"{base}/products/p2")[0] == 200
    m = parse_prometheus_text(get(f"{base}/metrics")[2])
    assert m['http_requests_total{method="GET",route="/products/{id}",status="503"}'] == 1
    assert m["db_reads_total"] == 4


def test_every_kind_of_database_error_is_answered_and_counted(running):
    base, service, db, failing, sleeps = running
    get(f"{base}/products/p1")  # cached
    failing.errors = [OSError(113, "No route to host")]  # neither a timeout nor a ConnectionError
    assert get(f"{base}/products/p2")[0] == 503 and sleeps == []  # not retried
    db.write = lambda key, value: (_ for _ in ()).throw(ConnectionError("refused"))
    req = urllib.request.Request(f"{base}/products/p1", data=b'{"value": "new"}', method="PUT",
                                 headers={"X-Request-ID": "put-1"})
    with pytest.raises(urllib.error.HTTPError) as caught:
        urllib.request.urlopen(req, timeout=10)
    assert caught.value.code == 503
    assert json.loads(caught.value.read()) == {"error": "database unavailable", "request_id": "put-1"}
    assert "p1" not in service.cache  # the write may have been saved, so the copy is not trusted
    m = parse_prometheus_text(get(f"{base}/metrics")[2])
    assert m['db_errors_total{kind="OSError"}'] == 1 and m['db_errors_total{kind="ConnectionError"}'] == 1
    assert m['http_requests_total{method="PUT",route="/products/{id}",status="503"}'] == 1


def test_unexpected_error_gives_a_logged_500(running, caplog):
    base, _, _, failing, _ = running
    failing.errors = [RuntimeError("bug in the driver")]
    with caplog.at_level(logging.INFO, logger="caching.http"):
        status, headers, body = get(f"{base}/products/p1", {"X-Request-ID": "bug-1"})
    assert status == 500 and json.loads(body) == {"error": "internal error", "request_id": "bug-1"}
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "caching.http"]
    assert [x["event"] for x in lines] == ["unhandled_error", "http_request"]
    assert "bug in the driver" in lines[0]["traceback"] and lines[1]["status"] == 500
    assert get(f"{base}/products/p1")[0] == 200


def test_put_counts_an_invalidation(running):
    base, *_ = running
    req = urllib.request.Request(f"{base}/products/p1", data=b'{"value": "new"}', method="PUT")
    with urllib.request.urlopen(req, timeout=10) as resp:
        assert resp.status == 200
    m = parse_prometheus_text(get(f"{base}/metrics")[2])
    assert m["cache_invalidations_total"] == 1

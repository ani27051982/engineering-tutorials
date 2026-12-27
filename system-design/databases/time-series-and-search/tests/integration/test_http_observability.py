"""Integration: /metrics, request ids and structured logs.

Author: Animesh Kumar Dubey
"""

import json
import logging
import threading

import pytest

from stores.metrics import parse_prometheus_text
from tests.integration.conftest import T0

pytestmark = pytest.mark.integration


def test_metrics_count_requests_and_both_stores(running):
    client, service, _ = running
    client.call("POST", "/write", {"series": [{"labels": {"__name__": "m", "job": "a"},
                                               "samples": [[T0, 1], [T0, 1], [T0 + 1000, 2]]}]})
    client.call("GET", "/query?q=m")
    client.call("POST", "/docs?refresh=true", {"id": "d", "body": "kafka"})
    client.call("GET", "/search?q=kafka")
    client.call("GET", "/docs/missing")
    status, headers, text = client.call("GET", "/metrics")
    assert status == 200 and headers["content-type"].startswith("text/plain; version=0.0.4")
    for family in ("http_request_duration_seconds", "tsdb_query_duration_seconds", "search_query_duration_seconds",
                   "search_query_model_latency_seconds"):
        assert f"# TYPE {family} histogram" in text
    m = parse_prometheus_text(text)
    assert m['http_requests_total{method="POST",route="/write",status="200"}'] == 1
    assert m['http_requests_total{method="GET",route="/query",status="200"}'] == 1
    assert m['http_requests_total{method="GET",route="/docs/{id}",status="404"}'] == 1
    assert m["tsdb_samples_appended_total"] == 2 and m["tsdb_samples_duplicate_total"] == 1
    assert m["tsdb_active_series"] == 1 and m["tsdb_head_memory_bytes"] > 0
    assert m['search_docs_total{result="created"}'] == 1 and m["search_shard_requests_total"] == 4
    assert m['search_queries_total{mode="query_then_fetch"}'] == 1
    assert m["search_replicas_out_of_sync"] == 0


def test_metrics_are_read_under_the_service_lock(running):
    """Bug: the gauges walked the head while writers added series ("dictionary changed size during
    iteration"), so /metrics got no answer exactly while a cardinality explosion was going on."""
    client, service, _ = running
    free = []

    def probe():
        def attempt():
            free.append(service.lock.acquire(blocking=False))
            if free[-1]:
                service.lock.release()
        other = threading.Thread(target=attempt)
        other.start()
        other.join()
        return 0

    service.registry.gauge("lock_probe", "is the lock free while the gauges are read?", fn=probe)
    assert client.call("GET", "/metrics")[0] == 200 and free == [False]


def test_metric_labels_use_route_templates_not_ids(running):
    client, _, _ = running
    client.call("GET", "/docs/secret-user-42")
    text = client.call("GET", "/metrics")[2]
    assert 'route="/docs/{id}"' in text and "secret-user-42" not in text


def test_shard_failures_and_retries_are_counted(running):
    client, service, _ = running
    client.call("POST", "/docs?refresh=true", {"id": "d", "body": "kafka"})
    service.search_cluster.set_down(0, 0)
    service.search_cluster.set_down(0, 1)
    client.call("GET", "/search?q=kafka")
    m = parse_prometheus_text(client.call("GET", "/metrics")[2])
    assert m["search_shard_failures_total"] >= 2 and m["search_shard_retries_total"] >= 1
    assert m["search_partial_results_total"] == 1


def test_request_id_is_echoed_or_generated_and_logged(running, caplog):
    client, _, _ = running
    with caplog.at_level(logging.INFO, logger="stores"):
        _, h1, _ = client.call("POST", "/docs", {"id": "d1", "body": "x"}, {"X-Request-ID": "demo-1"})
        _, h2, _ = client.call("GET", "/search?q=x", headers={"X-Request-ID": "bad id!"})
    assert h1["x-request-id"] == "demo-1" and h2["x-request-id"].startswith("req-")
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "stores.http"]
    assert lines[0]["request_id"] == "demo-1" and lines[0]["doc_id"] == "d1" and lines[0]["status"] == 201
    assert lines[1]["route"] == "/search" and lines[1]["request_id"] == h2["x-request-id"]

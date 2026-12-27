"""Integration: request ids, JSON logs and /metrics of the running server.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from scaling.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


def test_request_id_is_echoed_or_generated(running):
    client, _, _ = running
    assert client.call("GET", "/health", headers={"X-Request-ID": "abc-123"})[1]["x-request-id"] == "abc-123"
    generated = client.call("GET", "/health", headers={"X-Request-ID": "bad id with spaces"})[1]["x-request-id"]
    assert generated.startswith("req-")


def test_every_request_writes_one_json_log_line_with_its_request_id(running, caplog):
    client, _, clock = running
    client.put("p1", stock=4)
    clock.advance(250)
    with caplog.at_level(logging.INFO, logger="scaling.http"):
        client.order(("p1", 1), headers={"X-Request-ID": "order-1"})
        client.call("GET", "/products/p1", headers={"X-Request-ID": "read-1"})
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "scaling.http"]
    by_id = {line["request_id"]: line for line in lines}
    assert by_id["order-1"]["event"] == "http_request" and by_id["order-1"]["status"] == 201
    assert by_id["order-1"]["route"] == "/orders" and "lock_wait_ms" in by_id["order-1"]
    assert by_id["read-1"]["source"].startswith("replica-") and by_id["read-1"]["consistency"] == "eventual"


def test_metrics_count_requests_orders_reads_locks_and_lag(running):
    client, _, clock = running
    client.put("p1", stock=1)
    client.order(("p1", 1))
    client.order(("p1", 1))  # out of stock
    client.call("GET", "/products/p1?consistency=primary")
    status, heads, raw = client.call("GET", "/metrics")
    assert status == 200 and heads["content-type"].startswith("text/plain; version=0.0.4")
    m = parse_prometheus_text(raw.decode())
    assert m['catalog_orders_total{result="placed"}'] == 1
    assert m['catalog_orders_total{result="out_of_stock"}'] == 1
    assert m["catalog_units_sold_total"] == 1
    assert m['catalog_reads_total{source="primary"}'] == 1
    assert m['http_requests_total{method="POST",route="/orders",status="409"}'] == 1
    assert m["catalog_lock_stripes"] == 16
    assert m["catalog_lock_acquisitions_total"] >= 3
    assert m["catalog_primary_lsn"] == 2
    assert m['catalog_replica_lag_writes{replica="1"}'] == 2
    assert m['catalog_replica_lag_ms{replica="1"}'] == 0  # the oldest missing write is 0 ms old
    clock.advance(120)
    m = parse_prometheus_text(client.call("GET", "/metrics")[2].decode())
    assert m['catalog_replica_lag_ms{replica="0"}'] == 0 and m['catalog_replica_lag_ms{replica="1"}'] == 120
    clock.advance(250)
    m = parse_prometheus_text(client.call("GET", "/metrics")[2].decode())
    assert m['catalog_replica_lag_writes{replica="1"}'] == 0


def test_stale_reads_are_counted(running):
    client, _, clock = running
    client.put("p1", stock=5)
    clock.advance(250)
    client.call("GET", "/products/p1")  # fills the cache
    client.put("p1", stock=7)  # invalidates the cache; replicas are behind again
    for _ in range(2):
        client.call("GET", "/products/p1")
    m = parse_prometheus_text(client.call("GET", "/metrics")[2].decode())
    assert m['catalog_stale_reads_total{source="replica"}'] >= 1
    assert m["cache_invalidations_total"] >= 1


def test_a_404_from_a_replica_that_lags_is_a_stale_read(running):
    client, _, _ = running
    client.put("new", stock=5)
    assert client.call("GET", "/products/new")[0] == 404  # no replica has the product yet
    m = parse_prometheus_text(client.call("GET", "/metrics")[2].decode())
    assert m['catalog_reads_total{source="replica"}'] == 1
    assert m['catalog_stale_reads_total{source="replica"}'] == 1


def test_a_primary_read_is_never_counted_as_stale(running, monkeypatch):
    """An order that lands right after the read must not make the read look old."""
    client, service, _ = running
    client.put("p1", stock=5)
    catalog = service.catalog
    read = catalog.store.read_primary

    def read_then_sell(key):
        result = read(key)
        monkeypatch.setattr(catalog.store, "read_primary", read)
        catalog.place_order([("p1", 1)])
        return result

    monkeypatch.setattr(catalog.store, "read_primary", read_then_sell)
    assert client.call("GET", "/products/p1?consistency=primary")[2]["stock"] == 5
    m = parse_prometheus_text(client.call("GET", "/metrics")[2].decode())
    assert m['catalog_reads_total{source="primary"}'] == 1
    assert not [name for name in m if name.startswith("catalog_stale_reads_total{")]

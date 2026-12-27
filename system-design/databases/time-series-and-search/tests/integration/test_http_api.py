"""Integration: every route over real HTTP, with its status codes.

Author: Animesh Kumar Dubey
"""

import socket
from urllib.parse import quote

import pytest

from tests.integration.conftest import T0

pytestmark = pytest.mark.integration


def write_body(name="m", samples=((T0, 1.0),), **labels):
    return {"series": [{"labels": {"__name__": name, **labels}, "samples": [list(s) for s in samples]}]}


def test_health(running):
    client, _, _ = running
    status, _, body = client.call("GET", "/health")
    assert status == 200 and body == {"status": "ok", "active_series": 0, "docs": 0}


def test_write_then_query(running):
    client, _, clock = running
    samples = [(T0 + i * 10_000, float(i * 5)) for i in range(13)]
    status, _, out = client.call("POST", "/write", write_body("req_total", samples, job="api"))
    assert status == 200 and out["accepted"] == 13
    status, _, out = client.call("POST", "/write", write_body("req_total", samples[:3], job="api"))
    assert status == 200 and out["duplicates"] == 3 and out["accepted"] == 0
    clock.advance(120_000)
    q = quote('rate(req_total{job="api"}[2m])')
    status, _, out = client.call("GET", f"/query?q={q}")
    assert status == 200 and out["status"] == "success"
    assert out["data"]["result"] == [{"metric": {"job": "api"}, "value": [T0 + 120_000, "0.5"]}]
    q = quote("max_over_time(req_total[1m])")
    status, _, out = client.call("GET", f"/query?q={q}&start={T0 + 60_000}&end={T0 + 120_000}&step=60000")
    assert status == 200 and out["tier"] == "raw" and out["data"]["result"][0]["values"] == [
        [T0 + 60_000, "30.0"], [T0 + 120_000, "60.0"]]


@pytest.mark.parametrize("body", [b"{not json", b"", {"series": "x"}, {"nope": 1},
                                  {"series": [{"labels": {"job": "x"}, "samples": [[1, 1]]}]}])
def test_bad_writes_are_400(running, body):
    client, _, _ = running
    assert client.call("POST", "/write", body)[0] == 400


def test_write_refused_entirely_by_the_series_limit_is_429(make_running):
    client, _, _ = make_running(max_series_per_metric=4)
    client.call("POST", "/write", {"series": [{"labels": {"__name__": "m", "u": str(u)}, "samples": [[T0, 1]]}
                                              for u in range(4)]})
    status, _, out = client.call("POST", "/write", write_body(u="new-1"))
    assert status == 429 and out["rejected"]["series_limit"] == 1


def test_query_errors(make_running):
    client, _, _ = make_running(max_query_series=2)
    client.call("POST", "/write", {"series": [{"labels": {"__name__": "m", "u": str(u)}, "samples": [[T0, 1]]}
                                              for u in range(3)]})
    assert client.call("GET", "/query?q=" + quote("rate(m"))[0] == 400
    assert client.call("GET", "/query?q=m&start=1")[0] == 400
    assert client.call("GET", "/query?q=m&time=abc")[0] == 400
    status, _, body = client.call("GET", "/query?q=m")
    assert status == 422 and body["error"] == "query_limit"
    assert client.call("POST", "/query?q=m")[0] == 405


def test_percentile_over_a_rollup_tier_is_422(running):
    client, service, clock = running
    for h in range(4):
        clock.advance(3_600_000)
        client.call("POST", "/write", write_body("lat", [(T0 + h * 3_600_000 + i * 60_000, float(i))
                                                        for i in range(60)]))
    clock.advance(20 * 86_400_000)
    client.call("POST", "/write", write_body("other", [(clock.now_ms(), 1.0)]))
    q = quote("quantile_over_time(0.99, lat[1h])")
    status, _, body = client.call("GET", f"/query?q={q}&start={T0 + 3_600_000}&end={T0 + 7_200_000}&step=3600000")
    assert status == 422 and "roll up" in body["message"]


def test_document_lifecycle(running):
    client, _, clock = running
    doc = {"id": "d-1", "title": "Kafka partitions", "body": "leader election and replicas"}
    status, _, out = client.call("POST", "/docs", doc)
    assert status == 201 and out["result"] == "created" and out["searchable_at_ms"] > clock.now_ms()
    assert client.call("GET", "/search?q=kafka")[2]["total"] == 0  # not refreshed yet
    assert client.call("GET", "/docs/d-1")[0] == 200  # real-time get sees it
    clock.advance(1_000)
    status, _, out = client.call("GET", "/search?q=kafka+partition&k=5")
    assert status == 200 and out["hits"][0]["_id"] == "d-1" and out["_shards"]["failed"] == 0
    assert client.call("POST", "/docs?refresh=true", {**doc, "body": "updated"})[0] == 200
    status, _, out = client.call("DELETE", "/docs/d-1?refresh=true")
    assert status == 200 and out["result"] == "deleted"
    assert client.call("GET", "/docs/d-1")[0] == 404 and client.call("DELETE", "/docs/d-1")[0] == 404
    assert client.call("GET", "/search?q=kafka")[2]["total"] == 0


def test_wait_for_and_refresh(running):
    client, _, _ = running
    status, _, _ = client.call("POST", "/docs?refresh=wait_for", {"id": "w", "body": "zookeeper"})
    assert status == 201 and client.call("GET", "/search?q=zookeeper")[2]["total"] == 1
    client.call("POST", "/docs", {"id": "r", "body": "etcd"})
    assert client.call("POST", "/refresh")[0] == 200
    assert client.call("GET", "/search?q=etcd")[2]["total"] == 1


def test_external_versions_give_409_for_stale_and_conflicting_writes(running):
    client, _, _ = running
    assert client.call("POST", "/docs", {"id": "v", "body": "a", "version": 5})[0] == 201
    assert client.call("POST", "/docs", {"id": "v", "body": "a", "version": 5})[0] == 200  # noop retry
    assert client.call("POST", "/docs", {"id": "v", "body": "b", "version": 5})[0] == 409
    status, _, out = client.call("POST", "/docs", {"id": "v", "body": "old", "version": 4})
    assert status == 409 and out["result"] == "stale"


def test_if_version_refuses_a_lost_update(running):
    """Two editors read version 1: the second to write gets 409 instead of overwriting the first."""
    client, _, _ = running
    assert client.call("POST", "/docs", {"id": "p", "body": "a", "if_version": 0})[0] == 201  # must not exist yet
    assert client.call("POST", "/docs", {"id": "p", "body": "editor 1", "if_version": 1})[2]["_version"] == 2
    status, _, out = client.call("POST", "/docs", {"id": "p", "body": "editor 2", "if_version": 1})
    assert status == 409 and out["result"] == "conflict" and out["_version"] == 2
    assert client.call("GET", "/docs/p")[2]["_source"]["body"] == "editor 1"


def test_delete_with_wait_for_and_a_down_primary(running):
    client, service, _ = running
    client.call("POST", "/docs?refresh=true", {"id": "a", "body": "kafka"})
    assert client.call("DELETE", "/docs/a?refresh=maybe")[0] == 400
    shard = service.search_cluster.route("a")
    service.search_cluster.set_down(shard, 0)
    assert client.call("DELETE", "/docs/a")[0] == 503 and client.call("GET", "/docs/a")[0] == 200
    service.search_cluster.set_down(shard, 1)
    status, _, out = client.call("GET", "/docs/a")
    assert status == 503 and out["error"] == "unavailable"
    service.search_cluster.set_down(shard, 0, False)
    service.search_cluster.set_down(shard, 1, False)
    assert client.call("DELETE", "/docs/a?refresh=wait_for")[2]["result"] == "deleted"
    assert client.call("GET", "/search?q=kafka")[2]["total"] == 0


def test_a_search_with_routing_asks_one_shard(running):
    client, _, _ = running
    for i in range(12):
        client.call("POST", "/docs?refresh=true", {"id": f"a{i}", "body": "zebra", "routing": "acme"})
    out = client.call("GET", "/search?q=zebra&k=20&routing=acme")[2]
    assert out["total"] == 12 and out["cost"]["shard_requests"] == 1 and out["_shards"]["total"] == 1
    assert client.call("GET", "/search?q=zebra")[2]["cost"]["shard_requests"] == 4
    assert client.call("GET", "/search?q=zebra&routing=" + "x" * 129)[0] == 400


@pytest.mark.parametrize("path,body", [("/docs", {"id": "bad id"}), ("/docs", {"title": "x"}),
                                       ("/docs", {"id": "a\n"}), ("/docs", {"id": "a", "routing": 5}),
                                       ("/docs?refresh=maybe", {"id": "x"}), ("/docs", b"[1,2]")])
def test_bad_documents_are_400(running, path, body):
    client, _, _ = running
    assert client.call("POST", path, body)[0] == 400


def test_search_parameters_and_partial_results(running):
    client, service, _ = running
    client.call("POST", "/docs?refresh=true", {"id": "a", "body": "kafka"})
    for bad in ("/search", "/search?q=x&mode=nope", "/search?q=x&k=0", "/search?q=x&operator=xor", "/search?q=x&k=z"):
        assert client.call("GET", bad)[0] == 400, bad
    assert client.call("GET", "/search?q=kafka&mode=dfs_query_then_fetch")[2]["total"] == 1
    shard = service.search_cluster.route("a")
    service.search_cluster.set_down(shard, 0)
    service.search_cluster.set_down(shard, 1)
    status, _, out = client.call("GET", "/search?q=kafka")
    assert status == 200 and out["_shards"]["failed"] == 1 and out["total"] == 0
    status, _, out = client.call("GET", "/search?q=kafka&allow_partial=false")
    assert status == 503 and out["error"] == "shards_failed"
    assert client.call("POST", "/docs", {"id": "a", "body": "x"})[0] == 503


def test_unknown_routes_methods_and_large_bodies(running):
    client, _, _ = running
    assert client.call("GET", "/nope")[0] == 404
    assert client.call("GET", "/write")[0] == 405 and client.call("PUT", "/docs/x")[0] == 405
    assert client.call("GET", "/docs")[0] == 405 and client.call("GET", "/refresh")[0] == 405
    assert client.call("GET", "/docs/a%0A")[0] == 400
    for method, path in (("POST", "/health"), ("POST", "/metrics"), ("PATCH", "/docs/a"), ("OPTIONS", "/search"),
                         ("HEAD", "/health")):
        status, headers, _ = client.call(method, path) if method != "HEAD" else (*client.head(path), None)
        assert status == 405 and headers["content-type"] == "application/json" and "x-request-id" in headers


def test_a_body_above_8_mb_is_refused_before_it_is_read(running):
    client, _, _ = running
    with socket.create_connection(("127.0.0.1", client.port), timeout=10) as sock:
        sock.sendall(b"POST /write HTTP/1.1\r\nHost: x\r\nContent-Length: 9000000\r\n\r\n")
        reply = sock.recv(4096).decode()
    assert reply.startswith("HTTP/1.1 413")

"""Integration: /metrics, request ids, logs, cache headers and the deploy routes over real HTTP.

Author: Animesh Kumar Dubey
"""

import http.client
import json
import logging
import urllib.error
import urllib.request

import pytest

from autocomplete.aggregation import DAY_MS
from autocomplete.clock import FakeClock
from autocomplete.http_api import make_server, serve_in_background
from autocomplete.identity import UserTokens
from autocomplete.metrics import parse_prometheus_text
from autocomplete.scaled import ScaledAutocomplete
from autocomplete.workload import DAY0_MS, query_log

pytestmark = pytest.mark.integration

TOKENS = UserTokens.random()
AS_ANA = {"Authorization": f"Bearer {TOKENS.issue('ana')}"}


@pytest.fixture
def running():
    clock = FakeClock(DAY0_MS + 7 * DAY_MS - 3_600_000)
    service = ScaledAutocomplete(clock, shards=4, replicas_per_shard=2)
    service.ingest(query_log())
    service.rebuild()
    server = make_server(service, tokens=TOKENS)
    serve_in_background(server)
    yield f"http://127.0.0.1:{server.server_address[1]}", service, clock
    server.shutdown()
    server.server_close()


def call(url, method="GET", body=None, headers=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method,
                                 headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, dict(resp.headers), resp.read().decode()
    except urllib.error.HTTPError as err:
        return err.code, dict(err.headers), err.read().decode()


def test_metrics_endpoint_is_prometheus_text_and_counts_the_work(running):
    base, _, _ = running
    call(f"{base}/suggest?q=we")
    call(f"{base}/suggest?q=we")
    call(f"{base}/suggest?q=we&k=99")
    call(f"{base}/queries", "POST", {"query": "weather", "user": "ana"}, AS_ANA)
    status, headers, body = call(f"{base}/metrics")
    assert status == 200 and headers["Content-Type"].startswith("text/plain; version=0.0.4")
    assert "# TYPE http_request_duration_seconds histogram" in body and "# TYPE index_version gauge" in body
    m = parse_prometheus_text(body)
    assert m['http_requests_total{method="GET",route="/suggest",status="200"}'] == 2
    assert m['http_requests_total{method="GET",route="/suggest",status="400"}'] == 1
    assert m['http_requests_total{method="POST",route="/queries",status="202"}'] == 1
    assert m['suggest_requests_total{cache="miss"}'] == 1 and m['suggest_requests_total{cache="hit"}'] == 1
    assert m["index_version"] == 1 and m["index_queries"] == 72 and m["blocklist_terms"] == 3
    assert m["http_request_duration_seconds_count"] == 4  # the /metrics call is counted after it renders
    assert sum(v for k, v in m.items() if k.startswith("shard_requests_total")) >= 1


def test_request_id_is_echoed_or_generated_and_logged(running, caplog):
    base, _, _ = running
    with caplog.at_level(logging.INFO, logger="autocomplete.http"):
        _, given, _ = call(f"{base}/suggest?q=wea", headers={"X-Request-ID": "abc-123"})
        _, made, _ = call(f"{base}/suggest?q=wea", headers={"X-Request-ID": "bad id with spaces"})
    assert given["X-Request-ID"] == "abc-123"
    assert made["X-Request-ID"].startswith("req-")
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "autocomplete.http"]
    assert {line["request_id"] for line in lines} == {"abc-123", made["X-Request-ID"]}
    assert all(line["event"] == "http_request" and line["route"] == "/suggest" for line in lines)


def test_cache_headers_tell_the_edge_what_it_may_store(running):
    base, _, _ = running
    _, short, body = call(f"{base}/suggest?q=w")
    assert short["Cache-Control"] == "public, max-age=300" and short["X-Index-Version"] == "1"
    assert call(f"{base}/suggest?q=weather%20r")[1]["Cache-Control"] == "public, max-age=0"
    call(f"{base}/queries", "POST", {"query": "weather in paris", "user": "ana"}, AS_ANA)
    _, mine, body = call(f"{base}/suggest?q=we&user=ana", headers=AS_ANA)
    assert mine["Cache-Control"] == "private, max-age=0"
    assert json.loads(body)["suggestions"][0] == {"query": "weather in paris", "score": 1000, "fuzzy": False,
                                                  "matched_prefix": "we", "source": "history"}


def test_rebuild_rejected_with_409_rollback_and_blocklist_routes(running):
    base, service, clock = running
    assert call(f"{base}/rollback", "POST")[0] == 409  # nothing to roll back to yet
    service.builder.shard_count = 3  # a misconfigured build job
    status, _, body = call(f"{base}/rebuild", "POST")
    assert status == 409 and "3 shards, the cluster serves 4" in json.loads(body)["problems"]
    service.builder.shard_count = 4
    clock.advance(60_000)
    status, _, body = call(f"{base}/rebuild", "POST")
    assert status == 200 and json.loads(body)["version"] == 3
    status, _, body = call(f"{base}/rollback", "POST")
    assert status == 200 and json.loads(body)["version"] == 1
    status, _, body = call(f"{base}/blocklist", "POST", {"term": "netflix"})
    assert status == 200 and json.loads(body)["added"] is True
    assert "netflix" not in call(f"{base}/suggest?q=net")[2]
    assert call(f"{base}/blocklist", "POST", {"nope": 1})[0] == 400
    m = parse_prometheus_text(call(f"{base}/metrics")[2])
    assert m['index_deploys_total{result="rejected"}'] == 1 and m["index_rollbacks_total"] == 1


def test_body_of_a_post_without_fields_is_consumed(running):
    """Bug: /rebuild ignored its body, so '{}' stayed in the socket and the next
    request on the same keep-alive connection was parsed as '{}GET' (HTTP 501)."""
    base, _, _ = running
    conn = http.client.HTTPConnection(base.removeprefix("http://"), timeout=10)
    conn.request("POST", "/rebuild", body=b"{}", headers={"Content-Type": "application/json"})
    first = conn.getresponse()
    first.read()
    conn.request("GET", "/suggest?q=wea")
    second = conn.getresponse()
    assert first.status in (200, 409) and second.status == 200
    assert json.loads(second.read())["prefix"] == "wea"
    conn.close()

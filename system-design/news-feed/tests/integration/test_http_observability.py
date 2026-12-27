"""Integration: /metrics, request ids, structured logs and the new routes over real HTTP.

Author: Animesh Kumar Dubey
"""

import json
import logging
import urllib.error
import urllib.request

import pytest

from newsfeed import FakeClock, NewsFeedService, scaled_fanout
from newsfeed.http_api import make_server, serve_in_background
from newsfeed.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


@pytest.fixture
def running():
    clock = FakeClock(1_700_000_000_000)
    service = NewsFeedService(clock, fanout_factory=scaled_fanout(celebrity_threshold=3, shards=4, batch_size=2,
                                                                  ttl_ms=600_000))
    server = make_server(service)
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
            raw = resp.read().decode()
            return resp.status, dict(resp.headers), raw
    except urllib.error.HTTPError as err:
        return err.code, dict(err.headers), err.read().decode()


def test_metrics_endpoint_is_prometheus_text_and_counts_feed_work(running):
    base, _, clock = running
    for fan in ("bo", "cy"):
        call(f"{base}/follows/{fan}/ana", "PUT")
    call(f"{base}/posts", "POST", {"author": "ana", "text": "hello"})
    call(f"{base}/feed/bo")
    call(f"{base}/feed/bo?limit=0")
    status, headers, body = call(f"{base}/metrics")
    assert status == 200 and headers["Content-Type"].startswith("text/plain; version=0.0.4")
    assert "# TYPE http_request_duration_seconds histogram" in body
    assert "# TYPE fanout_queue_depth gauge" in body
    m = parse_prometheus_text(body)
    assert m['http_requests_total{method="PUT",route="/follows/{follower}/{followee}",status="200"}'] == 2
    assert m['http_requests_total{method="POST",route="/posts",status="201"}'] == 1
    assert m['http_requests_total{method="GET",route="/feed/{user}",status="200"}'] == 1
    assert m['http_requests_total{method="GET",route="/feed",status="400"}'] == 1
    assert m["posts_published_total"] == 1
    assert m['feed_reads_total{ranking="full"}'] == 1
    assert m['follow_changes_total{change="follow"}'] == 2
    assert m["fanout_tasks_total"] >= 1 and m["fanout_queue_depth"] == 0  # tests drain inline
    assert m["timeline_cache_misses_total"] == 1  # bo had no timeline (active-users-only mode): rebuilt
    assert m["timeline_cache_rebuilds_total"] >= 1 and m["timeline_cache_bytes"] > 0
    assert m['http_request_duration_seconds_bucket{le="+Inf"}'] == 5  # the scrape itself is not yet counted


def test_request_id_is_echoed_or_generated_and_logged(running, caplog):
    base, *_ = running
    with caplog.at_level(logging.INFO, logger="newsfeed.http"):
        _, headers, _ = call(f"{base}/feed/bo", headers={"X-Request-ID": "abc-123"})
        _, generated, _ = call(f"{base}/feed/bo", headers={"X-Request-ID": "bad id with spaces"})
    assert headers["X-Request-ID"] == "abc-123"
    assert generated["X-Request-ID"].startswith("req-")
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "newsfeed.http"]
    assert lines[0]["request_id"] == "abc-123" and lines[0]["route"] == "/feed/{user}"
    assert lines[0]["event"] == "http_request" and lines[0]["status"] == 200 and "duration_ms" in lines[0]


def test_delete_session_and_hide_seen_routes(running):
    base, service, clock = running
    call(f"{base}/follows/bo/ana", "PUT")
    _, _, raw = call(f"{base}/posts", "POST", {"author": "ana", "text": "first"})
    first = json.loads(raw)
    clock.advance(60_000)
    call(f"{base}/posts", "POST", {"author": "ana", "text": "second"})
    assert json.loads(call(f"{base}/sessions/bo", "POST")[2]) == {"warmed": True}
    assert json.loads(call(f"{base}/sessions/bo", "POST")[2]) == {"warmed": False}
    feed = json.loads(call(f"{base}/feed/bo?limit=1")[2])
    assert [i["text"] for i in feed["items"]] == ["second"] and feed["ranking"] == "full"
    clock.advance(1)
    fresh = json.loads(call(f"{base}/feed/bo?hide_seen=1")[2])
    assert [i["text"] for i in fresh["items"]] == ["first"]
    assert call(f"{base}/posts/{first['post_id']}?author=bo", "DELETE")[0] == 403
    assert json.loads(call(f"{base}/posts/{first['post_id']}?author=ana", "DELETE")[2]) == {
        "deleted": first["post_id"]}
    assert call(f"{base}/posts/{first['post_id']}?author=ana", "DELETE")[0] == 404
    assert [i["text"] for i in json.loads(call(f"{base}/feed/bo")[2])["items"]] == ["second"]
    m = parse_prometheus_text(call(f"{base}/metrics")[2])
    assert m["posts_deleted_total"] == 1 and m["feed_seen_filtered_total"] == 1

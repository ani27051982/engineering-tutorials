"""Integration: /metrics, request ids and structured logs over real HTTP.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from photofeed.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration


def _metrics(client):
    st, headers, raw = client.call("GET", "/metrics")
    assert st == 200 and headers["content-type"].startswith("text/plain; version=0.0.4")
    return parse_prometheus_text(raw.decode())


def test_every_request_is_counted_by_route_template_not_raw_path(running):
    client, _, _ = running
    ann = client.user("ann")
    client.call("GET", f"/posts/999?viewer_id={ann}")
    client.call("GET", "/does/not/exist")
    m = _metrics(client)
    assert m['http_requests_total{method="POST",route="/users",status="201"}'] == 1
    assert m['http_requests_total{method="GET",route="/posts/{id}",status="404"}'] == 1
    assert m['http_requests_total{method="GET",route="unknown",status="404"}'] == 1
    assert not any("999" in k for k in m)  # ids never become label values
    assert m['http_request_duration_seconds_count{route="/users"}'] == 1


def test_pipeline_feed_and_cdn_metrics(running):
    client, _, _ = running
    ann, ben = client.user("ann"), client.user("ben")
    client.follow(ben, ann)
    client.post(ann, "p")
    m = _metrics(client)
    assert m['queue_depth{queue="media"}'] == 1 and m['photo_posts_total{result="created"}'] == 1
    client.process()
    client.feed(ben)
    m = _metrics(client)
    assert m['queue_depth{queue="media"}'] == 0 and m['queue_depth{queue="fanout"}'] == 0
    assert m['media_jobs_total{queue="media",result="ok"}'] == 1
    assert m['media_jobs_total{queue="fanout",result="ok"}'] == 1
    assert m['feed_reads_total{path="cache_hit"}'] == 1 and m["feed_posts_served_total"] == 1
    assert m["post_processing_seconds_count"] == 1 and m["fanout_lag_seconds_count"] == 1
    assert m["dead_letter_jobs"] == 0 and m["follow_outbox_depth"] == 0


def test_request_id_is_echoed_or_generated(running):
    client, _, _ = running
    _, h, _ = client.call("GET", "/health", headers={"X-Request-ID": "trace-abc.1"})
    assert h["x-request-id"] == "trace-abc.1"
    _, h, _ = client.call("GET", "/health", headers={"X-Request-ID": "bad id with spaces"})
    assert h["x-request-id"].startswith("req-")


def test_one_json_log_line_per_request_with_the_request_id(running, caplog):
    client, _, _ = running
    with caplog.at_level(logging.INFO, logger="photofeed"):
        client.call("POST", "/users", {"username": "ann"}, headers={"X-Request-ID": "rid-42"})
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.getMessage().startswith("{")]
    http_lines = [ln for ln in lines if ln["event"] == "http_request"]
    assert len(http_lines) == 1 and http_lines[0]["request_id"] == "rid-42"
    assert http_lines[0]["route"] == "/users" and http_lines[0]["status"] == 201
    assert any(ln["event"] == "user_created" and ln["request_id"] == "rid-42" for ln in lines)

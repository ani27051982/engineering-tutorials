"""Integration: request ids, JSON log lines and /metrics against the live service.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from hotel.metrics import parse_prometheus_text
from tests.integration.conftest import booking

pytestmark = pytest.mark.integration


def test_request_id_is_echoed_or_generated(running):
    client, _ = running
    assert client.call("GET", "/health", headers={"X-Request-ID": "abc-123"})[1]["x-request-id"] == "abc-123"
    assert client.call("GET", "/health", headers={"X-Request-ID": "bad id!"})[1]["x-request-id"].startswith("req-")


def test_every_request_logs_one_json_line_with_its_request_id(running, caplog):
    client, _ = running
    with caplog.at_level(logging.INFO, logger="hotel"):
        client.call("POST", "/reservations", booking(), headers={"Idempotency-Key": "k", "X-Request-ID": "trace-9"})
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.getMessage().startswith("{")]
    mine = [x for x in lines if x.get("request_id") == "trace-9"]
    assert {x["event"] for x in mine} >= {"http_request", "reservation"}
    http = next(x for x in mine if x["event"] == "http_request")
    assert http["status"] == 201 and http["route"] == "/reservations"


def test_metrics_count_requests_results_and_invariants(running):
    client, live = running
    client.call("POST", "/reservations", booking(), headers={"Idempotency-Key": "k"})
    client.call("POST", "/reservations", booking(), headers={"Idempotency-Key": "k"})
    client.call("GET", "/search?city=porto&check_in=2027-05-01&check_out=2027-05-02")
    status, h, text = client.call("GET", "/metrics")
    assert status == 200 and h["content-type"].startswith("text/plain")
    m = parse_prometheus_text(text)
    assert m['hotel_reservations_total{result="confirmed"}'] == 1
    assert m["hotel_idempotent_replays_total"] == 1
    assert m['hotel_search_requests_total{source="cache"}'] == 1
    assert m['http_requests_total{method="POST",route="/reservations",status="201"}'] == 2
    assert m["hotel_nights_over_allowance"] == 0
    assert m['hotel_reservations_by_status{status="confirmed"}'] == 1
    assert "hotel_cache_lag_seconds" in m and "hotel_reserve_duration_seconds_count" in m

"""``/metrics`` per port and adapter, JSON logs that carry the request id, and a short real load run.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from bank.loadtest import run_http_load
from bank.metrics import parse_prometheus_text

pytestmark = pytest.mark.integration

T = {"from": "alice", "to": "bob", "amount": 100, "currency": "USD"}


def metrics(api):
    return parse_prometheus_text(api.call("GET", "/metrics")[1])


def test_metrics_show_latency_and_calls_per_port_and_adapter(api):
    api.call("POST", "/transfers", T, key="k1")
    api.call("POST", "/payouts", {"account": "alice", "beneficiary": "acme", "amount": 5, "currency": "USD"}, key="p")
    api.call("POST", "/admin/notifications")
    m = metrics(api)
    for port, adapter in (("repository", "sharded-sqlite"), ("payments", "legacy-acl"), ("notifier", "memory")):
        assert m[f'port_call_duration_seconds_count{{port="{port}",adapter="{adapter}"}}'] >= 1
        assert f'port_call_duration_seconds_quantile{{port="{port}",adapter="{adapter}",quantile="0.99"}}' in m
    assert m['port_calls_total{port="payments",adapter="legacy-acl",operation="pay_out",outcome="ok"}'] == 1
    assert m['port_calls_total{port="repository",adapter="sharded-sqlite",operation="commit",outcome="ok"}'] >= 5


def test_metrics_count_commands_replays_and_errors(api):
    api.call("POST", "/transfers", T, key="k1")
    api.call("POST", "/transfers", T, key="k1")
    api.call("POST", "/transfers", {**T, "amount": 7}, key="k1")
    m = metrics(api)
    assert m['bank_commands_total{command="transfer",result="completed"}'] == 1
    assert m['bank_commands_total{command="transfer",result="replayed"}'] == 1
    assert m['bank_commands_total{command="transfer",result="idempotency_key_reused"}'] == 1
    assert m["bank_idempotent_replays_total"] == 1
    assert m['http_requests_total{method="POST",route="/transfers",status="422"}'] == 1
    assert m['bank_shard_accounts{shard="0"}'] + m['bank_shard_accounts{shard="1"}'] == 3
    assert m["bank_outbox_pending"] == 5 and m["bank_payouts_pending"] == 0
    assert m["payments_breaker_state"] == 0


def test_http_log_lines_are_json_with_the_callers_request_id(api, caplog):
    with caplog.at_level(logging.INFO, logger="bank.http"):
        api.call("POST", "/transfers", T, key="k1", headers={"X-Request-ID": "trace-42"})
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "bank.http"]
    assert lines[-1]["event"] == "http_request" and lines[-1]["request_id"] == "trace-42"
    assert (lines[-1]["route"], lines[-1]["status"], lines[-1]["idempotency_key"]) == ("/transfers", 201, "k1")


def test_slow_port_calls_are_logged_with_the_request_id(api, running, caplog):
    running.app.observer.slow_s = 0.0  # log every call
    with caplog.at_level(logging.INFO, logger="bank.ports"):
        api.call("POST", "/payouts", {"account": "alice", "beneficiary": "acme", "amount": 5, "currency": "USD"},
                 key="p", headers={"X-Request-ID": "trace-7"})
    slow = [json.loads(r.getMessage()) for r in caplog.records if r.name == "bank.ports"]
    assert {s["port"] for s in slow} == {"repository", "payments"}
    assert {s["request_id"] for s in slow} == {"trace-7"}


def test_a_short_real_load_run_passes_every_correctness_check():
    result = run_http_load(transfers=400, clients=4, accounts=20, hot=2, seed=3)
    assert result["checks"] == {name: True for name in result["checks"]}
    assert result["replays"] > 0

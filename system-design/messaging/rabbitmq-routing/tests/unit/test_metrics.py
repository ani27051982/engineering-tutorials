"""Unit tests for the metrics module: counters, gauges, histogram, Prometheus text, logs.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from amqp_broker.metrics import Histogram, Registry, log_event, parse_prometheus_text

pytestmark = pytest.mark.unit


def test_counter_with_labels_and_total():
    reg = Registry()
    c = reg.counter("hits_total", "hits", ("node",))
    c.inc(node="a")
    c.inc(2, node="b")
    assert c.value(node="a") == 1 and c.value(node="b") == 2 and c.total() == 3
    with pytest.raises(ValueError):
        c.inc(-1, node="a")
    with pytest.raises(ValueError):
        c.inc(wrong="x")


def test_gauge_set_and_callback():
    reg = Registry()
    g = reg.gauge("entries", "entries")
    g.set(5)
    assert g.value() == 5
    size = [3]
    cb = reg.gauge("live", "live", fn=lambda: size[0])
    size[0] = 7
    assert cb.value() == 7
    assert "live 7" in reg.expose()


def test_histogram_percentiles_are_exact_nearest_rank():
    h = Histogram("lat", "latency", window=None)
    for v in range(1, 101):  # 1 .. 100
        h.observe(v / 1000)
    assert h.percentiles() == {"p50": 0.05, "p95": 0.095, "p99": 0.099}
    assert h.count == 100 and h.sum == pytest.approx(5.05)


def test_histogram_window_keeps_only_recent_samples():
    h = Histogram("lat", "latency", window=3)
    for v in (10.0, 0.1, 0.2, 0.3):
        h.observe(v)
    assert h.quantile(1.0) == 0.3  # the old 10 s outlier left the window
    assert h.count == 4  # but every observation is still counted


def test_prometheus_text_has_help_type_and_cumulative_buckets():
    reg = Registry()
    reg.counter("requests_total", "all requests", ("route",)).inc(route="/x")
    h = reg.histogram("latency_seconds", "latency", buckets=(0.1, 1.0))
    for v in (0.05, 0.5, 5.0):
        h.observe(v)
    text = reg.expose()
    assert "# HELP requests_total all requests\n# TYPE requests_total counter" in text
    assert "# TYPE latency_seconds histogram" in text
    parsed = parse_prometheus_text(text)
    assert parsed['requests_total{route="/x"}'] == 1
    assert parsed['latency_seconds_bucket{le="0.1"}'] == 1
    assert parsed['latency_seconds_bucket{le="1"}'] == 2
    assert parsed['latency_seconds_bucket{le="+Inf"}'] == 3
    assert parsed["latency_seconds_count"] == 3
    assert parsed["latency_seconds_sum"] == pytest.approx(5.55)


def test_callback_counter_and_zero_series():
    reg = Registry()
    seen = [4]
    reg.counter("evictions_total", "evictions", fn=lambda: seen[0])
    reg.counter("retries_total", "retries")
    parsed = parse_prometheus_text(reg.expose())
    assert parsed == {"evictions_total": 4, "retries_total": 0}


def test_registry_refuses_duplicate_names():
    reg = Registry()
    reg.counter("x", "x")
    with pytest.raises(ValueError):
        reg.gauge("x", "x")


def test_log_event_writes_one_json_line_with_request_id(caplog):
    logger = logging.getLogger("test.metrics")
    with caplog.at_level(logging.INFO, logger="test.metrics"):
        line = log_event(logger, "timeline_miss", "req-7", user="bo", rebuild_ms=2.5)
    record = json.loads(caplog.records[-1].getMessage())
    assert record == {"event": "timeline_miss", "request_id": "req-7", "rebuild_ms": 2.5, "user": "bo"}
    assert list(record)[:2] == ["event", "request_id"]
    assert caplog.records[-1].getMessage() == line


def test_before_expose_hooks_refresh_gauges_and_clear_forgets_old_labels():
    reg = Registry()
    g = reg.gauge("depth", "depth", ("queue",))
    queues = {"a": 3, "b": 1}

    def refresh():
        g.clear()
        for name, depth in queues.items():
            g.set(depth, queue=name)

    reg.before_expose(refresh)
    assert parse_prometheus_text(reg.expose()) == {'depth{queue="a"}': 3, 'depth{queue="b"}': 1}
    del queues["b"]
    assert parse_prometheus_text(reg.expose()) == {'depth{queue="a"}': 3}


def test_replacing_a_gauge_swaps_the_whole_set():
    g = Registry().gauge("depth", "depth", ("queue",))
    g.set(3, queue="a")
    g.replace([(1, {"queue": "b"}), (2, {"queue": "c"})])
    assert g.expose()[2:] == ['depth{queue="b"} 1', 'depth{queue="c"} 2']


def test_broker_metrics_track_a_message_from_publish_to_dead_letter():
    from amqp_broker import Broker, FakeClock

    clock = FakeClock(0)
    b = Broker(clock)
    b.declare_exchange("dlx", "fanout")
    b.declare_queue("dead")
    b.bind("dlx", "dead")
    b.declare_queue("q", arguments={"x-dead-letter-exchange": "dlx"})
    ch = b.channel()
    ch.confirm_select()
    for i in range(3):
        ch.basic_publish("", "q", f"m{i}")
    ch.basic_publish("", "nowhere", "lost")
    d = ch.basic_get("q")
    ch.basic_nack(d.delivery_tag, requeue=True)
    ch.basic_ack(ch.basic_get("q").delivery_tag)
    ch.basic_reject(ch.basic_get("q").delivery_tag, requeue=False)
    ch.basic_get("q")  # left unacked
    m = parse_prometheus_text(b.registry.expose())
    assert m['amqp_messages_published_total{exchange="(default)"}'] == 4
    assert m['amqp_messages_enqueued_total{queue="q"}'] == 3
    assert m['amqp_messages_unroutable_total{result="dropped"}'] == 1
    assert m['amqp_messages_delivered_total{queue="q"}'] == 4
    assert m['amqp_messages_redelivered_total{queue="q"}'] == 1
    assert m['amqp_messages_requeued_total{queue="q"}'] == 1
    assert m['amqp_messages_acked_total{queue="q"}'] == 1
    assert m['amqp_messages_dead_lettered_total{queue="q",reason="rejected"}'] == 1
    assert m['amqp_queue_messages_ready{queue="dead"}'] == 1
    assert m['amqp_queue_messages_unacked{queue="q"}'] == 1
    assert m['amqp_queue_messages_ready{queue="q"}'] == 0
    assert m['amqp_confirms_total{result="ack"}'] == 4
    x_death = b.queues["dead"].ready()[0].message.properties.headers_size
    assert x_death > 0 and m["amqp_memory_used_bytes"] == 4 + x_death  # bodies "m0" in dead and "m2" unacked
    assert m["amqp_memory_alarm"] == 0


def test_broker_logs_dead_lettering_with_the_correlation_id(caplog):
    from amqp_broker import Broker, FakeClock, Properties

    b = Broker(FakeClock(0))
    b.declare_queue("parking")
    b.declare_queue("q", arguments={"x-message-ttl": 5, "x-dead-letter-exchange": "",
                                    "x-dead-letter-routing-key": "parking"})
    with caplog.at_level(logging.INFO, logger="amqp_broker"):
        b.channel().basic_publish("", "q", "m", Properties(correlation_id="order-42"))
        b.clock.advance(5)
        b.tick()
    lines = [json.loads(r.getMessage()) for r in caplog.records if r.name == "amqp_broker"]
    assert any(x["event"] == "dead_lettered" and x["request_id"] == "order-42" and x["reason"] == "expired"
               for x in lines)

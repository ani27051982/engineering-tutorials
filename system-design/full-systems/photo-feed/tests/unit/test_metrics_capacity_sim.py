"""Unit: metrics and logs, the capacity plan and the virtual-clock simulation.

Author: Animesh Kumar Dubey
"""

import json
import logging

import pytest

from photofeed.capacity import Assumptions, plan, scaled
from photofeed.metrics import Registry, log_event, parse_prometheus_text
from photofeed.simulation import Workload, pct, run_config
from tests.helpers import make_service, publish, users

pytestmark = pytest.mark.unit


def test_registry_exposes_counters_gauges_and_labelled_histograms():
    r = Registry()
    c = r.counter("things_total", "things", ("kind",))
    c.inc(kind="a")
    c.inc(2, kind='b"q')
    r.gauge("depth", "depth", ("queue",), fn=lambda: {"x": 3})
    h = r.histogram("lat_seconds", "lat", ("route",))
    for v in (0.001, 0.002, 0.003, 0.2):
        h.observe(v, route="/feed")
    text = r.expose()
    parsed = parse_prometheus_text(text)
    assert parsed['things_total{kind="a"}'] == 1 and parsed['things_total{kind="b\\"q"}'] == 2
    assert parsed['depth{queue="x"}'] == 3 and parsed['lat_seconds_count{route="/feed"}'] == 4
    assert "# TYPE lat_seconds histogram" in text and 'le="+Inf"' in text
    assert h.quantile(0.5, route="/feed") == pytest.approx(0.002, rel=0.1)
    with pytest.raises(ValueError):
        r.counter("things_total", "again")


def test_log_event_is_one_json_line_with_the_request_id(caplog):
    with caplog.at_level(logging.INFO, logger="t"):
        line = log_event(logging.getLogger("t"), "feed_read", "req-9", viewer=4, returned=10)
    rec = json.loads(line)
    assert list(rec)[:2] == ["event", "request_id"] and rec["request_id"] == "req-9" and rec["returned"] == 10
    assert caplog.records[0].getMessage() == line


def test_service_metrics_follow_the_work():
    svc, clock = make_service()
    ann, ben = users(svc, "ann", "ben")
    svc.follow(ben, ann)
    pid = publish(svc, clock, ann, "p")
    svc.read_feed(ben)
    svc.like(ben, pid)
    m = parse_prometheus_text(svc.registry.expose())
    assert m['photo_posts_total{result="created"}'] == 1 and m['photo_posts_total{result="ready"}'] == 1
    assert m['media_jobs_total{queue="media",result="ok"}'] == 1 and m["fanout_writes_total"] == 1
    assert m['feed_reads_total{path="cache_hit"}'] == 1 and m['likes_total{result="changed"}'] == 1
    assert m['queue_depth{queue="media"}'] == 0 and m["feed_cache_entries"] >= 1
    assert m['objects_stored_bytes{prefix="uploads"}'] == 0 and m['objects_stored_bytes{prefix="media"}'] > 0


def test_metrics_show_waiting_jobs_skipped_jobs_and_a_clock_behind():
    svc, clock = make_service()
    (ann,) = users(svc, "ann")
    pid = publish(svc, clock, ann, "p", process=False)
    clock.advance(4_000)
    m = parse_prometheus_text(svc.registry.expose())
    assert m['queue_oldest_job_age_seconds{queue="media"}'] == 4 and m["clock_backwards"] == 0
    svc.delete_post(ann, pid)
    svc.process_pending()
    clock.set_back(5_000)
    svc.request_upload(ann, 10)
    m = parse_prometheus_text(svc.registry.expose())
    assert m['queue_oldest_job_age_seconds{queue="media"}'] == 0 and m["clock_backwards"] == 1
    assert m['media_jobs_total{queue="media",result="skipped"}'] == 1


def test_capacity_plan_numbers_hang_together():
    p = plan()["numbers"]
    a = Assumptions()
    assert p["feed_reads_per_s"] == pytest.approx(a.daily_active_users * a.feed_pages_per_user_day / 86_400, abs=1)
    assert p["feed_reads_peak_per_s"] == pytest.approx(p["feed_reads_per_s"] * a.peak_factor, abs=2)
    ten = scaled(10)
    assert ten["feed_reads_peak_per_s"] == pytest.approx(10 * p["feed_reads_peak_per_s"], abs=10)
    assert ten["feed_cache_nodes"] >= 9 * p["feed_cache_nodes"]


def test_pct_is_nearest_rank():
    assert pct([], 0.99) == 0.0
    assert pct(list(range(1, 101)), 0.99) == 99
    assert pct([5.0], 0.5) == 5.0


def test_small_simulation_is_deterministic_and_sharding_removes_the_counter_hot_spot():
    wl = Workload(users=600, history_posts=150, duration_s=12, storm_at_s=3, storm_s=8, post_rate=3,
                  read_rate=40, celebrity_threshold=150)
    single = run_config("single", "hybrid", False, wl)
    assert single == run_config("single", "hybrid", False, wl)
    sharded = run_config("sharded", "hybrid", True, wl)
    assert sharded["storm_post_counter_rows"] == 16 and single["storm_post_counter_rows"] == 1
    assert sharded["like_ms"]["p95"] < single["like_ms"]["p95"]
    push = run_config("push", "push", True, wl)
    assert push["celebrity_post_writes"] > 0 and sharded["celebrity_post_writes"] == 0
    assert push["write_amplification"] > sharded["write_amplification"]

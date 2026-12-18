"""Unit tests: the virtual-clock simulation's invariants and the Prometheus registry.

Author: Animesh Kumar Dubey
"""

import pytest

from hotel.metrics import Registry, parse_prometheus_text
from hotel.simulation import SimConfig, rate_at, run, stadium_hotels
from hotel.sharding import ShardedInventory

pytestmark = pytest.mark.unit

SHORT = dict(duration_s=12.0, ramp=(2.0, 3.0, 9.0, 10.0), event_window=(2.0, 10.0), peak_rate=80.0)


def test_rate_ramps_from_base_to_peak_and_back():
    cfg = SimConfig("x")
    assert rate_at(cfg, 0) == cfg.base_rate and rate_at(cfg, 30) == cfg.peak_rate
    assert cfg.base_rate < rate_at(cfg, 12.5) < cfg.peak_rate and rate_at(cfg, 55) == cfg.base_rate


def test_stadium_hotels_share_one_shard():
    inv = ShardedInventory(4)
    assert len({inv.shard_index(h) for h in stadium_hotels()}) == 1


def test_a_short_run_keeps_every_invariant_and_is_deterministic():
    a = run(SimConfig("a", **SHORT))
    assert (a["over_allowance"], a["drift"], a["double_bookings"], a["double_charges"]) == (0, 0, 0, 0)
    assert a["counts"]["confirmed"] > 0 and a == run(SimConfig("a", **SHORT))


def test_every_configuration_sees_the_same_requests():
    db = run(SimConfig("db", search="db", **SHORT))
    cache = run(SimConfig("cache", search="cache", **SHORT))
    assert db["requests"] == cache["requests"]
    assert cache["search_p99_ms"] < db["search_p99_ms"]


def test_registry_exposes_counters_gauges_and_histograms():
    r = Registry()
    c = r.counter("x_total", "x", ["kind"])
    c.inc(kind="a")
    c.inc(2, kind="a")
    r.gauge("g", "g", fn=lambda: 7)
    h = r.histogram("h_seconds", "h")
    for v in (0.001, 0.002, 0.1):
        h.observe(v)
    m = parse_prometheus_text(r.expose())
    assert m['x_total{kind="a"}'] == 3 and m["g"] == 7 and m["h_seconds_count"] == 3
    with pytest.raises(ValueError):
        c.inc(-1, kind="a")
    with pytest.raises(ValueError):
        r.counter("x_total", "again")

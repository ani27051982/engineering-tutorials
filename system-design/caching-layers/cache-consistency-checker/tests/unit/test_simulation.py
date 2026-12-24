"""Unit tests of the traffic, the ground truth and the printed tables, on small loads.

Author: Animesh Kumar Dubey
"""

import random

import pytest

from cachecheck import CheckerConfig, ConsistencyChecker, FakeClock, Fleet
from cachecheck.demo import nines_text
from cachecheck.simulation import Audit, Load, load_simulation, run_traffic, seconds, warm

pytestmark = pytest.mark.unit


def test_traffic_has_the_asked_rates_and_a_heartbeat_every_second():
    clock = FakeClock(0)
    fleet = Fleet(clock)
    seen = []
    load = Load(keys=50, writes_per_s=5, reads_per_s=10, row_deletes=0.5)
    fleet.set_reachable("r3", False)  # its readers go to the database, the traffic goes on
    run_traffic(fleet, clock, load, random.Random(1), 0, 20_000, seen.append)
    events = fleet.read_stream(0, 1_000)
    assert seen == [s * 1000 for s in range(1, 21)]
    assert sum(e.key is None for e in events) == 20 and sum(e.key is not None for e in events) == 100
    assert 30 < sum(e.key is not None and e.digest is None for e in events) < 70


def test_warm_fills_a_share_of_every_cache():
    fleet = Fleet(FakeClock(0))
    warm(fleet, Load(keys=1_000), random.Random(1), share=0.5)
    hits = [sum(fleet.get(r, f"item-{i:05d}", 0).state == "hit" for i in range(1_000)) for r in fleet.replicas()]
    assert all(430 < n < 570 for n in hits)


def test_the_audit_counts_what_a_checker_missed_and_what_it_made_up():
    clock = FakeClock(0)
    fleet = Fleet(clock, lost_one_in=1)
    checker = ConsistencyChecker(fleet, clock, CheckerConfig(sample_rate=0))  # follows no key at all
    audit = Audit(fleet, checker)
    fleet.plant("lost_delete", "r1")
    for key in ("x", "y"):
        fleet.load(key, 1, "old")
        fleet.read(key, "r1", fill_ms=0)
        fleet.write(key, "new")
    clock.set(30_000)
    fleet.write("y", "newer")  # y has a later write, which is too young to judge
    clock.set(60_000)
    checker.tick()
    audit.step(60_000)
    assert (audit.true_findings, audit.false_alarms, audit.missed) == (0, 0, 1)
    checker.findings[0, "r2"] = type("Made", (), {"replica": "r2", "key": "x"})()
    checker.findings[0, "r1"] = type("Real", (), {"replica": "r1", "key": "x"})()
    audit.step(60_000)
    assert (audit.true_findings, audit.false_alarms) == (1, 1)


def test_a_checker_that_samples_nothing_finds_nothing():
    result = load_simulation(Load(keys=200, writes_per_s=1, reads_per_s=2), rates=(1.0, 0.0))
    full, none = result["checkers"]
    assert full["bugs_found"] >= 1 and result["audit"]["false_alarms"] == 0
    assert none["bugs_found"] == 0 and none["found"]["lost_delete"]["reported_s"] is None
    assert none["ages"][0]["nines"] is None


def test_table_cells():
    assert seconds(None) is None and seconds(1_234) == 1.2
    assert nines_text({"nines": None, "bound": "unknown"}) == "unknown"
    assert nines_text({"nines": 3.77, "bound": "at least"}) == ">=3.77"
    assert nines_text({"nines": 2.0, "bound": "measured"}) == "2.00"

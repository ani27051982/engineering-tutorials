"""Integration: a small real HTTP load run (part (b) of ``make load-test``), correctness only.

Author: Animesh Kumar Dubey
"""

import pytest

from caching.loadtest import run_http_load

pytestmark = pytest.mark.integration


def test_concurrent_clients_all_succeed_and_counters_add_up():
    report = run_http_load(total=400, clients=4, products=200, seed=11)
    assert report["checks"] == {name: True for name in report["checks"]}
    assert report["statuses"] == {200: 400}
    assert sum(report["lookups"].values()) == 400
    assert 0 < report["hit_ratio"] < 1

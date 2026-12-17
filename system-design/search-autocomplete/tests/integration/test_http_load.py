"""Integration: a small real HTTP load run (what ``make load-test`` part 2 does) checks out.

Only correctness is asserted (statuses, counters, answers per version), never speed.

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete.loadtest import run_http_load

pytestmark = pytest.mark.integration


def test_concurrent_keystrokes_searches_and_a_rebuild_over_http_add_up():
    report = run_http_load(total=600, clients=4, seed=3)
    failed = [name for name, ok in report["checks"].items() if not ok]
    assert not failed, (failed, report)
    assert sum(report["kinds"].values()) == 600 and report["kinds"]["rebuild"] == 1
    assert report["versions_seen"] == [1, 2] and report["edge_hits"] > 0

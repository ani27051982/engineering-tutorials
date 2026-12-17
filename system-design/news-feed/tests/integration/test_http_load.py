"""Integration: a small real HTTP load run (what ``make load-test`` part 2 does) checks out.

Only correctness is asserted (statuses, counters, convergence), never speed.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed.loadtest import run_http_load

pytestmark = pytest.mark.integration


def test_concurrent_posts_and_reads_over_http_add_up_and_converge():
    report = run_http_load(total=600, clients=4, users=60, seed=3)
    failed = [name for name, ok in report["checks"].items() if not ok]
    assert not failed, (failed, report)
    assert report["kinds"]["post"] + report["kinds"]["feed"] == 600
    assert report["fanout_tasks"] > 0

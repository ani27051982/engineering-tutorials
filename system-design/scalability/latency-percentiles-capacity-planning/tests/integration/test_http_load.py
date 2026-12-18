"""Integration: a small real HTTP load run (what ``make load-test`` part 2 does) checks out.

Only correctness is asserted (statuses, counts, percentiles within the error
bound, counters), never speed.

Author: Animesh Kumar Dubey
"""

import pytest

from latency.loadtest import run_http_load

pytestmark = pytest.mark.integration


def test_real_http_run_is_correct():
    report = run_http_load(requests=400, clients=4, seed=3)
    failed = [name for name, ok in report["checks"].items() if not ok]
    assert not failed, (failed, report)

"""Integration: a small real HTTP load run (what ``make load-test`` part 3 does) checks out.

Only correctness is asserted (statuses, every message acked once, no loss), never speed.

Author: Animesh Kumar Dubey
"""

import pytest

from amqp_broker.loadtest import run_http_load

pytestmark = pytest.mark.integration


def test_concurrent_publishers_and_consumers_over_http_lose_and_duplicate_nothing():
    report = run_http_load(publishers=3, per_publisher=100, consumers_per_queue=2, seed=3)
    failed = [name for name, ok in report["checks"].items() if not ok]
    assert not failed, (failed, report)

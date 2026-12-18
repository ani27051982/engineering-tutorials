"""Integration: a small real HTTP burst (what ``make load-test`` part 2 does) checks out.

Only behaviour is asserted (all 200, scaled up and back down, nothing lost, /metrics agrees), never speed.

Author: Animesh Kumar Dubey
"""

import pytest

from autoscaler.loadtest import run_http_load
from tests.integration.conftest import fast_config

pytestmark = pytest.mark.integration


def test_a_real_burst_scales_the_fleet_up_and_back_down_without_losing_a_request():
    report = run_http_load(clients=16, requests=600, io_ms=30, hash_rounds=50, config=fast_config(),
                           settle_timeout_s=20)
    failed = [name for name, ok in report["checks"].items() if not ok]
    assert not failed, (failed, report)

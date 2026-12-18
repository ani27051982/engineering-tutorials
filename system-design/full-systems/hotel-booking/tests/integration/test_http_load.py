"""Integration: a small version of ``make load-test`` part (b), real threads and sockets.

Author: Animesh Kumar Dubey
"""

import pytest

from hotel.loadtest import run_http_load
from tests.integration.conftest import fast_config

pytestmark = pytest.mark.integration


def test_concurrent_bookings_with_duplicates_keep_every_invariant():
    report = run_http_load(clients=8, per_client=60, config=fast_config())
    failed = [name for name, ok in report["checks"].items() if not ok]
    assert failed == [], report
    assert report["duplicated_keys"] > 0 and report["replays_seen"] >= report["duplicated_keys"]

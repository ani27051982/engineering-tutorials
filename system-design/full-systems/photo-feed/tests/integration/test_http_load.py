"""Integration: a small run of the real HTTP load test (correctness only, never speed).

Author: Animesh Kumar Dubey
"""

import pytest

from photofeed.loadtest import run_http_load

pytestmark = pytest.mark.integration


def test_small_concurrent_run_keeps_every_check():
    report = run_http_load(clients=4, users_per_client=4, ops_per_client=40, seed=3)
    failed = [name for name, ok in report["checks"].items() if not ok]
    assert not failed, (failed, report["missing"], report["extra"], report["bad"])
    assert report["posts"] >= 16 and report["blocks"] == 6

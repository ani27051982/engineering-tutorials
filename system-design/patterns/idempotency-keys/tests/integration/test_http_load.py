"""Integration: a small real HTTP load run (what ``make load-test`` part 2 does) checks out.

Only correctness is asserted (statuses, counters, balances, byte-identical replays), never speed.

Author: Animesh Kumar Dubey
"""

import pytest

from idempotency.loadtest import run_http_load

pytestmark = pytest.mark.integration


def test_concurrent_duplicates_over_http_make_each_transfer_once():
    report = run_http_load(intents=400, clients=6, tenants=8, seed=3)
    failed = [name for name, ok in report["checks"].items() if not ok]
    assert not failed, (failed, report)
    assert report["payouts"] == 400 and report["seen"]["replays"] == report["duplicates"]

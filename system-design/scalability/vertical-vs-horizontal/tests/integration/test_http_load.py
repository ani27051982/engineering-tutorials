"""Integration: a small real HTTP load run (what ``make load-test`` part (b) does) checks out.

Only correctness is asserted (statuses, counters, stock), never speed.

Author: Animesh Kumar Dubey
"""

import pytest

from scaling.loadtest import run_http_load

pytestmark = pytest.mark.integration


@pytest.mark.parametrize("stripes", [1, 64])
def test_concurrent_orders_over_http_never_oversell(stripes):
    report = run_http_load(requests=800, clients=6, stripes=stripes, products=80, scarce=6, seed=3)
    failed = [name for name, ok in report["checks"].items() if not ok]
    assert not failed, (failed, report)
    assert report["placed"] + report["out_of_stock"] == report["orders"]

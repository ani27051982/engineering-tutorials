"""Integration: a small real-HTTP load run (port 0) must be correct; its speed is not asserted.

Author: Animesh Kumar Dubey
"""

import pytest

from notifications.loadtest import run_http_load

pytestmark = pytest.mark.integration


def test_concurrent_clients_with_retries_get_exactly_once_sends():
    report = run_http_load(total=400, clients=4, retry_every=5)
    assert report["checks"] and all(report["checks"].values()), report["checks"]
    assert report["statuses"] == {202: 320, 200: 80}
    assert report["unique"] == 320 and sum(report["routed"].values()) == 320

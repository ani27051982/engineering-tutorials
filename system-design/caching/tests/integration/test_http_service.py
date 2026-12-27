"""Integration: the product service over real HTTP on localhost.

Exercises TTL cache + single-flight + cache-aside writes + FakeDatabase
together, through ``http.server`` and ``urllib`` from the standard library.

Author: Animesh Kumar Dubey
"""

import json
import threading
import urllib.error
import urllib.request

import pytest

from caching import FakeClock, FakeDatabase, TTLCache
from caching.http_service import ProductCatalogService, make_server, serve_in_background

pytestmark = pytest.mark.integration


class Gate:
    """``on_read`` hook that holds chosen database reads until released."""

    def __init__(self):
        self.closed = False
        self.release = threading.Event()

    def __call__(self, key):
        if self.closed:
            self.release.wait(10)


@pytest.fixture
def running():
    clock = FakeClock()
    gate = Gate()
    db = FakeDatabase({"p1": "kettle", "p2": "toaster"}, on_read=gate)
    service = ProductCatalogService(db, TTLCache(ttl=60, clock=clock))
    server = make_server(service)
    serve_in_background(server)
    base = f"http://127.0.0.1:{server.server_address[1]}"
    yield base, service, db, clock, gate
    gate.release.set()
    server.shutdown()
    server.server_close()


def request(url, method="GET", body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, json.loads(resp.read())
    except urllib.error.HTTPError as err:
        return err.code, json.loads(err.read())


def wait_until(predicate, timeout=10.0):
    tick = threading.Event()
    for _ in range(int(timeout / 0.005)):
        if predicate():
            return
        tick.wait(0.005)
    raise AssertionError("condition not reached in time")


def test_get_hits_database_once_then_cache(running):
    base, _, db, _, _ = running
    for _ in range(3):
        assert request(f"{base}/products/p1") == (200, {"id": "p1", "value": "kettle"})
    assert db.reads == 1
    status, stats = request(f"{base}/stats")
    assert status == 200
    assert stats["cache"]["hits"] == 2 and stats["cache"]["misses"] == 1
    assert stats["db"] == {"reads": 1, "writes": 0}


def test_unknown_product_and_route_return_404(running):
    base, *_ = running
    assert request(f"{base}/products/nope")[0] == 404
    assert request(f"{base}/nowhere")[0] == 404


def test_put_invalidates_so_next_get_sees_new_value(running):
    base, _, db, _, _ = running
    request(f"{base}/products/p1")
    assert request(f"{base}/products/p1", "PUT", {"value": "steel kettle"})[0] == 200
    assert request(f"{base}/products/p1")[1]["value"] == "steel kettle"
    assert db.counters() == {"reads": 2, "writes": 1}
    assert request(f"{base}/products/p1", "PUT", {"wrong": 1})[0] == 400


class SlowAnswerDb(FakeDatabase):
    """The row is read at once, but its answer travels back only when ``go`` is set."""

    def __init__(self, rows):
        super().__init__(rows)
        self.slow, self.started, self.go = threading.Event(), threading.Event(), threading.Event()

    def read(self, key):
        row = super().read(key)
        if self.slow.is_set():
            self.started.set()
            self.go.wait(10)
        return row


def test_get_after_put_sees_the_new_value_although_an_older_read_is_still_running():
    db = SlowAnswerDb({"p1": "old"})
    service = ProductCatalogService(db, TTLCache(ttl=60, clock=FakeClock()))
    server = make_server(service)
    serve_in_background(server)
    url = f"http://127.0.0.1:{server.server_address[1]}/products/p1"
    try:
        db.slow.set()
        early = []
        reader = threading.Thread(target=lambda: early.append(request(url)))
        reader.start()
        assert db.started.wait(10)
        db.slow.clear()  # only the first read is slow
        assert request(url, "PUT", {"value": "new"})[0] == 200
        assert request(url)[1]["value"] == "new"  # it does not join the old read
        db.go.set()
        reader.join(10)
        assert early[0][1]["value"] == "old"  # that request began before the write
        assert request(url)[1]["value"] == "new"  # and its late answer was not cached
        assert db.counters() == {"reads": 2, "writes": 1}
    finally:
        db.go.set()
        server.shutdown()
        server.server_close()


def test_ttl_expiry_reloads_from_database(running):
    base, _, db, clock, _ = running
    request(f"{base}/products/p2")
    clock.advance(59)
    request(f"{base}/products/p2")
    assert db.reads == 1
    clock.advance(1)
    request(f"{base}/products/p2")
    assert db.reads == 2


def test_stampede_of_concurrent_http_requests_reaches_database_once(running):
    base, service, db, _, gate = running
    gate.closed = True  # the first database read now blocks until released
    n = 20
    results = []
    threads = [
        threading.Thread(target=lambda: results.append(request(f"{base}/products/p1")))
        for _ in range(n)
    ]
    for t in threads:
        t.start()
    # Every other request is parked behind the leader before the DB answers.
    wait_until(lambda: service.flight.pending_waiters("p1") == n - 1)
    gate.release.set()
    for t in threads:
        t.join(10)
    assert results == [(200, {"id": "p1", "value": "kettle"})] * n
    assert db.reads_by_key["p1"] == 1
    assert service.flight.executions == 1

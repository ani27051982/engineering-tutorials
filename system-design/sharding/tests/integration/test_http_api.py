"""Integration: the sharded store behind a real HTTP server on localhost,
including an online resharding while the server keeps answering.

Author: Animesh Kumar Dubey
"""

import json
import urllib.error
import urllib.parse
import urllib.request

import pytest

from sharding import ConsistentHashRing, Rebalancer, ShardedKeyValueStore
from sharding.http_api import make_server, serve_in_background

pytestmark = pytest.mark.integration


@pytest.fixture
def service():
    ring = ConsistentHashRing(["db-a", "db-b", "db-c"], vnodes=64)
    store = ShardedKeyValueStore(ring)
    server = make_server(store)
    serve_in_background(server)
    yield f"http://127.0.0.1:{server.server_address[1]}", store, ring
    server.shutdown()
    server.server_close()


def call(url, method="GET", body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, json.loads(resp.read())
    except urllib.error.HTTPError as err:
        return err.code, json.loads(err.read())


def kv(base, key):
    return f"{base}/kv/{urllib.parse.quote(key, safe='')}"


def test_put_get_delete_over_http(service):
    base, store, ring = service
    status, body = call(kv(base, "user:1"), "PUT", {"value": {"name": "Ada"}})
    assert status == 200 and body["shard"] == ring.shard_for("user:1")
    assert call(kv(base, "user:1")) == (200, {"key": "user:1", "value": {"name": "Ada"}, "shard": body["shard"]})
    assert call(kv(base, "user:1"), "DELETE") == (200, {"deleted": True})
    assert call(kv(base, "user:1"))[0] == 404
    assert call(kv(base, "user:1"), "PUT", {"nope": 1})[0] == 400
    assert call(f"{base}/elsewhere")[0] == 404


def test_keys_with_slashes_and_spaces_round_trip(service):
    base, *_ = service
    call(kv(base, "a/b c"), "PUT", {"value": 1})
    assert call(kv(base, "a/b c"))[1]["value"] == 1


def test_shards_endpoint_reports_distribution(service):
    base, *_ = service
    for i in range(90):
        call(kv(base, f"k{i}"), "PUT", {"value": i})
    status, body = call(f"{base}/shards")
    assert status == 200 and body["migrating"] is False
    assert sum(body["shards"].values()) == 90 and set(body["shards"]) == {"db-a", "db-b", "db-c"}
    assert min(body["shards"].values()) > 10  # every shard got a fair share


def test_online_resharding_keeps_every_key_readable_and_writable(service):
    base, store, ring = service
    for i in range(300):
        call(kv(base, f"k{i}"), "PUT", {"value": i})

    bigger = ring.copy()
    bigger.add_node("db-d")
    rebalancer = Rebalancer(store, bigger, batch_size=10)
    assert call(f"{base}/shards")[1]["migrating"] is True

    rebalancer.step()
    rebalancer.step()  # half-way: some keys moved, most not yet
    # Writes during the migration, including to keys that have not moved yet.
    for i in range(0, 300, 7):
        call(kv(base, f"k{i}"), "PUT", {"value": i * 100})
    for i in range(300):
        expected = i * 100 if i % 7 == 0 else i
        assert call(kv(base, f"k{i}"))[1]["value"] == expected

    rebalancer.finish()
    status, body = call(f"{base}/shards")
    assert body["migrating"] is False and body["shards"]["db-d"] > 0
    assert sum(body["shards"].values()) == 300
    for i in range(300):
        status, got = call(kv(base, f"k{i}"))
        assert status == 200 and got["shard"] == bigger.shard_for(f"k{i}")

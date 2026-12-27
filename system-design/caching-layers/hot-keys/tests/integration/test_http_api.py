"""Integration: the HTTP API over a real localhost socket.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

pytestmark = pytest.mark.integration


def test_get_item_reports_value_version_and_source(running):
    client, _, clock = running
    status, headers, body = client.call("GET", "/items/item-1")
    assert status == 200 and body["value"] == "item-1:v1" and body["source"] == "origin"
    assert headers["x-cache-source"] == "origin" and headers["x-item-version"] == "1"
    clock.advance(10)
    assert client.call("GET", "/items/item-1")[2]["source"] == "shard"


def test_put_then_get_sees_the_new_version(running):
    client, _, clock = running
    client.call("GET", "/items/item-1")
    status, _, body = client.call("PUT", "/items/item-1")
    assert status == 200 and body["version"] == 2 and body["copies_updated"] == 1
    clock.advance(10)
    assert client.call("GET", "/items/item-1")[2]["version"] == 2


def test_hot_key_shows_on_hot_and_is_served_near_and_split(running):
    client, service, clock = running
    for _ in range(600):  # 4,000 reads/s through the service (the socket adds nothing to the model)
        clock.advance(0.25)
        service.get_item("celebrity")
    status, _, hot = client.call("GET", "/hot")
    assert status == 200 and hot["threshold_per_s"] == 200
    entry = hot["hot"][0]
    assert entry["key"] == "celebrity" and entry["copies"] > 1 and entry["near_cached"] is True
    clock.advance(0.5)
    client.call("GET", "/items/celebrity")
    clock.advance(0.5)
    assert client.call("GET", "/items/celebrity")[1]["x-cache-source"] == "near_cache"


def test_rate_limit_answers_429_with_retry_after(running):
    client, _, _ = running
    statuses = [client.call("GET", "/items/k", {"X-Client-Id": "bot"})[0] for _ in range(5)]
    assert statuses == [200, 200, 200, 429, 429]
    status, headers, body = client.call("GET", "/items/k", {"X-Client-Id": "bot"})
    assert headers["retry-after"] == "1" and body["error"] == "rate_limited"
    assert client.call("GET", "/items/k", {"X-Client-Id": "fan"})[0] == 200


def test_overloaded_node_answers_503(make_running):
    client, service, clock = make_running(near_cache=False, splitting=False, coalescing=False)
    service.shards[service.owner("item-1")].load.busy_until = clock.now_ms() + 1_000
    status, headers, body = client.call("GET", "/items/item-1")
    assert status == 503 and headers["retry-after"] == "1" and body["error"] == "overloaded"


def test_likes_are_counted_and_aggregated(running):
    client, _, clock = running
    for _ in range(20):
        clock.advance(1)
        assert client.call("POST", "/like/post-9")[0] == 200
    clock.advance(500)
    status, _, body = client.call("GET", "/likes/post-9")
    assert status == 200 and body["likes"] == 20 and body["sub_counters"] == 16


def test_min_version_query_and_bad_requests(running):
    client, _, _ = running
    client.call("PUT", "/items/item-3")
    assert client.call("GET", "/items/item-3?min_version=2")[2]["version"] == 2
    assert client.call("GET", "/items/item-3?min_version=x")[0] == 400
    assert client.call("GET", "/items/bad%23key")[0] == 400  # '#' is reserved for copies
    assert client.call("GET", "/nope")[0] == 404
    assert client.call("GET", "/items/item-3?min_version=-1")[0] == 400
    status, _, body = client.call("GET", "/items/item-3?min_version=99")  # the origin has no version 99
    assert status == 409 and body == {"error": "version_unknown", "key": "item-3", "version": 2}
    assert client.call("GET", "/health")[2] == {"status": "ok"}


def test_wrong_method_answers_405_with_the_allowed_ones(running):
    client, _, _ = running
    for method, path, allow in (("DELETE", "/items/k", "GET, PUT"), ("POST", "/items/k", "GET, PUT"),
                                ("GET", "/like/k", "POST"), ("PATCH", "/likes/k", "GET"), ("POST", "/hot", "GET")):
        status, headers, body = client.call(method, path)
        assert (status, headers["allow"], body) == (405, allow, {"error": "method not allowed"})
        assert headers["x-request-id"]
    status, headers, body = client.call("HEAD", "/health")
    assert status == 405 and int(headers["content-length"]) > 0 and body == ""  # HEAD: the length, no body


def test_keys_and_client_ids_with_a_newline_or_a_space_are_refused(running):
    client, _, _ = running
    assert client.call("GET", "/items/abc%0A")[0] == 400
    status, _, body = client.call("GET", "/items/abc", {"X-Client-Id": "a b"})
    assert status == 400 and body["error"] == "invalid_client_id"


def test_likes_answers_503_when_the_first_aggregation_is_shed(make_running):
    client, service, clock = make_running()
    for shard in service.shards.values():
        shard.load.busy_until = clock.now_ms() + 100
    status, headers, body = client.call("GET", "/likes/post-9")
    assert status == 503 and headers["retry-after"] == "1" and body["error"] == "overloaded"


def test_concurrent_clients_on_one_hot_key_all_get_consistent_answers(make_running):
    client, service, _ = make_running()
    results = []
    lock = threading.Lock()

    def worker():
        for _ in range(40):
            status, _, body = client.call("GET", "/items/celebrity")
            with lock:
                results.append((status, body.get("value"), body.get("version")))
            client.call("POST", "/like/celebrity")

    threads = [threading.Thread(target=worker) for _ in range(6)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert len(results) == 240 and {r[0] for r in results} <= {200, 503}
    assert all(value == f"celebrity:v{version}" for status, value, version in results if status == 200)
    liked = service.stats["likes"]
    assert service.likes_exact("celebrity") == liked

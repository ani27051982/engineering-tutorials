"""Integration: the catalogue over real HTTP (reads, orders, read policies, the planner).

Author: Animesh Kumar Dubey
"""

import pytest

pytestmark = pytest.mark.integration


def test_put_then_read_from_primary_cache_and_replica(running):
    client, _, clock = running
    status, heads, body = client.put("p1", stock=5, price=1999, name="kettle")
    assert status == 200 and body["lsn"] == 1 and heads["x-lsn"] == "1"
    status, heads, body = client.call("GET", "/products/p1?consistency=primary")
    assert status == 200 and heads["x-read-source"] == "primary"
    assert body == {"id": "p1", "name": "kettle", "price_cents": 1999, "stock": 5}
    clock.advance(250)  # both replicas have applied the write
    status, heads, _ = client.call("GET", "/products/p1")
    assert status == 200 and heads["x-read-source"].startswith("replica-")
    status, heads, _ = client.call("GET", "/products/p1")
    assert heads["x-read-source"] == "cache"


def test_eventual_read_right_after_a_write_is_stale_and_the_lsn_token_fixes_it(running):
    client, _, clock = running
    client.put("p1", stock=5)
    clock.advance(250)
    _, _, placed = client.order(("p1", 2))
    token = placed["lsn"]
    clock.advance(10)  # neither replica has applied the order yet
    status, heads, body = client.call("GET", "/products/p1")
    assert body["stock"] == 5 and heads["x-read-source"].startswith("replica-")  # stale: the order is missing
    assert client.call("GET", "/products/p1")[1]["x-read-source"] == "cache"  # and now cached for a TTL
    clock.advance(50)  # replica 0 has the order, replica 1 (200 ms) does not yet
    for _ in range(4):
        status, heads, body = client.call("GET", "/products/p1?consistency=read_your_writes",
                                          headers={"X-Min-LSN": str(token)})
        assert status == 200 and body["stock"] == 3 and heads["x-lsn"] == str(token)
        assert heads["x-read-source"] in {"replica-0", "primary"}


def test_monotonic_reads_stay_on_one_replica(running):
    client, _, clock = running
    client.put("p1")
    clock.advance(250)
    sources = {client.call("GET", "/products/p1?consistency=monotonic", headers={"X-Session": "s-9"})[1]
               ["x-read-source"] for _ in range(6)}
    assert len(sources) == 1


def test_orders_are_all_or_nothing_over_http(running):
    client, _, _ = running
    client.put("a", stock=3)
    client.put("b", stock=1)
    status, _, body = client.order(("a", 1), ("b", 1))
    assert status == 201 and body["order_id"] == "ord-0000003" and body["lsn"] == 3
    assert body["items"] == [{"product_id": "a", "qty": 1}, {"product_id": "b", "qty": 1}]
    status, _, body = client.order(("a", 1), ("b", 1))
    assert status == 409 and body == {"error": "out_of_stock", "product_id": "b"}
    assert client.call("GET", "/products/a?consistency=primary")[2]["stock"] == 2
    status, _, body = client.order(("zzz", 1))
    assert status == 404 and body["error"] == "unknown_product"


@pytest.mark.parametrize("method,path,body,raw", [
    ("POST", "/orders", {"items": []}, None),
    ("POST", "/orders", {"items": [{"product_id": "a", "qty": 0}]}, None),
    ("POST", "/orders", {"items": [{"product_id": "a b", "qty": 1}]}, None),
    ("POST", "/orders", None, b"{not json"),
    ("PUT", "/products/a", {"price_cents": -1, "stock": 1}, None),
    ("PUT", "/products/a", {"price_cents": 1, "stock": True}, None),
    ("PUT", "/products/a", {"stock": 1}, None),
    ("PUT", "/products/new", {"price_cents": 1}, None),
    ("PUT", "/products/a", {"price_cents": 1, "stock": None}, None),
    ("PUT", "/products/a", {"price_cents": 1, "stock": 1, "name": None}, None),
    ("PUT", "/products/a", {"price_cents": 1, "stock": 1, "name": {"a": 1}}, None),
    ("PUT", "/products/a", {"price_cents": 1, "stock": 1, "name": "x" * 201}, None),
    ("PUT", "/products/a", None, b'{"price_cents": 1, "stock": 1, "name": "\\ud800"}'),
    ("PUT", "/products/a%0A", {"price_cents": 1, "stock": 1}, None),
    ("POST", "/orders", None, b"[]"),
    ("POST", "/orders", None, b"null"),
    ("POST", "/orders", None, b"5"),
    ("POST", "/orders", {"items": [5]}, None),
    pytest.param("POST", "/orders", None, b"[" * 60_000, id="nested too deeply"),
    ("GET", "/products/a?consistency=fastest", None, None),
    ("GET", "/plan?rps=abc", None, None),
])
def test_bad_requests_get_400(running, method, path, body, raw):
    client, _, _ = running
    status, _, payload = client.call(method, path, body, raw=raw)
    assert status == 400 and payload["error"] == "invalid_request"


def test_unknown_routes_methods_and_products(running):
    client, _, _ = running
    assert client.call("GET", "/nope")[0] == 404
    assert client.call("DELETE", "/orders")[0] == 405
    assert client.call("GET", "/orders")[0] == 405
    assert client.call("POST", "/health", {})[0] == 405
    assert client.call("OPTIONS", "/nope")[0] == 404
    assert client.call("GET", "/products/missing?consistency=primary")[0] == 404


def test_plan_endpoint_gives_the_decision_guide(running):
    client, _, _ = running
    status, _, small = client.call("GET", "/plan?rps=2000")
    assert status == 200 and small["vertical"]["possible"] and small["horizontal"]["possible"]
    status, _, big = client.call("GET", "/plan?rps=120000")
    assert big["choice"] == "horizontal" and big["vertical"]["possible"] is False
    status, _, huge = client.call("GET", "/plan?rps=2000000")
    assert status == 200 and huge["choice"] == "shard the database" and not huge["horizontal"]["possible"]


def test_a_price_edit_without_stock_keeps_the_orders(running):
    client, _, _ = running
    client.put("p1", stock=5, price=1999, name="kettle")
    client.order(("p1", 4))
    status, _, body = client.call("PUT", "/products/p1", {"price_cents": 1799})
    assert status == 200
    assert body["product"] == {"id": "p1", "name": "kettle", "price_cents": 1799, "stock": 1}
    assert client.order(("p1", 5))[0] == 409

"""Integration: the shop API over real HTTP, on every model.

Author: Animesh Kumar Dubey
"""

import pytest

from sqlnosql.models import MODELS

pytestmark = pytest.mark.integration

ORDER = {"user_id": "u0054", "items": [{"product_id": "p0058", "qty": 2}, {"product_id": "p0001", "qty": 1}]}


def test_health(running):
    client, _, _ = running
    assert client.call("GET", "/health")[2] == {"status": "ok", "models": list(MODELS)}


@pytest.mark.parametrize("path", ["/users/u0000/orders", "/users/u0054/orders?limit=3", "/products/p0000",
                                  "/products/p0058/also-bought?n=3", "/categories/toys/top-sellers?n=7",
                                  "/reports/revenue"])
def test_every_model_gives_the_same_answer_over_http(running, path):
    client, _, _ = running
    sep = "&" if "?" in path else "?"
    answers = []
    for m in MODELS:
        status, headers, body = client.call("GET", f"{path}{sep}model={m}")
        assert status == 200 and body["model"] == m and headers["x-model"] == m
        assert int(headers["x-round-trips"]) == body["cost"]["round_trips"] >= 1
        assert int(headers["x-items-read"]) == body["cost"]["reads"]
        answers.append(body["result"])
    assert all(a == answers[0] for a in answers)
    status, _, both = client.call("GET", f"{path}{sep}model=all")
    assert status == 200 and both["same_answer"] and both["result"] == answers[0]
    assert set(both["costs"]) == set(MODELS)


def test_default_model_is_sql(running):
    client, _, _ = running
    assert client.call("GET", "/products/p0001")[2]["model"] == "sql"


@pytest.mark.parametrize("model", MODELS)
def test_order_lifecycle(running, model):
    client, service, _ = running
    stock = service.stores[model].stock("p0058")
    status, _, body = client.call("POST", f"/orders?model={model}", ORDER, {"Idempotency-Key": "abc-1"})
    assert status == 201 and body["result"]["order_id"] == "w000001" and not body["result"]["duplicate"]
    assert body["result"]["total_cents"] > 0 and body["cost"]["writes"] > 0
    status, _, again = client.call("POST", f"/orders?model={model}", ORDER, {"Idempotency-Key": "abc-1"})
    assert status == 200 and again["result"] == {**body["result"], "duplicate": True}
    newest = client.call("GET", f"/users/u0054/orders?model={model}")[2]["result"][0]
    assert newest["order_id"] == "w000001" and newest["day"] == 90
    assert service.stores[model].stock("p0058") == stock - 2
    other = "sql" if model != "sql" else "wide"
    assert client.call("GET", f"/users/u0054/orders?model={other}")[2]["result"][0]["order_id"] != "w000001"


@pytest.mark.parametrize("model", MODELS)
def test_order_errors(running, model):
    client, _, _ = running
    path = f"/orders?model={model}"
    status, _, body = client.call("POST", path, {"user_id": "u0054", "items": [{"product_id": "p0039", "qty": 21}]})
    assert status == 409 and body["error"] == "out_of_stock"
    assert client.call("POST", path, {"user_id": "u9999", "items": [{"product_id": "p0001", "qty": 1}]})[0] == 404
    assert client.call("POST", path, {"user_id": "u0001", "items": [{"product_id": "p9999", "qty": 1}]})[0] == 404
    for bad in ({"user_id": "u0001", "items": []}, {"user_id": "u0001", "items": [{"product_id": "p0001", "qty": 0}]},
                {"user_id": "u0001", "items": [{"product_id": "p0001", "qty": "2"}]}, {"items": []}, [1, 2]):
        assert client.call("POST", path, bad)[0] == 400, bad
    assert client.call("POST", path, b"{not json")[0] == 400
    assert client.call("POST", path, ORDER, {"Idempotency-Key": "has space"})[0] == 400


@pytest.mark.parametrize("model", MODELS)
def test_review(running, model):
    client, _, _ = running
    status, _, body = client.call("POST", f"/reviews?model={model}",
                                  {"user_id": "u0054", "product_id": "p0058", "rating": 5})
    assert status == 201 and body["result"]["review_id"] == "rw000001"
    page = client.call("GET", f"/products/p0058?model={model}")[2]["result"]
    assert page["reviews"][0]["review_id"] == "rw000001" and page["review_count"] == body["result"]["review_count"]
    assert client.call("POST", f"/reviews?model={model}",
                       {"user_id": "u0054", "product_id": "p0058", "rating": 6})[0] == 400


def test_bad_requests(running):
    client, _, _ = running
    assert client.call("GET", "/products/p0001?model=columnar")[0] == 400
    assert client.call("POST", "/orders?model=all", ORDER)[0] == 400  # writes go to one model
    assert client.call("GET", "/categories/shoes/top-sellers")[0] == 400
    assert client.call("GET", "/users/u0001/orders?limit=0")[0] == 400
    assert client.call("GET", "/users/u0001/orders?limit=x")[0] == 400
    assert client.call("GET", "/users/U..1/orders")[0] == 400
    assert client.call("GET", "/products/p9999")[0] == 404
    assert client.call("GET", "/nothing")[0] == 404
    assert client.call("GET", "/users")[0] == 404 and client.call("GET", "/products/p0001/foo")[0] == 404


@pytest.mark.parametrize("method,path,allow", [
    ("PUT", "/orders", "POST"), ("GET", "/orders", "POST"), ("DELETE", "/reviews", "POST"),
    ("PATCH", "/products/p0001", "GET"), ("HEAD", "/users/u0001/orders", "GET"), ("OPTIONS", "/reports/revenue", "GET"),
    ("POST", "/health", "GET"), ("PUT", "/metrics", "GET")])
def test_a_wrong_method_is_405_with_the_allowed_one(running, method, path, allow):
    client, _, _ = running
    status, headers, _ = client.call(method, path)
    assert status == 405 and headers["allow"] == allow and headers["x-request-id"]


@pytest.mark.parametrize("model", MODELS)
def test_idempotency_key_with_another_body_or_user(running, model):
    client, _, _ = running
    path, key = f"/orders?model={model}", {"Idempotency-Key": "k9"}
    first = client.call("POST", path, ORDER, key)[2]["result"]
    status, _, body = client.call("POST", path, {**ORDER, "items": [{"product_id": "p0002", "qty": 9}]}, key)
    assert status == 422 and body["error"] == "idempotency_key_reused"
    status, _, body = client.call("POST", path, {**ORDER, "user_id": "u0001"}, key)
    assert status == 201 and body["result"]["order_id"] != first["order_id"]


def test_ids_with_a_newline_are_refused(running):
    client, _, _ = running
    assert client.call("GET", "/users/u0001%0A/orders")[0] == 400
    assert client.call("GET", "/products/p0001%0A")[0] == 400
    assert client.call("POST", "/orders", {**ORDER, "user_id": "u0054\n"})[0] == 400


def test_wide_top_sellers_catch_up_after_the_gsi_lag(running):
    client, _, clock = running
    order = {"user_id": "u0054", "items": [{"product_id": "p0008", "qty": 50}]}
    assert client.call("POST", "/orders?model=sql", order)[0] == 201
    assert client.call("POST", "/orders?model=wide", order)[0] == 201
    cat = client.call("GET", "/products/p0008")[2]["result"]["category"]
    sql = client.call("GET", f"/categories/{cat}/top-sellers?model=sql")[2]["result"]
    assert client.call("GET", f"/categories/{cat}/top-sellers?model=wide")[2]["result"] != sql
    clock.advance(100)
    assert client.call("GET", f"/categories/{cat}/top-sellers?model=wide")[2]["result"] == sql

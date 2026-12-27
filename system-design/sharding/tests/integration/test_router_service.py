"""Integration: the router service over real HTTP on localhost (port 0):
key operations, the shard map, scatter-gather and global-index queries, an
online split while serving, failure injection and GET /metrics.

Author: Animesh Kumar Dubey
"""

import json
import urllib.error
import urllib.parse
import urllib.request

import pytest

from sharding.service import RouterService, drain_until, make_server, serve_in_background

pytestmark = pytest.mark.integration


@pytest.fixture
def svc():
    service = RouterService()
    server = make_server(service)
    serve_in_background(server)
    yield f"http://127.0.0.1:{server.server_address[1]}", service
    server.shutdown()
    server.server_close()


def call(url, method="GET", body=None, headers=None, raw=False):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method,
                                 headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            payload = resp.read()
            return resp.status, (payload.decode() if raw else json.loads(payload)), dict(resp.headers)
    except urllib.error.HTTPError as err:
        return err.code, json.loads(err.read()), dict(err.headers)


def kv(base, key):
    return f"{base}/kv/{urllib.parse.quote(key, safe='')}"


def test_put_get_delete_and_request_id_echo(svc):
    base, _ = svc
    status, body, headers = call(kv(base, "user:1"), "PUT", {"value": {"email": "a@x.io", "city": "Pune"}},
                                 headers={"X-Request-Id": "abc123"})
    assert status == 200 and body["version"] == 1 and headers["X-Request-Id"] == "abc123"
    status, body, _ = call(kv(base, "user:1"))
    assert body["value"]["city"] == "Pune" and body["map_version"] == 1
    assert call(kv(base, "user:1"), "DELETE")[1] == {"deleted": True}
    assert call(kv(base, "user:1"))[0] == 404
    assert call(kv(base, "user:1"), "PUT", {"nope": 1})[0] == 400
    assert call(f"{base}/elsewhere")[0] == 404


def test_idempotency_key_makes_a_retried_put_apply_once(svc):
    base, _ = svc
    first = call(kv(base, "order:9"), "PUT", {"value": 1}, headers={"Idempotency-Key": "pay-9"})[1]
    again = call(kv(base, "order:9"), "PUT", {"value": 1}, headers={"Idempotency-Key": "pay-9"})[1]
    assert first["version"] == again["version"] == 1


def test_split_while_serving_keeps_every_key_and_bumps_the_map(svc):
    base, service = svc
    for i in range(400):
        call(kv(base, f"k{i}"), "PUT", {"value": i})
    status, out, _ = call(f"{base}/admin/split?shard=s1&new=s4", "POST")
    assert status == 200 and out["job"]["phase"] == "done" and out["plan"]["splittable"]
    status, shard_map, _ = call(f"{base}/map")
    assert shard_map["version"] == 2 and "s4" in {r["shard"] for r in shard_map["ranges"]}
    for i in range(400):
        assert call(kv(base, f"k{i}"))[1]["value"] == i
    assert sum(service.cluster.distribution().values()) == 400
    assert call(f"{base}/admin/split?shard=nope", "POST")[0] == 400


def test_queries_local_partial_and_global_stale_then_fresh(svc):
    base, service = svc
    for i in range(60):
        call(kv(base, f"user:{i}"), "PUT", {"value": {"email": f"u{i}@x.io", "city": "Pune" if i % 2 else "Goa"}})
    status, out, _ = call(f"{base}/query?field=city&value=Goa&index=local")
    assert status == 200 and len(out["rows"]) == 30 and out["partial"] is False
    # Global index: nothing is applied until the indexer drains the outboxes.
    out = call(f"{base}/query?field=email&value=u4@x.io&index=global")[1]
    assert out["rows"] == [] and out["index_lag_events"] == 60
    assert call(f"{base}/admin/index/drain", "POST")[1] == {"applied": 60}
    out = call(f"{base}/query?field=email&value=u4@x.io&index=global")[1]
    assert [r["key"] for r in out["rows"]] == ["user:4"]
    # A slow shard: the scatter-gather answers within its timeout, marked partial.
    call(f"{base}/admin/fault?shard=s2&slow_ms=500", "POST")
    out = call(f"{base}/query?field=city&value=Goa&index=local&timeout_ms=20")[1]
    assert out["partial"] is True and out["shards_timed_out"] == ["s2"] and len(out["rows"]) < 30
    assert call(f"{base}/query?value=x&index=bogus")[0] == 400


def test_down_shard_returns_503_with_request_id(svc):
    base, service = svc
    key = next(f"k{i}" for i in range(100) if service.cluster.shard_map.shard_for(f"k{i}") == "s3")
    call(f"{base}/admin/fault?shard=s3&down=true", "POST")
    status, body, headers = call(kv(base, key), headers={"X-Request-Id": "rid-503"})
    assert status == 503 and body == {"error": "unavailable", "request_id": "rid-503"}
    assert headers["Retry-After"] == "1"


def test_metrics_endpoint_is_prometheus_text(svc):
    base, _ = svc
    for i in range(20):
        call(kv(base, f"m{i}"), "PUT", {"value": i})
        call(kv(base, f"m{i}"))
    status, text, headers = call(f"{base}/metrics", raw=True)
    assert status == 200 and headers["Content-Type"].startswith("text/plain; version=0.0.4")
    assert "# TYPE sharding_requests_total counter" in text
    assert 'sharding_requests_total{op="put",outcome="ok"} 20' in text
    assert 'sharding_requests_total{op="get",outcome="ok"} 20' in text
    assert "# TYPE sharding_request_latency_seconds histogram" in text
    assert 'sharding_request_latency_seconds_bucket{le="+Inf"} 40' in text
    assert "sharding_map_version 1" in text
    keys = [line for line in text.splitlines() if line.startswith("sharding_shard_keys{")]
    assert len(keys) == 4 and sum(int(line.split()[-1]) for line in keys) == 20
    assert 'sharding_http_requests_total{route="kv_put",status="200"} 20' in text


def test_request_id_is_only_a_name_for_the_logs(svc):
    """Bug: X-Request-Id was also the op id. A proxy that puts one trace id on
    several requests lost every write but the first, and a DELETE got no answer."""
    base, _ = svc
    trace = {"X-Request-Id": "trace-7"}
    assert call(kv(base, "cart"), "PUT", {"value": 1}, headers=trace)[1]["version"] == 1
    assert call(kv(base, "cart"), "PUT", {"value": 2}, headers=trace)[1]["version"] == 2
    assert call(kv(base, "cart"), "DELETE", headers=trace)[1] == {"deleted": True}
    assert call(kv(base, "cart"))[0] == 404
    echoed = call(kv(base, "cart"), headers={"X-Request-Id": "two words"})[2]["X-Request-Id"]
    assert echoed != "two words" and len(echoed) == 16  # not printable as one token: replaced


def test_idempotency_key_belongs_to_one_key_and_one_body(svc):
    """Bug: the same key on another path of the same shard answered 200 with the
    other value and stored nothing; DELETE ignored the header."""
    base, _ = svc
    same = {"Idempotency-Key": "K1"}
    for name in ("a3", "a4"):  # both live on s1
        assert call(kv(base, name), "PUT", {"value": name}, headers=same)[1]["value"] == name
        assert call(kv(base, name))[1]["value"] == name
    status, body, _ = call(kv(base, "a3"), "PUT", {"value": "other"}, headers=same)
    assert status == 422 and body["error"] == "op_id_reused"
    first = call(kv(base, "a3"), "DELETE", headers={"Idempotency-Key": "D1"})[1]
    assert first == call(kv(base, "a3"), "DELETE", headers={"Idempotency-Key": "D1"})[1] == {"deleted": True}
    for version in (1, 2):  # an empty header is no key
        assert call(kv(base, "e"), "PUT", {"value": 1}, headers={"Idempotency-Key": ""})[1]["version"] == version
    assert call(kv(base, "e"), "PUT", {"value": 1}, headers={"Idempotency-Key": "k" * 256})[0] == 400


def test_split_that_cannot_help_is_refused(svc):
    """Bug: the endpoint ignored its own plan and moved a whole celebrity (or an empty shard) anyway."""
    base, service = svc
    status, out, _ = call(f"{base}/admin/split?shard=s0&new=s4", "POST")
    assert status == 409 and "no load" in out["error"]
    for i in range(30):
        service.router.put(f"{{acme}}:{i}", i)
    owner = service.router.owner("{acme}:0")
    status, out, _ = call(f"{base}/admin/split?shard={owner}&new=s4", "POST")
    assert status == 409 and out["plan"]["splittable"] is False and "salting" in out["error"]
    assert service.cluster.shard_map.version == 1 and "s4" not in service.cluster.nodes
    assert call(f"{base}/admin/split?shard=s0&new=s0", "POST")[0] == 400


def test_failed_split_is_rolled_back_and_answered(svc):
    """Bug: the client got no answer and the shard went on mirroring to the dead target."""
    base, service = svc
    for i in range(200):
        service.router.put(f"k{i}", i)
    service.cluster.add_node("s4").down = True
    status, out, _ = call(f"{base}/admin/split?shard=s1&new=s4", "POST")
    assert status == 503 and out == {"error": "s4 is down", "rolled_back": True}
    service.cluster.nodes["s4"].down = False
    text = call(f"{base}/metrics", raw=True)[1]
    assert 'sharding_reshard_phase{job="split-1",phase="rolled_back"} 1' in text and "sharding_map_version 1" in text
    assert service.cluster.nodes["s1"].mirrors == []
    assert call(f"{base}/admin/split?shard=s1&new=s4", "POST")[1]["job"]["phase"] == "done"


@pytest.mark.parametrize("method, path", [
    ("GET", "/query?value=x&timeout_ms=abc"), ("GET", "/query?value=x&timeout_ms=nan"),
    ("GET", "/query?value=x&timeout_ms=0"), ("GET", "/query?value=%ff"),
    ("POST", "/admin/fault?shard=s1&slow_ms=x"), ("POST", "/admin/fault?shard=s1&slow_ms=-1"),
    ("POST", "/admin/fault?shard=s1&down=maybe"), ("POST", "/admin/fault?shard=nope"),
    ("GET", "/query?value=x&index=global&field=city"),
])
def test_bad_parameters_are_a_400(svc, method, path):
    status, body, headers = call(svc[0] + path, method)
    assert status == 400 and body["error"] and headers["X-Request-Id"]


def test_global_query_fails_with_the_clients_request_id(svc):
    base, service = svc
    call(kv(base, "user:1"), "PUT", {"value": {"email": "a@x.io"}})
    service.indexer.drain()
    service.cluster.nodes[service.router.owner("user:1")].down = True
    status, body, _ = call(f"{base}/query?value=a@x.io&index=global", headers={"X-Request-Id": "mine"})
    assert status == 503 and body["request_id"] == "mine"


def test_metrics_can_answer_the_alerts_of_the_readme(svc):
    base, _ = svc
    call(kv(base, "a3"), "PUT", {"value": 1})
    text = call(f"{base}/metrics", raw=True)[1]
    assert 'sharding_shard_requests_total{shard="s1"} 1' in text  # requests per shard
    assert 'sharding_request_latency_seconds_bucket{le="0.02"} 1' in text  # the 20 ms objective


def test_drain_loop_survives_an_error(caplog):
    """Bug: one exception ended the thread, and the global index was never updated again."""
    class Stop:
        rounds = 0

        def wait(self, _seconds):
            self.rounds += 1
            return self.rounds > 3

    class Indexer:
        calls = 0

        def drain(self):
            self.calls += 1
            if self.calls == 1:
                raise RuntimeError("one bad round")

    indexer = Indexer()
    with caplog.at_level("INFO", logger="sharding"):
        drain_until(Stop(), indexer)
    assert indexer.calls == 3 and "one bad round" in caplog.records[0].getMessage()

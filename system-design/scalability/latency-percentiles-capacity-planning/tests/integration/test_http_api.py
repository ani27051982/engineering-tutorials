"""Integration: every route and status code over real HTTP.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

pytestmark = pytest.mark.integration


def _batch(**over):
    body = {"series": "checkout", "host": "web-1", "latencies_ms": [float(v) for v in range(1, 101)]}
    body.update(over)
    return body


def test_health(running):
    client, _, _ = running
    assert client.call("GET", "/health")[::2] == (200, {"status": "ok"})


def test_ingest_query_and_read_your_write(running):
    client, _, _ = running
    status, _, body = client.call("POST", "/samples", _batch(batch_id="b-1"))
    assert status == 200 and body["status"] == "ok" and body["accepted"] == 100
    status, _, q = client.call("GET", "/percentiles?series=checkout&q=50,99,99.9")
    assert status == 200 and q["count"] == 100
    assert set(q["percentiles_ms"]) == {"p50", "p99", "p99.9"}
    assert q["percentiles_ms"]["p99"] == pytest.approx(99.0, rel=1 / 128)
    assert q["max_ms"] == 100.0


@pytest.mark.parametrize("body,status,label", [
    (_batch(series="bad name"), 400, "invalid"),
    (_batch(latencies_ms=[-1.0]), 400, "invalid"),
    (_batch(latencies_ms=[1.0] * 10_001), 413, "too_large"),
    (_batch(timestamp_ms=1_000_000 + 60_000), 422, "future"),
])
def test_ingest_statuses(running, body, status, label):
    client, _, _ = running
    code, _, out = client.call("POST", "/samples", body)
    assert (code, out["status"]) == (status, label)


def test_duplicate_and_conflict(running):
    client, _, _ = running
    client.call("POST", "/samples", _batch(batch_id="b-1"))
    code, _, again = client.call("POST", "/samples", _batch(batch_id="b-1"))
    assert (code, again["status"]) == (200, "duplicate")
    code, _, other = client.call("POST", "/samples", _batch(batch_id="b-1", latencies_ms=[5.0]))
    assert (code, other["status"]) == (409, "conflict")
    assert client.call("GET", "/percentiles?series=checkout")[2]["count"] == 100


def test_limits_answer_429(make_running):
    client, _, _ = make_running(max_series=1, max_hosts_per_series=1)
    assert client.call("POST", "/samples", _batch())[0] == 200
    assert client.call("POST", "/samples", _batch(series="other"))[2]["status"] == "series_limit"
    code, _, out = client.call("POST", "/samples", _batch(host="web-2"))
    assert (code, out["status"]) == (429, "host_limit")


def test_bad_bodies_and_parameters(running):
    client, _, _ = running
    assert client.call("POST", "/samples", raw=b"{not json")[0] == 400
    assert client.call("POST", "/samples", raw=b"[1,2]")[0] == 400
    assert client.call("POST", "/samples", headers={"Content-Length": "2000000"}, raw=b"")[0] == 413
    client.call("POST", "/samples", _batch())
    assert client.call("GET", "/percentiles")[0] == 400
    assert client.call("GET", "/percentiles?series=checkout&q=50,abc")[0] == 400
    assert client.call("GET", "/percentiles?series=checkout&q=150")[0] == 400
    assert client.call("GET", "/percentiles?series=checkout&window_s=0")[0] == 400
    assert client.call("GET", "/percentiles?series=nope")[0] == 404
    assert client.call("GET", "/slo?series=nope")[0] == 404
    assert client.call("GET", "/queueing?arrival_per_s=x")[0] == 400
    assert client.call("POST", "/plan", {"unknown_field": 1})[0] == 400


def test_unknown_route_and_wrong_method(running):
    client, _, _ = running
    assert client.call("GET", "/nope")[0] == 404
    assert client.call("DELETE", "/samples")[0] == 405
    assert client.call("PUT", "/health")[0] == 405


def test_windows_hosts_and_the_average_warning(running):
    client, _, clock = running
    client.call("POST", "/samples", _batch(host="fast", latencies_ms=[10.0] * 990,
                                           timestamp_ms=clock.now_ms() - 300_000))
    client.call("POST", "/samples", _batch(host="slow", latencies_ms=[1000.0] * 10))
    q = client.call("GET", "/percentiles?series=checkout&q=99&per_host=1")[2]
    assert q["percentiles_ms"]["p99"] == pytest.approx(10.0, rel=1 / 128)
    assert q["average_of_host_percentiles_ms"]["p99"] == pytest.approx(505.0, rel=0.01)
    recent = client.call("GET", "/percentiles?series=checkout&q=99&window_s=60")[2]
    assert recent["count"] == 10 and recent["percentiles_ms"]["p99"] == pytest.approx(1000.0, rel=1 / 128)
    only = client.call("GET", "/percentiles?series=checkout&q=50&host=fast")[2]
    assert only["count"] == 990


def test_slo_series_shards_rebalance_plan_and_queueing(running):
    client, _, _ = running
    client.call("POST", "/samples", _batch())
    slo = client.call("GET", "/slo?series=checkout&threshold_ms=50&objective=0.9")[2]
    assert slo["total"] == 100 and 45 <= slo["good"] <= 50 and not slo["meets_objective"]
    assert [s["series"] for s in client.call("GET", "/series")[2]["series"]] == ["checkout"]
    assert len(client.call("GET", "/shards")[2]["shards"]) == 8
    code, _, reb = client.call("POST", "/rebalance?target=0.7")
    assert code == 200 and reb["applied"] == 0
    code, _, plan = client.call("POST", "/plan", {"current_peak_qps": 20000})
    assert code == 200 and plan["instances_total"] == 453
    code, _, q = client.call("GET", "/queueing?arrival_per_s=150&service_ms=20&servers=4")
    assert code == 200 and q["utilisation"] == 0.75


def test_concurrent_retries_of_one_batch_are_counted_once(running):
    client, _, _ = running
    codes = []

    def send():
        codes.append(client.call("POST", "/samples", _batch(batch_id="same"))[2]["status"])

    threads = [threading.Thread(target=send) for _ in range(12)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert sorted(codes) == ["duplicate"] * 11 + ["ok"]
    assert client.call("GET", "/percentiles?series=checkout")[2]["count"] == 100

"""Integration: every route of the HTTP API against a real server on a free port.

Author: Animesh Kumar Dubey
"""

import time

import pytest

pytestmark = pytest.mark.integration


def wait_for(fn, timeout=10.0):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = fn()
        if value:
            return value
        time.sleep(0.05)
    raise AssertionError("condition not met in time")


def test_health(running):
    client, _ = running
    assert client.call("GET", "/health")[::2] == (200, {"status": "ok"})


def test_work_is_served_and_echoes_the_request_id(running):
    client, _ = running
    status, headers, body = client.call("POST", "/work", {"io_ms": 5, "hash_rounds": 10},
                                        headers={"X-Request-ID": "abc-1"})
    assert status == 200 and headers["x-request-id"] == "abc-1"
    assert body["instance"] == "i-0001" and body["service_ms"] >= 5


def test_a_bad_request_id_is_replaced_by_a_generated_one(running):
    client, _ = running
    _, headers, _ = client.call("GET", "/health", headers={"X-Request-ID": "no spaces allowed"})
    assert headers["x-request-id"].startswith("req-")


@pytest.mark.parametrize("body,raw", [({"io_ms": -1}, None), ({"io_ms": "5"}, None), ({"hash_rounds": True}, None),
                                      (None, b"{not json"), (None, b"[1, 2]")])
def test_bad_bodies_are_400(running, body, raw):
    client, _ = running
    status, _, payload = client.call("POST", "/work", body, raw=raw)
    assert status == 400 and payload["error"] == "bad_request"


def test_unknown_routes_are_404_and_wrong_methods_405(running):
    client, _ = running
    assert client.call("GET", "/nope")[0] == 404
    assert client.call("GET", "/work")[0] == 405
    assert client.call("DELETE", "/state")[0] == 405


def test_state_shows_the_fleet_and_the_config(running):
    client, _ = running
    status, _, s = client.call("GET", "/state")
    assert status == 200 and s["desired"] == 1 and s["ready"] == 1 and s["settled"]
    assert s["config"]["metric"] == "backlog" and s["faults"]["metrics_outage"] is False


def test_put_config_is_a_compare_and_set_on_the_generation(running):
    client, _ = running
    gen = client.call("GET", "/config")[2]["generation"]
    status, _, cfg = client.call("PUT", "/config", {"generation": gen, "min": 2, "max": 5})
    assert status == 200 and cfg["min"] == 2 and cfg["generation"] == gen + 1
    status, _, err = client.call("PUT", "/config", {"generation": gen, "max": 3})
    assert status == 409 and err["config"]["max"] == 5
    assert client.call("PUT", "/config", {"generation": gen + 1, "min": 4, "max": 2})[0] == 400
    assert client.call("PUT", "/config", {"max": 2})[0] == 400
    wait_for(lambda: client.call("GET", "/state")[2]["ready"] == 2)  # raising min launches one


def test_a_burst_from_post_load_scales_up_and_then_back_down(running):
    client, _ = running
    status, _, load = client.call("POST", "/load", {"requests": 400, "concurrency": 16, "io_ms": 30})
    assert status == 202 and load["id"] == "load-0001"
    wait_for(lambda: client.call("GET", "/state")[2]["ready"] > 1)
    done = wait_for(lambda: [x for x in client.call("GET", "/state")[2]["loads"] if x["finished_at"]], 30)
    assert done[0]["ok"] == 400 and done[0]["rejected"] == {}
    s = wait_for(lambda: (lambda st: st if st["settled"] and st["desired"] == 1 else None)(
        client.call("GET", "/state")[2]), 20)
    assert s["scale_events"]["up"] >= 1 and s["scale_events"]["down"] >= 1 and s["killed_requests"] == 0
    actions = {d["action"] for d in client.call("GET", "/decisions?limit=500")[2]["decisions"]}
    assert {"scale_up", "scale_down"} <= actions


def test_decisions_limit_is_validated(running):
    client, _ = running
    assert client.call("GET", "/decisions?limit=0")[0] == 400
    assert client.call("GET", "/decisions?limit=x")[0] == 400
    wait_for(lambda: client.call("GET", "/decisions?limit=1")[2]["decisions"])


def test_a_metrics_outage_freezes_the_controller(running):
    client, _ = running
    status, _, f = client.call("POST", "/faults", {"metrics_outage": True})
    assert status == 200 and f["metrics_outage"] is True
    wait_for(lambda: any(d["action"] == "frozen" for d in client.call("GET", "/decisions")[2]["decisions"]))
    client.call("POST", "/load", {"requests": 200, "concurrency": 16, "io_ms": 30})
    time.sleep(1.0)
    assert client.call("GET", "/state")[2]["desired"] == 1  # frozen: no scale-up on missing data either
    assert client.call("POST", "/faults", {"metrics_outage": "yes"})[0] == 400


def test_a_bad_deploy_fails_readiness_and_opens_the_launch_breaker(running):
    client, service = running
    client.call("POST", "/faults", {"bad_deploy": True})
    client.call("PUT", "/config", {"generation": 0, "min": 4})
    s = wait_for(lambda: (lambda st: st if st["breaker_open"] else None)(client.call("GET", "/state")[2]))
    assert s["failed_launches"] >= 3 and s["ready"] == 1
    client.call("POST", "/faults", {"bad_deploy": False})  # rollback: a new version closes the breaker
    wait_for(lambda: client.call("GET", "/state")[2]["ready"] == 4)

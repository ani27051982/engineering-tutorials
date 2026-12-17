"""Integration: the transfer API over real HTTP on localhost.

Author: Animesh Kumar Dubey
"""

import json
import threading
import time

import pytest

from idempotency import Crash, ExternalRail, FakeClock, TransferService
from idempotency.http_api import make_server, serve_in_background
from tests.integration.conftest import Client

pytestmark = pytest.mark.integration

BODY = {"from_account": "acc-1", "to": "ext-1", "amount": 700, "currency": "USD", "reference": "r1"}


def test_transfer_then_replay_is_byte_identical_over_http(running):
    client, service, _ = running
    s1, h1, b1 = client.call("POST", "/transfers", BODY, key="k1")
    # The retry is serialised differently (other key order, spaces): still the same request.
    raw = b'{ "reference": "r1", "currency": "USD", "amount": 700, "to": "ext-1", "from_account": "acc-1" }'
    s2, h2, b2 = client.call("POST", "/transfers", key="k1", raw=raw)
    assert s1 == s2 == 201 and b1 == b2
    assert "idempotent-replayed" not in h1 and h2["idempotent-replayed"] == "true"
    assert len(service.rail.movements) == 1
    transfer_id = json.loads(b1)["id"]
    status, _, body = client.call("GET", f"/transfers/{transfer_id}")
    assert status == 200 and json.loads(body)["status"] == "succeeded"
    status, _, body = client.call("GET", "/accounts/acc-1")
    assert json.loads(body)["balance"] == 100_000 - 700


def test_reused_key_with_other_body_is_422(running):
    client, _, _ = running
    client.call("POST", "/transfers", BODY, key="k1")
    status, _, body = client.call("POST", "/transfers", {**BODY, "amount": 1}, key="k1")
    assert status == 422 and json.loads(body)["error"] == "idempotency_key_reused"


def test_missing_key_client_or_bad_json_is_refused_and_nothing_is_stored(running):
    client, service, _ = running
    assert client.call("POST", "/transfers", BODY)[0] == 400
    assert client.call("POST", "/transfers", BODY, client=None, key="k1")[0] == 401
    assert client.call("POST", "/transfers", key="k1", raw=b"{not json")[0] == 400
    assert client.call("POST", "/transfers", {**BODY, "amount": -5}, key="k1")[0] == 400
    assert service.cluster.count("keys") == 0
    assert client.call("POST", "/transfers", BODY, key="k1")[0] == 201


def test_other_clients_cannot_read_a_transfer(running):
    client, _, _ = running
    _, _, body = client.call("POST", "/transfers", BODY, key="k1")
    transfer_id = json.loads(body)["id"]
    assert client.call("GET", f"/transfers/{transfer_id}", client="globex")[0] == 404


def test_accounts_health_and_unknown_routes(running):
    client, _, _ = running
    status, _, body = client.call("PUT", "/accounts/acc-9", {"balance": 50, "currency": "EUR"})
    assert status == 200 and json.loads(body) == {"account": "acc-9", "balance": 50, "currency": "EUR"}
    assert client.call("PUT", "/accounts/acc-9", {"balance": -1})[0] == 400
    assert client.call("GET", "/accounts/none")[0] == 404
    assert client.call("GET", "/health", client=None)[:1] == (200,)
    assert client.call("GET", "/nope")[0] == 404
    assert client.call("PUT", "/transfers/x", BODY)[0] == 405


def test_concurrent_duplicate_gets_409_while_the_first_runs():
    rail = ExternalRail()
    rail.gate = threading.Event()
    service = TransferService(rail=rail, clock=FakeClock(0))
    service.put_account("acme", "acc-1", 10_000)
    server = make_server(service)
    serve_in_background(server)
    client = Client(server.server_address[1])
    try:
        out = {}
        t = threading.Thread(target=lambda: out.setdefault("first", client.call("POST", "/transfers", BODY, key="k")))
        t.start()
        while rail.calls == 0:
            time.sleep(0.001)
        status, headers, _ = client.call("POST", "/transfers", BODY, key="k")
        rail.gate.set()
        t.join()
        assert status == 409 and headers["retry-after"] == "1"
        assert out["first"][0] == 201
        status, headers, body = client.call("POST", "/transfers", BODY, key="k")
        assert headers["idempotent-replayed"] == "true" and body == out["first"][2]
    finally:
        server.shutdown()
        server.server_close()


def test_server_crash_mid_request_then_client_retry_pays_once():
    clock = FakeClock(0)
    fired = []

    def fault(point):
        if point == "before_rail_sent" and not fired:
            fired.append(point)
            raise Crash(point)

    service = TransferService(clock=clock, lease_ms=5_000, fault=fault)
    service.put_account("acme", "acc-1", 10_000)
    server = make_server(service)
    serve_in_background(server)
    client = Client(server.server_address[1])
    try:
        with pytest.raises(Exception):  # the connection is closed without an answer
            client.call("POST", "/transfers", BODY, key="k")
        assert client.call("POST", "/transfers", BODY, key="k")[0] == 409
        clock.advance(5_000)
        status, headers, _ = client.call("POST", "/transfers", BODY, key="k")
        assert status == 201 and "idempotent-replayed" not in headers
        assert len(service.rail.movements) == 1 and service.rail.deduped == 1
    finally:
        server.shutdown()
        server.server_close()


def test_rail_outage_is_503_and_the_retry_resumes(running):
    client, service, _ = running
    service.rail.fail_next(1)
    status, headers, _ = client.call("POST", "/transfers", BODY, key="k1")
    assert status == 503 and headers["retry-after"] == "1"
    assert client.call("POST", "/transfers", BODY, key="k1")[0] == 201
    assert service.cluster.count("transfers") == 1 and len(service.rail.movements) == 1

"""End-to-end tests over real HTTP: the HTTP driving adapter, the core, sqlite3 shards and the ACL.

Author: Animesh Kumar Dubey
"""

import threading

import pytest

from bank.clock import FakeClock
from tests.conftest import Interfering

pytestmark = pytest.mark.integration

T = {"from": "alice", "to": "bob", "amount": 2_500, "currency": "USD"}


def test_health_names_the_adapters_chosen_at_startup(api):
    status, body, _, _ = api.call("GET", "/health")
    assert status == 200
    assert body["adapters"] == {"repository": "sharded-sqlite", "payments": "legacy-acl", "notifier": "memory"}


def test_open_account_get_and_errors(api):
    assert api.call("GET", "/accounts/alice")[1]["balance"] == 10_000
    assert api.call("POST", "/accounts", {"id": "alice", "owner": "X", "currency": "USD"})[0] == 409
    assert api.call("GET", "/accounts/nobody")[:2] == (404, {"error": "account_not_found", "message": "nobody"})


def test_transfer_then_retry_is_a_byte_identical_replay(api):
    s1, b1, h1, raw1 = api.call("POST", "/transfers", T, key="k1")
    s2, _, h2, raw2 = api.call("POST", "/transfers", T, key="k1")
    assert (s1, s2) == (201, 201) and raw1 == raw2
    assert h1.get("idempotent-replayed") is None and h2["idempotent-replayed"] == "true"
    assert api.call("GET", "/accounts/alice")[1]["balance"] == 7_500
    entries = api.call("GET", "/accounts/bob/statement")[1]["entries"]
    assert entries[-1] == {"n": 2, "ref": b1["id"], "amount": 2_500, "balance_after": 3_000}


@pytest.mark.parametrize("body, key, status, error", [
    ({**T, "amount": 9_999}, "k1", 422, "idempotency_key_reused"),
    (T, None, 400, "invalid_command"),
    ({**T, "to": "carol"}, "k3", 400, "currency_mismatch"),
    ({**T, "amount": "lots"}, "k4", 400, "invalid_command"),
    ({**T, "to": "nobody"}, "k5", 404, "account_not_found"),
])
def test_transfer_errors_map_to_http_statuses(api, body, key, status, error):
    api.call("POST", "/transfers", T, key="k1")
    got = api.call("POST", "/transfers", body, key=key)
    assert (got[0], got[1]["error"]) == (status, error)


def test_insufficient_funds_is_402_and_stays_402_on_retry(api):
    assert api.call("POST", "/transfers", {**T, "from": "bob", "to": "alice"}, key="k2")[0] == 402
    api.call("POST", "/transfers", {**T, "amount": 9_000}, key="top-up")
    status, _, headers, _ = api.call("POST", "/transfers", {**T, "from": "bob", "to": "alice"}, key="k2")
    assert status == 402 and headers["idempotent-replayed"] == "true"


def test_malformed_json_and_unknown_routes(api):
    assert api.call("POST", "/transfers", raw_body=b"{not json", key="k")[0] == 400
    assert api.call("POST", "/transfers", raw_body=b"[1, 2]", key="k")[0] == 400
    assert api.call("GET", "/nope")[:2] == (404, {"error": "unknown_route", "message": "there is nothing at this path"})
    status, body, headers, _ = api.call("GET", "/transfers")
    assert (status, body["error"], headers["allow"]) == (405, "method_not_allowed", "POST")
    assert api.call("POST", "/admin%2Fshards")[0] == 404  # an encoded slash does not make a path


def test_payout_through_the_anti_corruption_layer(api, running):
    status, body, _, _ = api.call("POST", "/payouts", {"account": "alice", "beneficiary": "acme supplies",
                                                       "amount": 1_234, "currency": "USD"}, key="p1")
    assert status == 201 and body["status"] == "succeeded" and body["external_ref"].startswith("TXN")
    assert running.app.switch.payments[0][2:] == ("ACME-SUPPLIES", "12.34", "USD")
    running.app.switch.declined_beneficiaries.add("BLOCKED")
    status, body, _, _ = api.call("POST", "/payouts", {"account": "alice", "beneficiary": "blocked",
                                                       "amount": 1_000, "currency": "USD"}, key="p2")
    assert (status, body["status"]) == (402, "failed")
    assert api.call("GET", "/accounts/alice")[1]["balance"] == 10_000 - 1_234


def test_payout_while_the_switch_is_down_is_202_then_finished_by_resume(api, running):
    running.app.switch.down = True
    status, body, _, _ = api.call("POST", "/payouts", {"account": "alice", "beneficiary": "acme", "amount": 100,
                                                       "currency": "USD"}, key="p3")
    assert (status, body["status"], body["reason"]) == (202, "pending", "switch_down")
    running.app.switch.down = False
    assert api.call("POST", "/admin/payouts/resume")[1]["resumed"] == 0  # that call was only just made
    now_ms = running.app.service.clock.now_ms
    running.app.service.clock = running.app.payments.clock = FakeClock(now_ms() + 10_000)  # ten seconds later
    assert api.call("POST", "/admin/payouts/resume")[1]["completed"] == 1
    status, body, headers, _ = api.call("POST", "/payouts", {"account": "alice", "beneficiary": "acme",
                                                             "amount": 100, "currency": "USD"}, key="p3")
    assert (status, body["status"], headers["idempotent-replayed"]) == (201, "succeeded", "true")


def test_outbox_is_sent_by_the_admin_endpoint(api, running):
    api.call("POST", "/transfers", T, key="k1")
    assert running.app.notifier.delivered == []
    assert api.call("POST", "/admin/notifications")[1] == {"sent": 5, "left": 0, "error": None}
    assert "You received 2500 from alice" in running.app.notifier.delivered[-1].text


def test_request_id_is_echoed_or_generated(api):
    assert api.call("GET", "/health", headers={"X-Request-ID": "abc-123"})[2]["x-request-id"] == "abc-123"
    generated = api.call("GET", "/health", headers={"X-Request-ID": "bad id with spaces"})[2]["x-request-id"]
    assert generated.startswith("req-")


def test_too_much_contention_is_503_with_retry_after_and_a_retry_succeeds(api, running):
    service = running.app.service
    original = service._uow
    service._uow = Interfering(running.app.store, "alice", times=service.max_attempts)
    try:
        status, body, headers, _ = api.call("POST", "/transfers", T, key="hot")
        assert (status, body["error"], headers["retry-after"]) == (503, "too_much_contention", "1")
        # Bug: a command that lost every race, the worst case, was the one the retry metric did not show
        assert running.app.registry.get("bank_optimistic_retries_total").value() == service.max_attempts
    finally:
        service._uow = original
    assert api.call("POST", "/transfers", T, key="hot")[0] == 201  # nothing was stored for the 503


def test_rebalance_over_http_keeps_balances_and_keys(api):
    api.call("POST", "/transfers", T, key="k1")
    before = api.call("GET", "/admin/shards")[1]
    status, report, _, _ = api.call("POST", "/admin/shards")
    assert status == 200 and len(report["accounts_per_shard"]) == len(before["accounts_per_shard"]) + 1
    assert sum(report["accounts_per_shard"]) == 3
    assert api.call("GET", "/accounts/alice")[1]["balance"] == 7_500
    assert api.call("POST", "/transfers", T, key="k1")[2]["idempotent-replayed"] == "true"


def test_the_same_key_from_eight_connections_at_once_moves_money_once(running, api):
    results = []
    barrier = threading.Barrier(8)

    def send():
        c = running.client()
        barrier.wait()
        results.append(c.call("POST", "/transfers", {**T, "amount": 100}, key="race"))

    threads = [threading.Thread(target=send) for _ in range(8)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    assert sorted(r[0] for r in results) == [201] * 8
    assert len({r[3] for r in results}) == 1
    assert sum(r[2].get("idempotent-replayed") == "true" for r in results) == 7
    assert api.call("GET", "/accounts/alice")[1]["balance"] == 9_900

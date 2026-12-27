"""Integration: every route of the HTTP API against the live service on a real socket.

Author: Animesh Kumar Dubey
"""

import pytest

from hotel.live import LiveService
from tests.integration.conftest import booking, fast_config

pytestmark = pytest.mark.integration


def test_health_and_unknown_routes(running):
    client, _ = running
    status, _, body = client.call("GET", "/health")
    assert status == 200 and body["hotels"] == 40 and body["shards"] == 4
    assert client.call("GET", "/nope")[0] == 404
    assert client.call("POST", "/health")[0] == 405
    assert client.call("DELETE", "/reservations")[0] == 405


def test_bad_json_and_bad_queries_are_400(running):
    client, _ = running
    assert client.call("POST", "/reservations", raw=b"{not json", headers={"Idempotency-Key": "k"})[0] == 400
    assert client.call("GET", "/search?city=lisbon")[0] == 400
    assert client.call("GET", "/search?city=lisbon&check_in=2027-05-03&check_out=2027-05-01")[0] == 400
    assert client.call("GET", "/search?city=lisbon&check_in=2027-05-01&check_out=2027-05-02&rooms=0")[0] == 400
    assert client.call("POST", "/reservations", booking())[0] == 400  # no Idempotency-Key


def test_search_from_cache_and_from_the_shards_agree_at_rest(running):
    client, _ = running
    q = "/search?city=lisbon&check_in=2027-05-01&check_out=2027-05-03"
    _, _, cache = client.call("GET", q)
    _, _, db = client.call("GET", q + "&source=db")
    assert cache["source"] == "cache" and db["source"] == "db" and db["shards_asked"] == 4
    assert cache["count"] == db["count"] == 48


def test_reservation_replay_mismatch_and_my_bookings(running):
    client, _ = running
    status, h, first = client.call("POST", "/reservations", booking(), headers={"Idempotency-Key": "k1"})
    assert status == 201 and first["status"] == "confirmed" and "idempotent-replayed" not in h
    status, h, again = client.call("POST", "/reservations", booking(), headers={"Idempotency-Key": "k1"})
    assert status == 201 and h["idempotent-replayed"] == "true" and again == first
    assert client.call("POST", "/reservations", booking(rooms=2), headers={"Idempotency-Key": "k1"})[0] == 422
    _, _, mine = client.call("GET", "/guests/ana/reservations")
    assert [r["reservation_id"] for r in mine["reservations"]] == [first["reservation_id"]]
    assert client.call("GET", f"/reservations/{first['reservation_id']}")[2]["status"] == "confirmed"
    assert client.call("GET", "/reservations/lis-001.R9999999")[0] == 404
    assert client.call("GET", "/guests/ana/reservations?consistency=sometimes")[0] == 400


def test_declined_card_is_402_and_releases_the_rooms(running):
    client, live = running
    before = live.inventory.for_hotel("lis-001").night_row("lis-001", "std", "2027-05-01")["total_reserved"]
    status, _, body = client.call("POST", "/reservations", booking(card="tok_declined"),
                                  headers={"Idempotency-Key": "k"})
    assert status == 402 and body["error"] == "payment_declined"
    assert live.inventory.for_hotel("lis-001").night_row("lis-001", "std", "2027-05-01")["total_reserved"] == before


def test_hold_confirm_modify_cancel(running):
    client, _ = running
    status, _, hold = client.call("POST", "/holds", booking(), headers={"Idempotency-Key": "h"})
    assert status == 201 and hold["status"] == "held"
    rid = hold["reservation_id"]
    status, _, conf = client.call("POST", f"/reservations/{rid}/confirm",
                                  {"payment": {"mode": "pay_now", "card": "tok_visa"}})
    assert status == 200 and conf["status"] == "confirmed"
    status, _, mod = client.call("POST", f"/reservations/{rid}/modify",
                                 {"check_in": "2027-05-02", "check_out": "2027-05-04"})
    assert status == 200 and mod["previous"]["check_in"] == "2027-05-01"
    assert client.call("POST", f"/reservations/{rid}/modify", {"check_in": "2027-05-02"})[0] == 400
    status, _, can = client.call("POST", f"/reservations/{rid}/cancel", {})
    assert status == 200 and can["rule"] == "free" and can["status"] == "cancelled"
    assert client.call("GET", f"/reservations/{rid}/cancel")[0] == 405


def test_selling_out_a_hotel_is_409_with_the_night(running):
    client, live = running
    sellable = live.inventory.for_hotel("lis-001").hotel_availability("lis-001", "2027-05-01", "2027-05-02")
    std = next(r for r in sellable if r["room_type"] == "std")["sellable"]
    for i in range(std):
        assert client.call("POST", "/reservations", booking(f"g{i}", ci="2027-05-01", co="2027-05-02"),
                           headers={"Idempotency-Key": "k"})[0] == 201
    status, _, body = client.call("POST", "/reservations", booking("late", ci="2027-05-01", co="2027-05-02"),
                                  headers={"Idempotency-Key": "k"})
    assert status == 409 and body["night"] == "2027-05-01"
    _, _, audit = client.call("GET", "/admin/audit")
    assert audit["over_allowance"] == 0 and audit["drift"] == 0
    _, _, avail = client.call("GET", "/hotels/lis-001/availability?check_in=2027-05-01&check_out=2027-05-02")
    assert next(r for r in avail["nights"] if r["room_type"] == "std")["sellable"] == 0
    assert client.call("GET", "/hotels/zzz-999/availability?check_in=2027-05-01&check_out=2027-05-02")[0] == 404


def test_faults_payment_outage_is_503_and_a_retry_with_the_key_succeeds(running):
    client, _ = running
    assert client.call("POST", "/admin/faults", {"payment_down": True})[2]["payment_down"] is True
    status, h, _ = client.call("POST", "/reservations", booking(), headers={"Idempotency-Key": "k"})
    assert status == 503 and h["retry-after"] == "2"
    client.call("POST", "/admin/faults", {"payment_down": False})
    assert client.call("POST", "/reservations", booking(), headers={"Idempotency-Key": "k"})[0] == 201
    assert client.call("POST", "/admin/faults", {"payment_timeout_rate": 2})[0] == 400
    assert client.call("GET", "/admin/faults")[2] == {"event_lag_s": 0.05, "payment_down": False,
                                                       "payment_timeout_rate": 0.0}


def test_the_maintenance_loop_deletes_old_keys_and_a_late_retry_still_finds_its_booking():
    live = LiveService(fast_config(keep_keys_s=0.0))  # not started: the test runs the round itself
    first = live.service.reserve(booking(), "k")
    assert live.service.idem.count() == {"done": 1}
    assert "error" not in live.tick() and live.service.idem.count() == {}
    again = live.service.reserve(booking(), "k")
    assert (again.status, again.body["reservation_id"]) == (201, first.body["reservation_id"])
    assert live.service.audit()["active_reservations"] == 1

"""Unit: the operators' door, its roles and its log.

Author: Animesh Kumar Dubey
"""

import pytest

from metastable.admin import AdminDoor
from metastable.doors import Request
from metastable.guard import Guard
from metastable.keys import Keys, make_login
from metastable.levers import DirectFleet, Unreachable
from metastable.store import Notebook
from tests.helpers import ONE, Answers, open_page, small_shop

pytestmark = pytest.mark.unit

KEYS = Keys(b"l" * 32, b"a" * 32, b"h" * 32, b"c" * 32)


class Office:
    """An operators' door in front of a guard of a small shop."""

    def __init__(self, **more):
        self.shop = small_shop()
        self.book = Notebook()
        self.guard = Guard("guard-1", ONE, DirectFleet(self.shop), self.book, lambda: self.shop.loop.now)
        self.door = AdminDoor(self.guard, KEYS, **more)
        self.logins = {role: make_login(KEYS.admin, role, 0, role=role) for role in ("viewer", "operator", "cleaner")}

    def ask(self, method, path, role="operator", body=b""):
        answers = Answers()
        headers = {"authorization": f"Bearer {self.logins[role]}"} if role else {}
        self.door.handle(Request(method, path, headers, body), answers.append)
        return answers[0].status, answers[0].body

    def rounds(self, count):
        for _ in range(count):
            self.shop.loop.run_until(self.shop.loop.now + 1)
            self.guard.round()


def test_a_viewer_sees_the_state_and_changes_nothing():
    o = Office()
    status, body = o.ask("GET", "/admin/status", "viewer")
    assert status == 200 and body["state"] == "quiet" and body["hidden"] is None and body["in_charge"] is None
    o.rounds(3)
    _, body = o.ask("GET", "/admin/status", "viewer")
    assert body["in_charge"] == "guard-1" and body["term"] == 1 and body["hidden"] == 0.7 and body["load"] == 0.0
    status, body = o.ask("POST", "/admin/levers", "viewer", b'{"limit": 1}')
    assert status == 403 and body["error"] == "role" and o.shop.gateway.limit is None


def test_who_is_not_an_operator_of_ours_gets_nothing():
    o = Office()
    assert o.ask("GET", "/admin/status", None)[0] == 401
    assert o.ask("GET", "/admin/status", "cleaner")[0] == 403
    o.logins["operator"] = make_login(KEYS.login, "mia", 0, role="operator")  # signed with the customers' key
    assert o.ask("POST", "/admin/recover")[0] == 401
    seen = [(line["who"], line["what"], line["outcome"]) for line in o.door.turned_away]
    assert seen == [("nobody we know", "GET /admin/status", "login"), ("cleaner", "GET /admin/status", "role"),
                    ("nobody we know", "POST /admin/recover", "login")] and not o.door.audit


def test_every_change_is_written_down_the_refused_ones_too():
    o = Office()
    o.rounds(1)
    o.ask("POST", "/admin/levers", "viewer", b'{"limit": 1}')
    o.ask("POST", "/admin/levers", "operator", b'{"limit": 2.5, "retries": false}')
    o.ask("POST", "/admin/levers", "operator", b'{"limit": -1}')
    _, body = o.ask("GET", "/admin/audit", "viewer")
    assert [(line["who"], line["outcome"]) for line in body["turned_away"]] == [("viewer", "role")]
    assert [(line["who"], line["outcome"]) for line in body["audit"]] == [("operator", "allowed")] * 2
    assert body["audit"][0]["what"] == "POST /admin/levers" and "2.5" in body["audit"][0]["body"] and body["audit"][0]["at"] == 1.0
    assert o.shop.gateway.limit == 2.5 and not o.shop.service.retries_on


def test_the_log_of_the_orders_has_an_end():
    o = Office()
    for n in range(1_005):
        o.ask("POST", "/admin/guard/off")
    assert len(o.door.audit) == 1_000


@pytest.mark.parametrize("body", [b'{"limit": 0}', b'{"limit": "1"}', b'{"limit": true}', b'{"speed": 1}', b"[", b"", b"{}",
                                  b'{"limit": 1000001}', b'{"limit": NaN}', b'{"limit": 1e999}'])
def test_a_lever_has_a_sensible_position(body):
    o = Office()
    assert o.ask("POST", "/admin/levers", body=body)[0] == 400 and o.shop.gateway.limit is None and o.book.term == 0


def test_the_highest_limit_is_a_million():
    o = Office()
    assert o.ask("POST", "/admin/levers", body=b'{"limit": 1000000}') == (200, {"limit": 1_000_000, "ended_a_recovery": False})
    assert o.shop.gateway.limit == 1_000_000


def test_a_lever_that_is_not_named_can_be_out_of_reach():
    """The shop service is gone, and the limit at the gateway can be moved all the same."""
    o = Office()

    def gone(term, on):
        raise Unreachable("shop: no answer")

    o.guard.fleet.set_retries = gone
    assert o.ask("POST", "/admin/levers", body=b'{"limit": 3}')[0] == 200 and o.shop.gateway.limit == 3
    status, body = o.ask("POST", "/admin/levers", body=b'{"retries": false}')
    assert (status, body) == (503, {"error": "unreachable", "message": "shop: no answer"})


def test_the_status_shows_how_many_pages_people_want():
    o = Office()
    for n in range(6):
        open_page(o.shop, f"p-00{n}", f"c-{n}")
        o.rounds(1)
    assert o.ask("GET", "/admin/status", "viewer")[1]["load"] == 1.0


def test_the_button_does_nothing_before_the_guard_has_seen_the_shop():
    """It would not know how far to close the door. And it must not take the lease from anybody for that."""
    o = Office()
    status, body = o.ask("POST", "/admin/recover")
    assert (status, body["error"]) == (409, "not_ready") and o.book.term == 0 and o.book.recovery.step == "idle"


def test_the_button_gives_the_lease_back_when_a_service_is_gone():
    o = Office()
    o.rounds(2)

    def gone(term, levers):
        raise Unreachable("gateway: no answer")

    real, o.guard.fleet.apply = o.guard.fleet.apply, gone
    assert o.ask("POST", "/admin/recover")[0] == 503 and o.book.leader(o.shop.loop.now) is None
    o.guard.fleet.apply = real
    o.rounds(1)  # the step is written down, so the guard does it now, and the next one
    assert o.shop.gateway.limit is not None and o.book.recovery.step == "no_retries"


def test_while_the_notebook_is_down_the_button_says_that_nothing_has_begun():
    o = Office()
    o.rounds(2)
    o.book.up = False
    assert o.ask("POST", "/admin/recover") == (200, {"began": False, "goes_on_by_itself": False})
    assert o.shop.gateway.limit is None and o.book.recovery.step == "idle"


def test_the_button_begins_the_recovery_and_the_guard_goes_on():
    o = Office()
    o.rounds(2)
    assert o.ask("POST", "/admin/recover") == (200, {"began": True, "goes_on_by_itself": True})
    assert o.book.recovery.step == "cut" and o.book.term == 2
    assert o.ask("POST", "/admin/recover")[0] == 409
    o.rounds(1)
    assert o.book.recovery.step == "no_retries" and o.book.leader(o.shop.loop.now) == "guard-1"
    _, body = o.ask("GET", "/admin/log", "viewer")
    assert body["steps"][0]["reason"] == "asked for by operator"


def test_the_steps_can_be_done_by_hand():
    o = Office()
    assert o.ask("POST", "/admin/empty") == (200, {"thrown_away": 0})
    o.shop.prices.cache.asked.update({"p-001": 2, "p-002": 1})
    assert o.ask("POST", "/admin/warm") == (200, {"still_to_load": 1}) and o.book.term == 2
    for wrong in (b'{"lanes": 0}', b'{"lanes": 2}', b'{"popular": 0}'):  # this database runs one query at a time
        assert o.ask("POST", "/admin/warm", body=wrong)[0] == 400


def test_the_guard_can_be_switched_off_and_on():
    o = Office()
    assert o.ask("POST", "/admin/guard/off")[1] == {"guard": "off"} and not o.guard.on
    assert o.ask("POST", "/admin/guard/on")[1] == {"guard": "on"} and o.guard.on


def test_prices_and_the_lab_exist_only_where_they_were_given():
    o = Office()
    for path in ("/admin/products/p-001", "/admin/lab/shock", "/admin/other", "/"):
        assert o.ask("POST", path)[0] == 404
    assert o.ask("GET", "/admin/other")[0] == 404
    seen = []
    o = Office(lab={"shock": lambda **more: more}, set_price=lambda *what: seen.append(what))
    assert o.ask("POST", "/admin/lab/shock", body=b'{"seconds": 3}') == (200, {"seconds": 3})
    assert o.ask("POST", "/admin/lab/shock", body=b'{"per_second": 3}')[0] == 400  # a field of the other call
    o = Office(set_price=lambda *what: seen.append(what) or {"version": 2})
    o.book.lead("guard-1", 0, 5)
    assert o.ask("POST", "/admin/products/p-001", body=b'{"price_cents": 5}') == (200, {"version": 2}) and seen == [(1, "p-001", 5)]
    assert o.ask("POST", "/admin/products/p-001", body=b'{"price_cents": 10000000}')[0] == 200
    for wrong in (b"{}", b'{"price_cents": 0}', b'{"price_cents": 10000001}'):
        assert o.ask("POST", "/admin/products/p-001", body=wrong)[0] == 400
    assert len(seen) == 2
    o = Office(set_price=lambda *what: None)
    assert o.ask("POST", "/admin/products/p-999", body=b'{"price_cents": 5}') == (404, {"error": "no_such_product"})

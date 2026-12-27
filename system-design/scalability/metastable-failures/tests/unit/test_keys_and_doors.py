"""Unit: signatures, logins, and what each door answers.

Author: Animesh Kumar Dubey
"""

import json

import pytest

from metastable.doors import CustomerDoor, GatewayControl, PriceDoor, Problem, Request, ServiceDoor, ShopDoor, answer_problems, fields
from metastable.keys import Keys, Refused, check_call, make_login, read_login, sign_call
from metastable.levers import Unreachable
from tests.helpers import Answers, small_shop

pytestmark = pytest.mark.unit

KEYS = Keys(b"l" * 32, b"a" * 32, b"h" * 32, b"c" * 32)


def test_keys_come_from_the_environment_or_are_random():
    given = Keys.from_env({"LOGIN_KEY": "x" * 32})
    assert given.login == b"x" * 32 and len({given.admin, given.hop, given.control}) == 3
    assert Keys.from_env({}).login != Keys.from_env({}).login
    with pytest.raises(ValueError, match="HOP_KEY needs"):
        Keys.from_env({"HOP_KEY": "short"})
    with pytest.raises(ValueError, match="at least 32"):
        Keys.from_env({"ADMIN_KEY": "x" * 31})


def test_a_login_says_who_and_until_when():
    login = "Bearer " + make_login(KEYS.login, "mia", now=100, seconds=10, group="member")
    assert read_login(KEYS.login, login, 109.9)["group"] == "member"
    with pytest.raises(Refused, match="^login_expired$"):
        read_login(KEYS.login, login, 110)


@pytest.mark.parametrize("header", [None, "", "Bearer", "Bearer x", "Bearer !!.!!", "Bearer e30=.e30=", "Basic e30=.e30="])
def test_a_login_that_is_not_ours_is_refused(header):
    with pytest.raises(Refused, match="^login$"):
        read_login(KEYS.login, header, 0)


def test_a_login_for_one_door_does_not_open_another_or_under_another_name():
    login = make_login(KEYS.login, "mia", 0, group="member")
    with pytest.raises(Refused):
        read_login(KEYS.admin, f"Bearer {login}", 0)
    with pytest.raises(Refused):
        read_login(KEYS.login, f"Basic {login}", 0)
    other = make_login(KEYS.login, "noor", 0, group="member")
    with pytest.raises(Refused):
        read_login(KEYS.login, f"Bearer {login.split('.')[0]}.{other.split('.')[1]}", 0)


def test_a_call_is_signed_for_one_service_one_path_one_body_and_ten_seconds():
    good = dict(key=KEYS.hop, to="price", path="/prices", body=b"{}", now=50.0)
    signature = sign_call(**good)
    check_call(**good, header=signature)
    check_call(**{**good, "now": 59.9}, header=signature)
    for change in ({"key": KEYS.control}, {"to": "shop"}, {"path": "/other"}, {"body": b"{ }"}):
        with pytest.raises(Refused, match="unsigned"):
            check_call(**{**good, **change}, header=signature)
    for now in (39.0, 61.0):
        with pytest.raises(Refused, match="old_signature"):
            check_call(**{**good, "now": now}, header=signature)
    for header in (None, "", "50.000:", "x:y", signature.replace("50", "55", 1)):
        with pytest.raises(Refused, match="unsigned"):
            check_call(**good, header=header)


# ---------------------------------------------------------------------------------------------------------
@pytest.mark.parametrize("body, says", [(b"{", "not JSON"), (b"[]", "object"), (b'{"x": 1}', "unknown field"),
                                        (b'{"n": "1"}', "wrong type"), (b'{"n": true}', "wrong type"), (b"\xff", "not JSON")])
def test_a_body_that_is_not_understood_is_refused(body, says):
    with pytest.raises(Problem) as problem:
        fields(body, n=int, on=bool)
    assert problem.value.response.status == 400 and says in problem.value.response.body["message"]


def test_a_body_that_is_understood():
    assert fields(b"", n=int) == {} and fields(b'{"n": 2, "on": false}', n=int, on=bool) == {"n": 2, "on": False}


class Doors:
    """All doors of a small shop, and a way to knock."""

    def __init__(self, **changes):
        self.shop = shop = small_shop(**changes)
        self.customer = CustomerDoor(shop.gateway, KEYS, lambda: "metrics 1\n")
        self.inside = {"gateway": GatewayControl(shop.gateway, KEYS), "shop": ShopDoor(shop.service, KEYS),
                       "price": PriceDoor(shop.prices, KEYS)}
        self.orders = 0

    def knock(self, method, path, login=None, body=b"", seconds=5.0):
        answers = Answers()
        headers = {"authorization": "Bearer " + login} if login else {}
        self.customer.handle(Request(method, path, headers, body), answers.append)
        self.shop.loop.run_until(self.shop.loop.now + seconds)
        return answers[0]

    def order(self, to, path, key=KEYS.control, **order):
        if "term" in order:
            self.orders += 1
            order = {"number": self.orders, **order}
        body, answers = json.dumps(order).encode(), Answers()
        signature = sign_call(key, to, path, body, self.shop.loop.now)
        self.inside[to].handle(Request("POST", path, {"x-signature": signature}, body), answers.append)
        self.shop.loop.run_until(self.shop.loop.now + 5)
        return answers[0]


MIA = make_login(KEYS.login, "mia", 0, group="member")


def test_a_page_has_the_name_of_the_customer_and_their_price():
    page = Doors().knock("GET", "/products/p-001?x=1", MIA)
    assert page.status == 200 and page.headers["X-Request-Id"] == "r-000001"
    assert page.body == {"product": "p-001", "customer": "mia", "price_cents": 906, "stock": 21, "old_price": False}


def test_a_checkout_adds_up():
    d = Doors()
    page = d.knock("POST", "/products/p-001/checkout", MIA, b'{"quantity": 3}')
    assert page.body["quantity"] == 3 and page.body["total_cents"] == 3 * 906
    assert d.knock("POST", "/products/p-001/checkout", MIA).body["total_cents"] == 906
    for wrong in (b'{"quantity": 0}', b'{"quantity": 21}', b'{"price_cents": 1}'):
        assert d.knock("POST", "/products/p-001/checkout", MIA, wrong).status == 400


def test_whoever_has_no_login_learns_nothing_about_bodies_and_products():
    d = Doors()
    for path, body in (("/products/p-001/checkout", b'{"quantity": 0}'), ("/products/p-001/checkout", b"["), ("/products/nothing/checkout", b"")):
        assert d.knock("POST", path, None, body).body == {"error": "login"}
        assert d.knock("POST", path, MIA, body).status in (400, 404)


@pytest.mark.parametrize("method, path, status", [
    ("GET", "/health", 200), ("GET", "/metrics", 200), ("GET", "/", 404), ("DELETE", "/products/p-001", 404),
    ("GET", "/products/p-001/checkout", 404), ("GET", "/control/stats", 404)])
def test_paths_that_need_no_login(method, path, status):
    assert Doors().knock(method, path).status == status


@pytest.mark.parametrize("claims", [{"group": "staff"}, {}])
def test_a_good_login_for_a_group_that_the_shop_does_not_have_is_refused(claims):
    """The signature is right, but there is no discount for this group. It used to be found out when the page was ready."""
    d = Doors()
    for method, path in (("GET", "/products/p-001"), ("POST", "/products/p-001/checkout")):
        answer = d.knock(method, path, make_login(KEYS.login, "sam", 0, **claims))
        assert (answer.status, answer.body) == (401, {"error": "login"})
    assert d.shop.gateway.count["offered"] == 0


def test_without_a_login_nobody_gets_a_page_and_odd_names_are_no_products():
    d = Doors()
    assert d.knock("GET", "/products/p-001").status == 401
    assert d.knock("GET", "/products/..%2fetc", MIA).status == 404 and d.shop.gateway.count["offered"] == 0


def test_a_refusal_says_when_to_come_back():
    d = Doors(in_flight=0)
    page = d.knock("GET", "/products/p-001", MIA)
    assert (page.status, page.body, page.headers["Retry-After"]) == (503, {"error": "full"}, "2")
    page = Doors(attempts=1, query_cost=9.0).knock("GET", "/products/p-001", MIA)
    assert page.status == 503 and page.body == {"error": "database"}
    page = Doors(price_cost=9.0).knock("GET", "/products/p-001", MIA)
    assert page.status == 504 and "Retry-After" not in page.headers


def test_the_guard_reads_and_moves_levers_through_signed_calls():
    d = Doors()
    assert d.order("gateway", "/control/stats").body["offered"] == 0
    assert d.order("shop", "/control/stats").body["retries_on"] is True
    assert set(d.order("price", "/control/stats").body) == {"price", "database"}
    assert d.order("gateway", "/control/limit", term=3, limit=5.0).body == {"done": 5.0} and d.shop.gateway.limit == 5.0
    assert d.order("shop", "/control/retries", term=3, on=False).body == {"done": False} and not d.shop.service.retries_on
    assert d.order("shop", "/control/empty", term=3).body == {"done": 0}
    assert d.order("price", "/control/empty", term=3).body == {"done": 0}
    assert d.order("price", "/control/warm", term=3, popular=5, lanes=1).body == {"done": 0}
    assert d.order("price", "/control/price", term=3, product="p-001", price_cents=5).body["done"]["version"] == 2
    assert d.order("price", "/control/price", term=3, product="p-999", price_cents=5).body == {"done": None}


def test_a_service_that_is_out_of_reach_is_a_503():
    class Gone:
        @answer_problems
        def handle(self, request, respond):
            raise Unreachable("price: no answer")

    answers = Answers()
    Gone().handle(None, answers.append)
    assert (answers[0].status, answers[0].body) == (503, {"error": "unreachable", "message": "price: no answer"})


def test_an_order_from_a_guard_whose_term_is_over_is_refused():
    d = Doors()
    d.order("gateway", "/control/limit", term=3, limit=5.0)
    late = d.order("gateway", "/control/limit", term=2, limit=None)
    assert late.status == 409 and late.body["error"] == "stale_term" and d.shop.gateway.limit == 5.0


def test_each_order_of_a_term_is_taken_once_and_a_new_term_counts_from_the_beginning():
    d = Doors()
    assert d.order("shop", "/control/retries", term=3, number=7, on=False).status == 200
    for number in (7, 6):
        again = d.order("shop", "/control/retries", term=3, number=number, on=True)
        assert again.status == 409 and again.body["message"] == f"order {number} of term 3 has come after order 7"
    assert not d.shop.service.retries_on
    assert d.order("gateway", "/control/limit", term=3, number=1, limit=5.0).status == 200  # each service has its own count
    assert d.order("shop", "/control/retries", term=4, number=1, on=True).status == 200 and d.shop.service.retries_on


def test_unknown_orders_and_work_that_nobody_does():
    d = Doors()
    for to in ("gateway", "shop", "price"):
        assert d.order(to, "/control/other", term=1).status == 404
    assert d.order("gateway", "/pages", key=KEYS.hop).status == 404
    with pytest.raises(NotImplementedError):
        ServiceDoor("x", KEYS, lambda: 0.0)._stats()


def test_calls_between_services_need_the_other_key():
    d = Doors()
    call = {"id": "x", "product": "p-001", "left": None}
    assert d.order("price", "/prices", key=KEYS.hop, **call).body["row"]["price_cents"] == 1_007
    assert d.order("price", "/prices", key=KEYS.hop, **{**call, "product": "p-900"}).body["row"] is None
    assert d.order("price", "/prices", **call).status == 401
    assert d.order("shop", "/control/retries", key=KEYS.hop, term=9, on=False).status == 401 and d.shop.service.retries_on
    page = d.order("shop", "/pages", key=KEYS.hop, id="r", customer="mia", group="member", kind="browse", product="p-001", left=3.0)
    assert page.body["price_cents"] == 906 and page.body["customer"] == "mia"

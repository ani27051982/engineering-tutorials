"""Shared by the tests: a collector for answers, a price service that a test controls, and small shops.

Author: Animesh Kumar Dubey
"""

from metastable.loop import Loop
from metastable.price_service import Answer, PriceCall
from metastable.settings import USUAL
from metastable.shop import Shop

#: As good as nothing, for a part of the work that a test does not care about.
TINY = 1e-6
#: One price at a time and one query at a time, so that a test can count on its fingers.
ONE = USUAL.but(price_workers=1, price_cost=0.1, db_limit=1, query_cost=0.5, shop_cost=TINY, products=20)


class Answers(list):
    """Give ``answers.append`` as a reply. The statuses are what most tests ask for."""

    @property
    def statuses(self):
        return [answer.status for answer in self]


class Scripted:
    """A :class:`~metastable.shop_service.PriceClient` that answers when the test says so."""

    def __init__(self):
        self.calls = []  # (call, reply), oldest first
        self.hung_up = 0

    def send(self, call, reply):
        self.calls.append((call, reply))
        return self._hang_up

    def _hang_up(self):
        self.hung_up += 1

    def answer(self, number, status="ok", row=None, old=False):
        """Answer call ``number`` (0 is the first one)."""
        self.calls[number][1](Answer(status, row, old))


def small_shop(**changes):
    """A shop of one worker each, on a loop of its own."""
    return Shop(ONE.but(**changes), Loop())


def ask_price(prices, product="p-001", left=None, number="t.1"):
    """One call straight to a price service; the list fills when it answers."""
    answers = Answers()
    prices.handle(PriceCall(number, product, left), answers.append)
    return answers


def open_page(shop, product="p-001", customer="mia", kind="browse", group="standard"):
    """One page through the gateway of a :class:`~metastable.shop.Shop`."""
    pages = Answers()
    shop.gateway.open(customer, group, kind, product, pages.append)
    return pages

"""The second half of example 1: what the doors do with requests that should not get through.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
from typing import Any

from metastable.doors import CustomerDoor, PriceDoor, Request, Response, ShopDoor
from metastable.keys import Keys, make_login, sign_call
from metastable.settings import USUAL
from metastable.shop import Shop

#: Fixed keys, because a golden file cannot hold random ones. They open nothing but this example.
KEYS = Keys(b"example login key, not a secret.", b"example admin key, not a secret.", b"example hop key, not a secret ..",
            b"example control key, not a secret")


class _Front:
    """The doors of one shop, without a network."""

    def __init__(self) -> None:
        self.shop = Shop(USUAL)
        self.doors = {"gateway": CustomerDoor(self.shop.gateway, KEYS, lambda: ""),
                      "shop": ShopDoor(self.shop.service, KEYS), "price": PriceDoor(self.shop.prices, KEYS)}

    def ask(self, to: str, request: Request) -> Response:
        """Knock, and let time pass until there is an answer."""
        answers: list[Response] = []
        self.doors[to].handle(request, answers.append)
        self.shop.loop.run_until(self.shop.loop.now + 4)
        return answers[0]


def front_door() -> dict[str, Any]:
    """Good and bad requests at the gateway and at the doors between the services."""
    f = _Front()
    mia = "Bearer " + make_login(KEYS.login, "mia", 0.0, 60.0, group="member")
    noor = "Bearer " + make_login(KEYS.login, "noor", 0.0, group="standard")
    payload, _, signature = noor.partition(".")
    rows = []

    def row(who: str, what: str, response: Response, **more: Any) -> None:
        body = response.body
        rows.append({"who": who, "what": what, "status": response.status,
                     "answer": body.get("error") or {k: body[k] for k in ("customer", "price_cents") if k in body} or body, **more})

    def page(login: str | None, path: str = "/products/p-007", method: str = "GET", body: bytes = b"", **headers: str) -> Response:
        given = {"authorization": login} if login else {}
        return f.ask("gateway", Request(method, path, {**given, **headers}, body))

    row("mia, a member", "a page", page(mia))
    row("noor", "the same page, from the cache", page(noor))
    row("noor", "buys three", page(noor, "/products/p-007/checkout", "POST", b'{"quantity": 3}'))
    before = f.shop.service.count["attempts"]
    f.shop.prices.station.take_workers(1.0)  # nothing answers, so every allowed attempt is sent
    slow = page(noor, "/products/p-009", **{"x-attempt": "-20", "x-deadline": "3600", "x-retries": "99"})
    f.shop.prices.station.take_workers(0.0)
    f.shop.loop.run_until(f.shop.loop.now + 5)
    row("noor", "headers that ask for 99 retries and an hour, while nothing answers", slow,
        attempts=f.shop.service.count["attempts"] - before)
    row("nobody", "no login", page(None))
    row("somebody", "noor's login with the name changed", page(payload[:-3] + "abc." + signature))
    f.shop.loop.run_until(100.0)
    row("mia, a member", "a login that has ended", page(mia))
    row("noor", "a field that nobody knows", page(noor, "/products/p-007/checkout", "POST", b'{"price_cents": 1}'))
    row("noor", "a product that does not exist", page(noor, "/products/p-999"))
    made_up: list[Response] = []
    for n in range(60):
        f.doors["gateway"].handle(Request("GET", f"/products/p-{900 + n}", {"authorization": noor}), made_up.append)
        f.shop.loop.run_until(f.shop.loop.now + 0.1)
    row("noor", "60 more made-up products, one every 0.1 s", Response(429, {"error": "rate_limit"}),
        reached_the_database=sum(a.status == 404 for a in made_up), refused=sum(a.status == 429 for a in made_up))
    f.shop.loop.run_until(f.shop.loop.now + 60)
    many = [Request("GET", "/products/p-007", {"authorization": noor}) for _ in range(30)]
    answers: list[Response] = []
    for request in many:
        f.doors["gateway"].handle(request, answers.append)
    f.shop.loop.run_until(f.shop.loop.now + 4)
    refused = [a for a in answers if a.status == 429]
    row("noor", "30 pages in one moment", refused[0], served=sum(a.status == 200 for a in answers), refused=len(refused),
        retry_after=refused[0].headers["Retry-After"])

    call = json.dumps({"id": "x.1", "product": "p-007", "left": None}).encode()
    now = f.shop.loop.now
    signed = sign_call(KEYS.hop, "price", "/prices", call, now)
    row("inside the network", "a call to the price service, not signed", f.ask("price", Request("POST", "/prices", {}, call)))
    row("inside the network", "a signed call with another product", f.ask("price", Request(
        "POST", "/prices", {"x-signature": signed}, call.replace(b"p-007", b"p-001"))))
    row("inside the network", "a recorded call, sent again after a minute", f.ask("price", Request(
        "POST", "/prices", {"x-signature": sign_call(KEYS.hop, "price", "/prices", call, now - 60)}, call)))
    order = json.dumps({"term": 9, "number": 1, "on": False}).encode()
    row("inside the network", "an order of the guard, signed with the key for calls", f.ask("shop", Request(
        "POST", "/control/retries", {"x-signature": sign_call(KEYS.hop, "shop", "/control/retries", order, f.shop.loop.now)}, order)))
    return {"rows": rows}

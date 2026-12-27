"""What each service answers to a request, without any network in it.

A door gets a :class:`Request` and a function that takes the :class:`Response`, now or later. The HTTP
servers in :mod:`metastable.live` only carry bytes. So example 1 and the unit tests can knock without a port.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import re
from collections.abc import Callable
from dataclasses import asdict, dataclass, field
from typing import Any

from metastable.gateway import Gateway
from metastable.keys import Keys, Refused, check_call, read_login
from metastable.levers import Gate, StaleTerm, Unreachable, database_stats, gateway_stats, price_stats, shop_stats
from metastable.price_service import Answer, PriceCall, PriceService
from metastable.shop_service import DISCOUNT, Page, PageCall, ShopService

MAX_BODY = 4 * 1024
_PRODUCT = re.compile(r"p-\d{3,6}")


@dataclass
class Request:
    """One HTTP request. Header names are in lower case."""

    method: str
    path: str
    headers: dict[str, str] = field(default_factory=dict)
    body: bytes = b""


@dataclass
class Response:
    """One HTTP answer. A text body is sent as it is, anything else as JSON."""

    status: int
    body: Any
    headers: dict[str, str] = field(default_factory=dict)


Respond = Callable[[Response], None]


class Problem(Exception):
    """A request that is answered with an error and nothing else."""

    def __init__(self, status: int, error: str, message: str = "") -> None:
        """``error`` is a word for programs, ``message`` a sentence for people."""
        super().__init__(error)
        self.response = Response(status, {"error": error, **({"message": message} if message else {})})


def fields(body: bytes, **kinds: type | tuple[type, ...]) -> dict[str, Any]:
    """The JSON object in ``body``. Every field must be known and of its kind; none is required."""
    try:
        data = json.loads(body or b"{}")
    except ValueError:
        raise Problem(400, "bad_request", "the body is not JSON") from None
    if not isinstance(data, dict):
        raise Problem(400, "bad_request", "the body has to be a JSON object")
    for name, value in data.items():
        # A field that nobody reads is a misunderstanding. Saying so is kinder than ignoring it.
        if name not in kinds:
            raise Problem(400, "bad_request", f"unknown field {name[:40]!r}")
        if not isinstance(value, kinds[name]) or (isinstance(value, bool) and kinds[name] is not bool):
            raise Problem(400, "bad_request", f"{name} has the wrong type")
    return data


def answer_problems(handle: Callable[[Any, Request, Respond], None]) -> Callable[[Any, Request, Respond], None]:
    """Turn the exceptions of a door into answers."""
    def safely(door: Any, request: Request, respond: Respond) -> None:
        try:
            handle(door, request, respond)
        except Problem as problem:
            respond(problem.response)
        except Refused as refused:
            respond(Response(401, {"error": str(refused)}))
        except Unreachable as gone:
            respond(Response(503, {"error": "unreachable", "message": str(gone)}))
        except StaleTerm as stale:
            respond(Response(409, {"error": "stale_term", "message": str(stale)}))
    return safely


class CustomerDoor:
    """The public side of the gateway: ``GET /products/{id}`` and ``POST /products/{id}/checkout``."""

    def __init__(self, gateway: Gateway, keys: Keys, metrics: Callable[[], str]) -> None:
        """``metrics`` writes the Prometheus text."""
        self._gateway, self._keys, self._metrics = gateway, keys, metrics

    @answer_problems
    def handle(self, request: Request, respond: Respond) -> None:
        """Answer one request of a customer."""
        parts = [part for part in request.path.partition("?")[0].split("/") if part]
        match request.method, parts:
            case "GET", ["health"]:
                respond(Response(200, {"status": "ok"}))
            case "GET", ["metrics"]:
                respond(Response(200, self._metrics()))
            case "GET", ["products", product]:
                self._page(request, product, "browse", respond)
            case "POST", ["products", product, "checkout"]:
                self._page(request, product, "checkout", respond)
            case _:
                raise Problem(404, "no_such_page")

    def _page(self, request: Request, product: str, kind: str, respond: Respond) -> None:
        # The login comes first: whoever has none learns nothing about products or bodies. It says who this is. How
        # often to try and how long is never read from the request: headers such as X-Attempt or X-Deadline end here.
        login = read_login(self._keys.login, request.headers.get("authorization"), self._gateway.loop.now)
        if login.get("group") not in DISCOUNT:
            raise Refused("login")  # well signed, but for a group that this shop does not have: there is no price for it
        if not _PRODUCT.fullmatch(product):
            raise Problem(404, "no_such_product")
        name, quantity = login["name"], 1
        if kind == "checkout":
            quantity = fields(request.body, quantity=int).get("quantity", 1)
            if not 1 <= quantity <= 20:
                raise Problem(400, "bad_request", "quantity is from 1 to 20")

        def done(page: Page) -> None:
            respond(self._response(page, name, kind, quantity))

        self._gateway.open(name, login["group"], kind, product, done)

    def _response(self, page: Page, name: str, kind: str, quantity: int) -> Response:
        status = Gateway.STATUS[page.status]
        headers = {"X-Request-Id": page.id}
        if status != 200:
            if status in (429, 503):
                headers["Retry-After"] = str(self._gateway.retry_after(name, page.status))
            return Response(status, {"error": page.status}, headers)
        body = {"product": page.product, "customer": page.customer, "price_cents": page.price_cents,
                "stock": page.stock, "old_price": page.old}
        if kind == "checkout":
            body = {**body, "quantity": quantity, "total_cents": quantity * page.price_cents}
        return Response(200, body, headers)


class ServiceDoor:
    """The side of a service that only other services use: work, signed with the hop key, and orders, with the control key."""

    def __init__(self, name: str, keys: Keys, now: Callable[[], float]) -> None:
        """``name`` is what callers must have signed for."""
        self.name, self.keys, self.now = name, keys, now
        self.gate = Gate()

    def _work(self, request: Request, respond: Respond) -> None:
        """Do what customers wait for."""
        raise Problem(404, "no_such_page")

    def _order(self, path: str, order: dict[str, Any]) -> Any:
        """Do what the guard asks for."""
        raise Problem(404, "no_such_page")

    def _stats(self) -> dict[str, Any]:
        raise NotImplementedError

    @answer_problems
    def handle(self, request: Request, respond: Respond) -> None:
        """Answer one request of another service."""
        path, signature = request.path, request.headers.get("x-signature")
        if not path.startswith("/control/"):
            check_call(self.keys.hop, self.name, path, request.body, signature, self.now())
            self._work(request, respond)
            return
        check_call(self.keys.control, self.name, path, request.body, signature, self.now())
        if path == "/control/stats":
            respond(Response(200, self._stats()))
            return
        order = json.loads(request.body)
        self.gate.check(order.pop("term"), order.pop("number"))
        respond(Response(200, {"done": self._order(path.removeprefix("/control/"), order)}))


class GatewayControl(ServiceDoor):
    """The guard's way to the gateway. It is not on the port that customers use."""

    def __init__(self, gateway: Gateway, keys: Keys) -> None:
        """Orders for ``gateway``."""
        super().__init__("gateway", keys, lambda: gateway.loop.now)
        self._gateway = gateway

    def _stats(self) -> dict[str, Any]:
        return gateway_stats(self._gateway)

    def _order(self, path: str, order: dict[str, Any]) -> Any:
        if path != "limit":
            return super()._order(path, order)
        self._gateway.set_limit(order["limit"])
        return order["limit"]


class ShopDoor(ServiceDoor):
    """``POST /pages`` for the gateway, ``retries`` and ``empty`` for the guard."""

    def __init__(self, shop: ShopService, keys: Keys) -> None:
        """Requests for ``shop``."""
        super().__init__("shop", keys, lambda: shop.loop.now)
        self._shop = shop

    def _stats(self) -> dict[str, Any]:
        return shop_stats(self._shop)

    def _work(self, request: Request, respond: Respond) -> None:
        self._shop.handle(PageCall(**json.loads(request.body)), lambda page: respond(Response(200, asdict(page))))

    def _order(self, path: str, order: dict[str, Any]) -> Any:
        match path:
            case "retries":
                self._shop.retries_on = order["on"]
                return order["on"]
            case "empty":
                return self._shop.station.empty()
        return super()._order(path, order)


class PriceDoor(ServiceDoor):
    """``POST /prices`` for the shop; ``empty``, ``warm`` and ``price`` for the guard and the operators."""

    def __init__(self, prices: PriceService, keys: Keys) -> None:
        """Requests for ``prices``."""
        super().__init__("price", keys, lambda: prices.loop.now)
        self._prices = prices

    def _stats(self) -> dict[str, Any]:
        return {"price": price_stats(self._prices), "database": database_stats(self._prices)}

    def _work(self, request: Request, respond: Respond) -> None:
        self._prices.handle(PriceCall(**json.loads(request.body)),
                            lambda answer: respond(Response(200, _answer_json(answer))))

    def _order(self, path: str, order: dict[str, Any]) -> Any:
        match path:
            case "empty":
                return self._prices.station.empty() + self._prices.database.station.empty()
            case "warm":
                return self._prices.warm(order["popular"], order["lanes"])
            case "price":
                if order["product"] not in self._prices.database.rows:
                    return None
                return asdict(self._prices.set_price(order["product"], order["price_cents"]))
        return super()._order(path, order)


def _answer_json(answer: Answer) -> dict[str, Any]:
    return {"status": answer.status, "old": answer.old, "row": asdict(answer.row) if answer.row else None}

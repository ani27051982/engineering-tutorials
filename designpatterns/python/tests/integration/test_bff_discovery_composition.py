"""Integration: gateway -> mobile BFF -> service discovery + API composition -> pub/sub.

The mobile BFF answers ``GET /mobile/orders/<order_id>`` for the user named in
``X-User-Id``. It finds an instance of each downstream service through the
``DiscoveryClient`` (round robin), composes the order details with the
``OrderDetailsComposer`` and publishes an ``order.viewed`` event that an
analytics subscription (``order.*``) pulls and acknowledges. The last test
sends one composed request over real HTTP on 127.0.0.1.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import urllib.request
from collections import Counter
from dataclasses import dataclass, field

import pytest

from microservices.apicomposition import CompositionError, Order, OrderDetailsComposer, OrderLine, User
from microservices.apigateway import REQUEST_ID_HEADER, ApiGateway, GatewayServer, Request, Response, Router
from microservices.backendforfrontend import CatalogService, MobileBff, Product
from microservices.pubsub import PubSubBroker
from microservices.servicediscovery import DiscoveryClient, ServiceRegistry
from tests.helpers import FakeClock

pytestmark = pytest.mark.integration


@dataclass
class Network:
    """Stands in for the network: address -> service object, plus a call log per address."""

    hosts: dict[str, object] = field(default_factory=dict)
    calls: Counter[str] = field(default_factory=Counter)

    def call(self, address: str) -> object:
        self.calls[address] += 1
        return self.hosts[address]


class UserHost:
    def get_user(self, user_id: str) -> User:
        return User(user_id, {"u-1": "Ada"}[user_id])


class OrderHost:
    def get_order(self, order_id: str) -> Order:
        if order_id != "o-1":
            raise LookupError(order_id)
        return Order("o-1", "u-1", [OrderLine("book", 2, 1500), OrderLine("pen", 1, 250)])


class RecommendationHost:
    def recommend(self, user_id: str) -> list[str]:
        return ["lamp", "desk"]


class Discovered:
    """A downstream proxy: every call looks up a fresh instance through discovery."""

    def __init__(self, service: str, client: DiscoveryClient, network: Network) -> None:
        self._service, self._client, self._network = service, client, network

    def _host(self) -> object:
        return self._network.call(self._client.next_instance(self._service).address)

    def get_user(self, user_id: str) -> User:
        return self._host().get_user(user_id)  # type: ignore[attr-defined, no-any-return]

    def get_order(self, order_id: str) -> Order:
        return self._host().get_order(order_id)  # type: ignore[attr-defined, no-any-return]

    def recommend(self, user_id: str) -> list[str]:
        return self._host().recommend(user_id)  # type: ignore[attr-defined, no-any-return]


@dataclass
class System:
    clock: FakeClock
    registry: ServiceRegistry
    network: Network
    broker: PubSubBroker
    gateway: ApiGateway


def build_system() -> System:
    clock = FakeClock()
    registry = ServiceRegistry(ttl_ms=10_000, clock=clock)
    network = Network()
    for service, instance, address, host in [
        ("users", "users-a", "10.0.1.1:80", UserHost()),
        ("users", "users-b", "10.0.1.2:80", UserHost()),
        ("orders", "orders-a", "10.0.2.1:80", OrderHost()),
        ("recommendations", "recs-a", "10.0.3.1:80", RecommendationHost()),
    ]:
        registry.register(service, instance, address)
        network.hosts[address] = host
    client = DiscoveryClient(registry)
    composer = OrderDetailsComposer(
        Discovered("users", client, network),
        Discovered("orders", client, network),
        Discovered("recommendations", client, network),
    )
    broker = PubSubBroker(visibility_timeout_ms=5_000, clock=clock)
    broker.subscribe("analytics", "order.*")
    catalog = CatalogService([Product("p1", "Trail Shoe", "Light", 8999, "https://img/p1.jpg", "shoes", 3, 640)])
    mobile = MobileBff(catalog)

    def mobile_bff(request: Request) -> Response:
        parts = request.path.strip("/").split("/")  # ["mobile", "orders", "<id>"]
        if parts[1:2] == ["products"]:
            page = mobile.product_list(1)
            return Response(200, ",".join(f"{c.id}:{c.thumbnail_url}" for c in page.items))
        user_id = request.headers.get("X-User-Id", "")
        try:
            d = composer.get_order_details(user_id, parts[2])
        except CompositionError as error:
            return Response(502, f"cannot build order details: {error.part}")
        broker.publish("order.viewed", f"{d.order_id}:{user_id}")
        recs = "-" if d.recommendations is None else ",".join(d.recommendations)
        return Response(200, f"order={d.order_id} user={d.user_name} total_cents={d.total_cents} "
                             f"items={d.item_count} recommendations={recs} errors={','.join(d.errors)}")

    gateway = ApiGateway(Router([("/mobile", "mobile-bff")]))
    gateway.register_service("mobile-bff", mobile_bff)
    return System(clock, registry, network, broker, gateway)


def get(system: System, path: str) -> Response:
    return system.gateway.handle(Request("GET", path, {"X-User-Id": "u-1"}))


def test_composed_order_details_through_the_gateway() -> None:
    system = build_system()
    response = get(system, "/mobile/orders/o-1")
    assert response.status == 200
    assert response.body == "order=o-1 user=Ada total_cents=3250 items=3 recommendations=lamp,desk errors="
    assert response.headers[REQUEST_ID_HEADER] == "req-1"


def test_discovery_spreads_user_calls_over_both_instances() -> None:
    system = build_system()
    get(system, "/mobile/orders/o-1")
    get(system, "/mobile/orders/o-1")
    assert system.network.calls["10.0.1.1:80"] == 1
    assert system.network.calls["10.0.1.2:80"] == 1
    assert system.network.calls["10.0.2.1:80"] == 2


def test_order_viewed_event_reaches_analytics_once_acknowledged() -> None:
    system = build_system()
    get(system, "/mobile/orders/o-1")
    [message] = system.broker.poll("analytics", 10)
    assert (message.topic, message.payload) == ("order.viewed", "o-1:u-1")
    assert system.broker.ack("analytics", message.id)
    assert system.broker.pending_count("analytics") == 0


def test_expired_recommendations_instance_gives_a_partial_response() -> None:
    system = build_system()
    system.clock.advance(6_000)
    for service, instance in [("users", "users-a"), ("users", "users-b"), ("orders", "orders-a")]:
        system.registry.heartbeat(service, instance)
    system.clock.advance(4_000)  # recs-a missed its heartbeat and expired
    response = get(system, "/mobile/orders/o-1")
    assert response.status == 200
    assert response.body.endswith("recommendations=- errors=recommendations")


def test_missing_order_is_a_bad_gateway_and_publishes_nothing() -> None:
    system = build_system()
    response = get(system, "/mobile/orders/o-404")
    assert (response.status, response.body) == (502, "cannot build order details: order")
    assert system.broker.pending_count("analytics") == 0


def test_mobile_product_list_is_served_by_the_same_bff() -> None:
    system = build_system()
    assert get(system, "/mobile/products").body == "p1:https://img/p1.jpg?w=200"


def test_one_composed_request_over_real_http() -> None:
    system = build_system()
    # Empty ProxyHandler: a request to 127.0.0.1 must never go to an HTTP(S)_PROXY.
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with GatewayServer(system.gateway) as server:
        request = urllib.request.Request(f"{server.base_url}/mobile/orders/o-1", headers={"X-User-Id": "u-1"})
        with opener.open(request, timeout=5) as response:
            assert response.status == 200
            assert response.read().decode() == (
                "order=o-1 user=Ada total_cents=3250 items=3 recommendations=lamp,desk errors="
            )
            assert response.headers[REQUEST_ID_HEADER] == "req-1"
    assert system.broker.poll("analytics", 10)[0].payload == "o-1:u-1"

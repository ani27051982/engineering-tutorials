"""Reference implementations for the microservices communication design patterns.

Patterns covered (contract: ``designpatterns/contracts/microservices_communication.md``):

* ``servicediscovery``   - ServiceRegistry with heartbeats and a TTL on an injected clock,
                           and a round-robin DiscoveryClient.
* ``apicomposition``     - an order-details endpoint composed from user, order and
                           recommendation services (required vs optional parts).
* ``backendforfrontend`` - one catalog service behind a MobileBff and a WebBff.
* ``pubsub``             - a broker with topics, per-subscription queues, ``*`` wildcards,
                           poll/ack and redelivery after a visibility timeout.

Why the code looks the way it does
----------------------------------
Six languages replay the fixtures produced here, so this code is written to be audited,
not to be fast or pretty. Every tie-break (instance order, part order, message order) is
spelled out in a comment and in the contract.

``extend(files)`` is called by ``tools/generate_fixtures.py::build_designpatterns`` and only
adds new keys. Failures are ``ValueError`` (or ``KeyError``) and become ``"error"``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

ERROR = "error"


def _run_ops(obj, ops):
    """Apply ``[op, *args]`` scripts; ``advance`` moves the shared fake clock."""
    out = []
    for op, *args in ops:
        try:
            out.append(getattr(obj, op)(*args))
        except (KeyError, ValueError):
            out.append(ERROR)
    return out


# --------------------------------------------------------------------------
# servicediscovery
# --------------------------------------------------------------------------
class _Discovery:
    """Registry + round-robin client behind one object, driven by an op script."""

    def __init__(self, ttl_ms):
        self.ttl = ttl_ms
        self.now = 0
        self.instances = {}  # (service, id) -> [address, last_heartbeat_ms]
        self.counters = {}  # service -> round-robin counter

    def advance(self, ms):
        self.now += ms

    def _expired(self, beat):
        # Tie-break: an instance whose last heartbeat is exactly ttl_ms old is expired.
        return self.now - beat >= self.ttl

    def register(self, service, instance_id, address):
        if not service.strip() or not instance_id.strip() or not address.strip():
            raise ValueError("blank field")
        # Re-registering replaces the address and counts as a heartbeat.
        self.instances[(service, instance_id)] = [address, self.now]

    def heartbeat(self, service, instance_id):
        key = (service, instance_id)
        if key not in self.instances:
            raise KeyError(key)
        if self._expired(self.instances[key][1]):
            # Too late: the instance is gone and must register again.
            del self.instances[key]
            raise KeyError(key)
        self.instances[key][1] = self.now

    def deregister(self, service, instance_id):
        return self.instances.pop((service, instance_id), None) is not None

    def evict_expired(self):
        dead = [k for k, (_, beat) in self.instances.items() if self._expired(beat)]
        for k in dead:
            del self.instances[k]
        return len(dead)

    def _healthy(self, service):
        known = [(iid, v) for (svc, iid), v in self.instances.items() if svc == service]
        if not known:
            raise KeyError(service)  # unknown service
        healthy = sorted((iid, v[0]) for iid, v in known if not self._expired(v[1]))
        if not healthy:
            raise ValueError(service)  # no healthy instance
        return healthy  # sorted by instance id

    def healthy_instances(self, service):
        return [iid for iid, _ in self._healthy(service)]

    def next_instance(self, service):
        healthy = self._healthy(service)
        n = self.counters.get(service, 0)
        self.counters[service] = n + 1
        return healthy[n % len(healthy)][1]


def service_discovery_cases():
    reg = lambda s, i, a: ["register", s, i, a]  # noqa: E731
    scripts = [
        ("round robin over healthy instances in instance id order", 1000, [
            reg("orders", "o-2", "10.0.0.2:8080"), reg("orders", "o-1", "10.0.0.1:8080"),
            ["healthy_instances", "orders"],
            ["next_instance", "orders"], ["next_instance", "orders"], ["next_instance", "orders"],
        ]),
        ("instance expires after the ttl unless it sends heartbeats", 1000, [
            reg("orders", "o-1", "10.0.0.1:8080"), reg("orders", "o-2", "10.0.0.2:8080"),
            ["advance", 600], ["heartbeat", "orders", "o-1"], ["advance", 399],
            ["healthy_instances", "orders"], ["advance", 1],
            ["healthy_instances", "orders"], ["next_instance", "orders"], ["next_instance", "orders"],
            ["advance", 600], ["healthy_instances", "orders"], ["evict_expired"], ["healthy_instances", "orders"],
        ]),
        ("heartbeat after expiry is rejected and the instance must register again", 500, [
            reg("users", "u-1", "10.0.1.1:80"), ["advance", 500], ["heartbeat", "users", "u-1"],
            ["heartbeat", "users", "u-1"], reg("users", "u-1", "10.0.1.9:80"),
            ["next_instance", "users"],
        ]),
        ("deregister removes an instance and is idempotent", 1000, [
            reg("users", "u-1", "10.0.1.1:80"), reg("users", "u-2", "10.0.1.2:80"),
            ["deregister", "users", "u-1"], ["deregister", "users", "u-1"],
            ["healthy_instances", "users"], ["deregister", "users", "u-2"],
            ["healthy_instances", "users"],
        ]),
        ("unknown services and bad input are errors", 1000, [
            ["healthy_instances", "payments"], ["next_instance", "payments"],
            ["heartbeat", "payments", "p-1"], reg("payments", "", "10.0.2.1:80"),
            reg("payments", "p-1", "10.0.2.1:80"), reg("payments", "p-1", "10.0.2.7:80"),
            ["healthy_instances", "payments"], ["next_instance", "payments"],
            reg("payments", " ", "10.0.2.1:80"), reg(" ", "p-2", "10.0.2.1:80"), reg("payments", "p-2", " "),
        ]),
        ("round robin counters are kept per service", 1000, [
            reg("a", "a-1", "a1"), reg("a", "a-2", "a2"), reg("b", "b-1", "b1"), reg("b", "b-2", "b2"),
            ["next_instance", "a"], ["next_instance", "b"], ["next_instance", "a"], ["next_instance", "b"],
            ["next_instance", "a"],
        ]),
    ]
    cases = []
    for name, ttl, ops in scripts:
        cases.append({"name": name, "ttl_ms": ttl, "ops": ops, "expected": _run_ops(_Discovery(ttl), ops)})
    return {"cases": cases}


# --------------------------------------------------------------------------
# apicomposition
# --------------------------------------------------------------------------
def compose_order_details(downstream, user_id, order_id):
    """The reference composer. Parts, in order: user (required), order (required),
    recommendations (optional). Every part is called exactly once, whatever happens to
    the others, exactly like a parallel fan-out; only then are failures judged.
    An order of another user counts as a failed order call: the caller may not see it."""
    failing = set(downstream["failing"])

    def call(service, table, key):
        if service in failing or key not in downstream[table]:
            raise LookupError(service)
        return downstream[table][key]

    def own_order():
        order = call("orders", "orders", order_id)
        if order["user_id"] != user_id:
            raise LookupError("orders")
        return order

    parts = [("user", True, lambda: call("users", "users", user_id)),
             ("order", True, own_order),
             ("recommendations", False, lambda: call("recommendations", "recommendations", user_id))]
    values, failed = {}, []
    for name, required, fetch in parts:
        try:
            values[name] = fetch()
        except LookupError:
            failed.append((name, required))
    for name, required in failed:
        if required:
            return ERROR  # the first required failure (in part order) fails the request
    order = values["order"]
    return {
        "order_id": order_id,
        "user_name": values["user"]["name"],
        "total_cents": sum(q * p for _, q, p in order["items"]),
        "item_count": sum(q for _, q, _ in order["items"]),
        "recommendations": values.get("recommendations"),
        "errors": [name for name, _ in failed],
    }


def api_composition_cases():
    base = {
        "users": {"u-1": {"name": "Ada"}, "u-2": {"name": "Linus"}},
        "orders": {"o-1": {"user_id": "u-1", "items": [["book", 2, 1500], ["pen", 1, 250]]},
                   "o-2": {"user_id": "u-2", "items": [["laptop", 1, 129900]]}},
        "recommendations": {"u-1": ["lamp", "desk"], "u-2": []},
    }
    scripts = [
        ("all downstreams answer", "u-1", "o-1", []),
        ("optional recommendations fail gives a partial response", "u-1", "o-1", ["recommendations"]),
        ("required order service fails the whole request", "u-1", "o-1", ["orders"]),
        ("unknown order fails the whole request", "u-1", "o-404", []),
        ("required failure wins over optional failure", "u-1", "o-1", ["users", "recommendations"]),
        ("empty recommendations are not an error", "u-2", "o-2", []),
        ("another user's order fails like an unknown order", "u-1", "o-2", []),
    ]
    cases = []
    for name, user_id, order_id, failing in scripts:
        downstream = {**base, "failing": failing}
        cases.append({"name": name, "user_id": user_id, "order_id": order_id, "failing": failing,
                      "expected": compose_order_details(downstream, user_id, order_id)})
    return {"downstream": base, "cases": cases}


# --------------------------------------------------------------------------
# backendforfrontend
# --------------------------------------------------------------------------
PRODUCTS = [
    {"id": "p1", "name": "Trail Shoe", "description": "Light trail running shoe", "price_cents": 8999,
     "image_url": "https://img.example/p1.jpg", "category": "shoes", "stock": 12, "weight_grams": 640},
    {"id": "p2", "name": "Road Shoe", "description": "Cushioned road shoe", "price_cents": 7999,
     "image_url": "https://img.example/p2.jpg", "category": "shoes", "stock": 0, "weight_grams": 580},
    {"id": "p3", "name": "Rain Jacket", "description": "Waterproof shell", "price_cents": 12900,
     "image_url": "https://img.example/p3.jpg", "category": "jackets", "stock": 3, "weight_grams": 410},
    {"id": "p4", "name": "Track Spike", "description": "Spikes for the track", "price_cents": 9950,
     "image_url": "https://img.example/p4.jpg", "category": "shoes", "stock": 5, "weight_grams": 300},
    {"id": "p5", "name": "Wool Socks", "description": "Merino socks, 2 pairs", "price_cents": 1800,
     "image_url": "https://img.example/p5.jpg", "category": "socks", "stock": 40, "weight_grams": 90},
    {"id": "p6", "name": "Hiking Boot", "description": "Leather hiking boot", "price_cents": 15900,
     "image_url": "https://img.example/p6.jpg", "category": "shoes", "stock": 2, "weight_grams": 1200},
]
MOBILE_PAGE_SIZE = 2
WEB_PAGE_SIZE = 4
RELATED_LIMIT = 3


def _find(product_id):
    for p in PRODUCTS:
        if p["id"] == product_id:
            return p
    raise KeyError(product_id)


def _thumb(p):
    # Mobile gets a small rendition of the same image, never the full-size one.
    return p["image_url"] + "?w=200"


def _page(page, size):
    if page < 1:
        raise ValueError(page)
    start = (page - 1) * size
    return PRODUCTS[start:start + size], start + size < len(PRODUCTS)


def mobile_list(page):
    items, more = _page(page, MOBILE_PAGE_SIZE)
    return {"items": [{"id": p["id"], "name": p["name"], "price_cents": p["price_cents"], "thumbnail_url": _thumb(p)}
                      for p in items],
            "next_page": page + 1 if more else None}


def mobile_detail(product_id):
    p = _find(product_id)
    return {"id": p["id"], "name": p["name"], "price_cents": p["price_cents"], "thumbnail_url": _thumb(p),
            "in_stock": p["stock"] > 0}


def _web_view(p):
    return {"id": p["id"], "name": p["name"], "description": p["description"], "price_cents": p["price_cents"],
            "image_url": p["image_url"], "category": p["category"], "in_stock": p["stock"] > 0}


def web_list(page):
    items, _ = _page(page, WEB_PAGE_SIZE)
    total = len(PRODUCTS)
    return {"items": [_web_view(p) for p in items], "page": page, "page_size": WEB_PAGE_SIZE,
            "total_items": total, "total_pages": (total + WEB_PAGE_SIZE - 1) // WEB_PAGE_SIZE}


def web_detail(product_id):
    p = _find(product_id)
    # Related: same category, catalog order, the product itself excluded, at most RELATED_LIMIT.
    related = [q for q in PRODUCTS if q["category"] == p["category"] and q["id"] != p["id"]][:RELATED_LIMIT]
    return {**_web_view(p), "related": [{"id": q["id"], "name": q["name"], "price_cents": q["price_cents"]}
                                        for q in related]}


def backend_for_frontend_cases():
    handlers = {("mobile", "product_list"): mobile_list, ("mobile", "product_detail"): mobile_detail,
                ("web", "product_list"): web_list, ("web", "product_detail"): web_detail}

    def req(client, op, arg):
        try:
            expected = handlers[(client, op)](arg)
        except (KeyError, ValueError):
            expected = ERROR
        return {"client": client, "op": op, "arg": arg, "expected": expected}

    scripts = [
        ("mobile pages are small and lean", [("mobile", "product_list", 1), ("mobile", "product_list", 3)]),
        ("web pages are larger with full details", [("web", "product_list", 1), ("web", "product_list", 2)]),
        ("page past the end is empty, not an error", [("mobile", "product_list", 4), ("web", "product_list", 3)]),
        ("a page number far past the end does not wrap around", [("web", "product_list", 1_073_741_825),
                                                                 ("mobile", "product_list", 2_000_000_000)]),
        ("page zero is an error for both clients", [("mobile", "product_list", 0), ("web", "product_list", 0)]),
        ("details are shaped per client", [("mobile", "product_detail", "p2"), ("web", "product_detail", "p1"),
                                           ("web", "product_detail", "p5")]),
        ("unknown product is an error for both clients", [("mobile", "product_detail", "p404"),
                                                          ("web", "product_detail", "p404")]),
    ]
    return {"products": PRODUCTS, "mobile_page_size": MOBILE_PAGE_SIZE, "web_page_size": WEB_PAGE_SIZE,
            "related_limit": RELATED_LIMIT,
            "cases": [{"name": n, "requests": [req(*r) for r in rs]} for n, rs in scripts]}


# --------------------------------------------------------------------------
# pubsub
# --------------------------------------------------------------------------
def topic_matches(pattern, topic):
    """``*`` matches exactly one segment; every other segment must be equal."""
    p, t = pattern.split("."), topic.split(".")
    return len(p) == len(t) and all(a == "*" or a == b for a, b in zip(p, t))


def _valid(name, wildcards):
    segments = name.split(".")
    for s in segments:
        if s == "" or ("*" in s and (not wildcards or s != "*")):
            return False
    return True


class _Broker:
    def __init__(self, visibility_timeout_ms):
        self.vt = visibility_timeout_ms
        self.now = 0
        self.next_id = 0
        self.subs = {}  # name -> (pattern, queue); dicts keep creation order

    def advance(self, ms):
        self.now += ms

    def subscribe(self, name, pattern):
        if not name.strip() or not _valid(pattern, True):
            raise ValueError(pattern)
        if name in self.subs:
            raise ValueError(name)
        self.subs[name] = (pattern, [])

    def unsubscribe(self, name):
        return self.subs.pop(name, None) is not None

    def publish(self, topic, payload):
        if not _valid(topic, False):
            raise ValueError(topic)
        self.next_id += 1
        mid = f"m{self.next_id}"
        for pattern, queue in self.subs.values():
            if topic_matches(pattern, topic):
                # entry: [id, topic, payload, attempts, visible_at]; a copy per subscription.
                queue.append([mid, topic, payload, 0, 0])
        return mid

    def poll(self, name, max_messages):
        if max_messages < 1:
            raise ValueError(max_messages)
        _, queue = self.subs[name]
        out = []
        for entry in queue:  # publish order, so a redelivered message comes before newer ones
            if len(out) == max_messages:
                break
            if entry[4] <= self.now:  # ready, or its visibility timeout has passed
                entry[3] += 1
                entry[4] = self.now + self.vt
                out.append({"id": entry[0], "topic": entry[1], "payload": entry[2], "attempt": entry[3]})
        return out

    def ack(self, name, message_id):
        _, queue = self.subs[name]
        for i, entry in enumerate(queue):
            if entry[0] == message_id and entry[3] >= 1:  # only a delivered message can be acked
                del queue[i]
                return True
        return False

    def pending_count(self, name):
        return len(self.subs[name][1])


def pub_sub_cases():
    scripts = [
        ("fan-out gives every subscription its own copy", 1000, [
            ["subscribe", "billing", "orders.created"], ["subscribe", "email", "orders.created"],
            ["publish", "orders.created", "o-1"], ["poll", "billing", 10], ["ack", "billing", "m1"],
            ["pending_count", "billing"], ["pending_count", "email"], ["poll", "email", 10],
        ]),
        ("wildcard matches exactly one segment", 1000, [
            ["subscribe", "audit", "orders.*"], ["publish", "orders.created", "a"], ["publish", "orders", "b"],
            ["publish", "orders.created.eu", "c"], ["publish", "payments.created", "d"],
            ["publish", "orders.cancelled", "e"], ["poll", "audit", 10],
        ]),
        ("unacknowledged message is redelivered after the visibility timeout", 1000, [
            ["subscribe", "ship", "orders.paid"], ["publish", "orders.paid", "o-7"], ["poll", "ship", 1],
            ["advance", 999], ["poll", "ship", 1], ["advance", 1], ["poll", "ship", 1], ["ack", "ship", "m1"],
            ["advance", 5000], ["poll", "ship", 1], ["pending_count", "ship"],
        ]),
        ("poll respects max and redelivers older messages first", 100, [
            ["subscribe", "w", "jobs.*"], ["publish", "jobs.a", "1"], ["publish", "jobs.b", "2"],
            ["publish", "jobs.c", "3"], ["poll", "w", 2], ["poll", "w", 2], ["advance", 100], ["poll", "w", 5],
        ]),
        ("ack rules and errors", 1000, [
            ["subscribe", "s", "orders.created"], ["publish", "orders.created", "x"], ["ack", "s", "m1"],
            ["poll", "s", 1], ["ack", "s", "m1"], ["ack", "s", "m1"], ["ack", "s", "m99"],
            ["poll", "s", 0], ["poll", "nobody", 1], ["ack", "nobody", "m1"], ["subscribe", "s", "orders.paid"],
            ["subscribe", "t", "orders.cr*"], ["subscribe", "t", "orders..created"], ["publish", "orders.*", "y"],
            ["publish", "", "y"], ["subscribe", " ", "orders.created"],
        ]),
        ("late subscribers and unsubscribed queues see nothing", 1000, [
            ["subscribe", "early", "news"], ["publish", "news", "first"], ["subscribe", "late", "news"],
            ["publish", "news", "second"], ["poll", "late", 10], ["unsubscribe", "early"], ["unsubscribe", "early"],
            ["publish", "news", "third"], ["pending_count", "early"], ["poll", "late", 10],
        ]),
    ]
    return {"cases": [{"name": n, "visibility_timeout_ms": vt, "ops": ops,
                       "expected": _run_ops(_Broker(vt), ops)} for n, vt, ops in scripts]}


def extend(files: dict) -> None:
    """Add the four fixture files of this group (new keys only)."""
    files["servicediscovery"] = service_discovery_cases()
    files["apicomposition"] = api_composition_cases()
    files["backendforfrontend"] = backend_for_frontend_cases()
    files["pubsub"] = pub_sub_cases()

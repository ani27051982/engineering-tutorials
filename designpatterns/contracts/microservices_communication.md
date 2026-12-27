# Contract: microservices communication patterns

Four lessons in `designpatterns/<lang>/microservices/`: `servicediscovery`,
`apicomposition`, `backendforfrontend` and `pubsub`. This file fixes the
example scenario, the names, the tie-breaks and the error cases that every
language implements. The reference is
`tools/reference/designpatterns_microservices_communication.py`; its output is
`designpatterns/fixtures/regression/<pattern>.json`. When this file and a
generated fixture disagree, the fixture wins.

Names are given in snake_case; each language uses its own casing
(`healthy_instances` → `healthyInstances` in Java and Node.js,
`HealthyInstances` in Go). Everything is in-process and deterministic: time is
an injected millisecond clock, ids are sequential. Fixture scripts use the
pseudo-operation `["advance", ms]`, which moves the test's fake clock forward
and returns `null`.

## servicediscovery

**Scenario.** Instances of `orders`, `users`, ... register with a registry,
send heartbeats and disappear when they stop. A client-side `DiscoveryClient`
asks the registry for healthy instances and spreads calls with round robin.

| Concept | Name |
|---|---|
| one registered instance | `ServiceInstance(service, instance_id, address, last_heartbeat_ms)` |
| registry | `ServiceRegistry(ttl_ms, clock)` |
| client-side load balancer | `DiscoveryClient(registry)` |

| Operation | Result |
|---|---|
| `register(service, instance_id, address)` | `null`. Registering an existing `(service, instance_id)` again replaces the address and counts as a heartbeat. Blank service, id or address: **error**. |
| `heartbeat(service, instance_id)` | `null`; sets `last_heartbeat_ms = now`. Unknown instance: **error**. An instance that has already expired is removed and the heartbeat is an **error**: it must register again. |
| `deregister(service, instance_id)` | `true` if it was registered, else `false` (idempotent, never an error). |
| `evict_expired()` | number of expired instances removed. |
| `healthy_instances(service)` | list of healthy `ServiceInstance`, **sorted by `instance_id`** (fixture: the ids). No instance registered for the service: **error** (unknown service). Instances exist but none is healthy: **error** (no healthy instance). |
| `DiscoveryClient.next_instance(service)` | the next healthy instance (fixture: its address). |

* **Expiry tie-break.** An instance is healthy while `now - last_heartbeat_ms < ttl_ms`;
  at exactly `ttl_ms` it is expired. Expired instances are not returned even
  before `evict_expired` removes them.
* **Round robin.** One counter per service, starting at 0. `next_instance`
  takes `healthy[counter % len(healthy)]` and then increments the counter. The
  counter does not move when the lookup fails. Modulo against the *current*
  healthy list keeps the index valid when instances come and go.
* `ttl_ms < 1` at construction is an error.
* Error types (where the language has them): unknown service, no healthy
  instance, unknown instance, invalid argument.

**Fixture** `servicediscovery.json`: `cases[]` of `{name, ttl_ms, ops, expected}`.
One registry and one client per case on a clock that starts at 0. Ops:
`register`, `heartbeat`, `deregister`, `evict_expired`, `healthy_instances`
(expected: list of ids), `next_instance` (expected: address), `advance`.

## apicomposition

**Scenario.** `GET /orders/{order_id}` for the signed-in user is answered by
composing three downstream services:

| Part (in this order) | Downstream call | Required |
|---|---|---|
| `user` | `UserService.get_user(user_id)` → `User(id, name)` | yes |
| `order` | `OrderService.get_order(order_id)` → `Order(id, user_id, items)`, `items` of `OrderLine(sku, quantity, unit_price_cents)` | yes |
| `recommendations` | `RecommendationService.recommend(user_id)` → list of skus | no |

| Concept | Name |
|---|---|
| generic composer | `ApiComposer` with `add_part(name, required, fetch)` and `compose()` |
| result of `compose()` | `Composition(values, errors)`: values by part name (failed optional parts absent), `errors` a list of `PartFailure(part, message)` in part order |
| required part failed | `CompositionError(part)` (raised/returned) |
| the endpoint | `OrderDetailsComposer(users, orders, recommendations)` with `get_order_details(user_id, order_id)` |
| its response | `OrderDetails(order_id, user_name, items, total_cents, item_count, recommendations, errors)` |

* **Every part is called exactly once**, in registration order, whatever
  happened to the parts before it. That is what a parallel fan-out does (all
  requests are in flight at once); the in-process version is sequential but
  keeps the same semantics. Failures are judged only after all calls returned.
* If any required part failed the request fails with `CompositionError`
  naming the **first** failed required part in part order (`user` before
  `order`). Optional failures are then irrelevant.
* Otherwise the response is partial: a failed optional part is `null`
  (`recommendations: null`) and its name is in `errors` (for `OrderDetails`,
  `errors` is the list of part names).
* An order whose `user_id` is not the signed-in user counts as a failed `order`
  part, exactly like an unknown order: order ids can be guessed, and the answer
  must not confirm that the id exists.
* An empty recommendation list is a success (`[]`), not a failure.
* `total_cents = Σ quantity × unit_price_cents`, `item_count = Σ quantity`.
* `add_part` with a duplicate name is an error.

**Fixture** `apicomposition.json`: `downstream` holds the data
(`users[user_id].name`, `orders[order_id].{user_id, items: [[sku, quantity, unit_price_cents]]}`,
`recommendations[user_id]`). `cases[]` are `{name, user_id, order_id, failing, expected}`:
`failing` lists downstream services (`users`, `orders`, `recommendations`)
that throw; a missing record also throws. `expected` is
`{order_id, user_name, total_cents, item_count, recommendations, errors}` or `"error"`.

## backendforfrontend

**Scenario.** One `CatalogService` (the product domain service) serves two
clients through two backends-for-frontends. Mobile wants few fields, small
pages and thumbnails; web wants full details, bigger pages and related items.

`Product(id, name, description, price_cents, image_url, category, stock, weight_grams)`.

| Concept | Name |
|---|---|
| domain service (general purpose) | `CatalogService(products)`: `count()`, `list_products(offset, limit)`, `get_product(id)` (unknown: **error**), `related_products(id, limit)` |
| mobile BFF | `MobileBff(catalog, page_size = 2)` |
| web BFF | `WebBff(catalog, page_size = 4, related_limit = 3)` |

| Endpoint | Response |
|---|---|
| `MobileBff.product_list(page)` | `MobileProductPage(items, next_page)`; items are `MobileProductCard(id, name, price_cents, thumbnail_url)`; `next_page` is `page + 1` when more products follow, else `null` |
| `MobileBff.product_detail(id)` | `MobileProductDetail(id, name, price_cents, thumbnail_url, in_stock)` |
| `WebBff.product_list(page)` | `WebProductPage(items, page, page_size, total_items, total_pages)`; items are `WebProductView(id, name, description, price_cents, image_url, category, in_stock)` |
| `WebBff.product_detail(id)` | `WebProductDetail(` the `WebProductView` fields `, related)`; `related` is a list of `RelatedItem(id, name, price_cents)` |

* Pages are 1-based. `page < 1` is an **error**; a page past the end is an
  empty page (`items: []`, `next_page: null`), not an error, however large the
  number is. `page_size < 1` or `related_limit < 0` at construction is an error.
* `thumbnail_url = image_url + "?w=200"`. `in_stock = stock > 0`.
  `total_pages = ceil(total_items / page_size)`.
* Related items: same category, catalog order, the product itself excluded,
  at most `related_limit`.
* Unknown product id: **error** in both BFFs.
* `weight_grams` and `stock` are never sent to a client; they show what a
  general-purpose API would over-fetch.

**Fixture** `backendforfrontend.json`: `products`, `mobile_page_size`,
`web_page_size`, `related_limit`, and `cases[]` of `{name, requests}` where a
request is `{client: "mobile"|"web", op: "product_list"|"product_detail", arg, expected}`.
`expected` uses snake_case field names exactly as listed above (`null` for an
absent `next_page`) or `"error"`.

## pubsub

**Scenario.** An asynchronous broker. Publishers send to topics such as
`orders.created`; each subscription has a pattern and **its own queue**, so
every matching subscription gets its own copy (fan-out). Consumers pull with
`poll`, acknowledge with `ack`, and anything not acknowledged within the
visibility timeout is delivered again.

| Concept | Name |
|---|---|
| delivered message | `Message(id, topic, payload, attempt)`; `attempt` is 1 on first delivery |
| broker | `PubSubBroker(visibility_timeout_ms, clock)` |
| pattern test | `topic_matches(pattern, topic)` |

| Operation | Result |
|---|---|
| `subscribe(subscription, pattern)` | `null`. Blank or duplicate name or invalid pattern: **error**. Only messages published afterwards are delivered. |
| `unsubscribe(subscription)` | `true` if it existed (its queue is dropped), else `false`. |
| `publish(topic, payload)` | the message id, `m1`, `m2`, ... (one counter per broker). A copy is enqueued for every matching subscription; with none the message is dropped. Invalid topic: **error**. |
| `poll(subscription, max_messages)` | up to `max_messages` messages, oldest first. Each returned message becomes invisible until `now + visibility_timeout_ms` and its `attempt` grows by one. `max_messages < 1` or unknown subscription: **error**. |
| `ack(subscription, message_id)` | `true` and the message is removed if it has been delivered at least once; `false` for unknown, already acknowledged or never delivered messages. Unknown subscription: **error**. |
| `pending_count(subscription)` | messages still in the queue (waiting or in flight). Unknown subscription: **error**. |

* **Names.** Topics and patterns are dot-separated segments; no segment may
  be empty. A topic may not contain `*`. In a pattern a segment containing `*`
  must be exactly `*`.
* **Wildcard.** `*` matches exactly one segment: `orders.*` matches
  `orders.created`, not `orders` nor `orders.created.eu`. Without `*` a
  pattern matches only the identical topic.
* **Ordering.** Each queue keeps publish order. `poll` scans from the oldest
  message and takes every message that is ready or whose visibility timeout
  has passed (`visible_at <= now`, so at exactly the timeout it is visible
  again). A redelivered message therefore comes before newer ones.
* No dead-letter queue and no retention for late subscribers (see the
  READMEs for both).

**Fixture** `pubsub.json`: `cases[]` of `{name, visibility_timeout_ms, ops, expected}`.
Ops: `subscribe`, `unsubscribe`, `publish`, `poll` (expected: list of
`{id, topic, payload, attempt}`), `ack`, `pending_count`, `advance`.

## Integration (every language)

API gateway (existing lesson) → mobile BFF handler that finds `users`,
`orders` and `recommendations` instances through `DiscoveryClient`, builds the
response with `OrderDetailsComposer` and publishes `order.viewed` to a
`PubSubBroker`, where an analytics subscription on `order.*` polls and acks it.
Java, Python, Node.js and Go also send one composed request over real HTTP on
127.0.0.1 (port 0).

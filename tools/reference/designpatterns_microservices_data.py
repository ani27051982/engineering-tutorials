"""Reference implementations for the microservices data patterns.

Group ``microservices_data``: ``databaseperservice``, ``cqrs``,
``eventsourcing``, ``idempotentconsumer`` and ``deadletterqueue``. The exact
behaviour (names, tie-breaks, error cases, fixture shapes) is written down in
``designpatterns/contracts/microservices_data.md``.

``tools/generate_fixtures.py`` imports this module and calls :func:`extend`,
which adds one fixture file per pattern. Like the other references these are
small, deliberately boring implementations that are easy to audit; the
teaching versions live in ``designpatterns/<language>/microservices/``.
Every fixture is an operation script applied to fresh objects, and every
result is an integer, a string, a boolean, a list, an object, ``None``
("returns nothing") or ``"error"`` ("must fail").

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

ERROR = "error"


class _Fail(Exception):
    """Any rejected operation; the fixtures only record that it failed."""


def _run(handlers: dict, ops: list) -> list:
    """Apply ``ops`` with ``handlers[op](*args)``; a ``_Fail`` becomes ``"error"``."""
    out = []
    for op, *args in ops:
        try:
            out.append(handlers[op](*args))
        except _Fail:
            out.append(ERROR)
    return out


def _cases(run, scripts) -> list:
    return [{"name": name, "ops": ops, "expected": run(ops)} for name, ops in scripts]


# --------------------------------------------------------------------------
# databaseperservice
# --------------------------------------------------------------------------
def database_per_service_cases() -> dict:
    def run(ops):
        # Two private stores; the order side only calls the customer "API" below.
        customers: dict[str, dict] = {}  # id -> {"limit": int, "reservations": {order_id: amount}}
        orders: dict[str, dict] = {}  # id -> {"customer": str, "amount": int, "status": str}

        def customer(cid):
            if cid not in customers:
                raise _Fail
            return customers[cid]

        def available(cid):
            c = customer(cid)
            return c["limit"] - sum(c["reservations"].values())

        def register(cid, limit):
            if cid in customers or limit < 0:
                raise _Fail
            customers[cid] = {"limit": limit, "reservations": {}}

        def reserve(cid, oid, amount):
            c = customer(cid)
            if amount <= 0 or oid in c["reservations"] or amount > available(cid):
                raise _Fail
            c["reservations"][oid] = amount

        def release(cid, oid):
            return customer(cid)["reservations"].pop(oid, None) is not None

        def place(oid, cid, amount):
            if amount <= 0 or oid in orders:
                raise _Fail
            reserve(cid, oid, amount)
            orders[oid] = {"customer": cid, "amount": amount, "status": "PLACED"}

        def cancel(oid):
            if oid not in orders or orders[oid]["status"] != "PLACED":
                raise _Fail
            release(orders[oid]["customer"], oid)
            orders[oid]["status"] = "CANCELLED"

        def status(oid):
            if oid not in orders:
                raise _Fail
            return orders[oid]["status"]

        def register_op(cid, limit):
            register(cid, limit)

        def reserve_op(cid, oid, amount):
            reserve(cid, oid, amount)

        def place_op(oid, cid, amount):
            place(oid, cid, amount)

        def cancel_op(oid):
            cancel(oid)

        return _run({"register_customer": register_op, "place_order": place_op, "cancel_order": cancel_op,
                     "order_status": status, "available_credit": available, "reserve_credit": reserve_op,
                     "release_credit": release}, ops)

    scripts = [
        ("orders reserve credit up to the limit", [
            ["register_customer", "c1", 10000], ["place_order", "o1", "c1", 6000], ["available_credit", "c1"],
            ["place_order", "o2", "c1", 4000], ["available_credit", "c1"], ["place_order", "o3", "c1", 1],
            ["order_status", "o2"], ["order_status", "o3"]]),
        ("unknown customer is rejected and nothing is stored", [
            ["place_order", "o1", "ghost", 100], ["order_status", "o1"], ["available_credit", "ghost"],
            ["register_customer", "ghost", 500], ["place_order", "o1", "ghost", 100], ["order_status", "o1"],
            ["available_credit", "ghost"]]),
        ("cancelling an order releases its credit", [
            ["register_customer", "c1", 5000], ["place_order", "o1", "c1", 3000], ["place_order", "o2", "c1", 3000],
            ["cancel_order", "o1"], ["order_status", "o1"], ["available_credit", "c1"],
            ["place_order", "o2", "c1", 3000], ["cancel_order", "o1"], ["cancel_order", "o9"],
            ["available_credit", "c1"]]),
        ("credit is tracked per customer", [
            ["register_customer", "c1", 1000], ["register_customer", "c2", 2000], ["place_order", "o1", "c1", 1000],
            ["place_order", "o2", "c2", 1500], ["available_credit", "c1"], ["available_credit", "c2"],
            ["place_order", "o3", "c1", 1], ["place_order", "o3", "c2", 500], ["available_credit", "c2"]]),
        ("invalid input is rejected", [
            ["register_customer", "c1", -5], ["register_customer", "c1", 0], ["place_order", "o1", "c1", 0],
            ["place_order", "o1", "c1", 1], ["register_customer", "c1", 100], ["place_order", "o2", "c1", -3],
            ["available_credit", "c1"]]),
        ("customer service api used directly", [
            ["register_customer", "c1", 1000], ["reserve_credit", "c1", "r1", 600], ["reserve_credit", "c1", "r1", 100],
            ["reserve_credit", "c1", "r2", 401], ["release_credit", "c1", "r1"], ["release_credit", "c1", "r1"],
            ["release_credit", "ghost", "r1"], ["available_credit", "c1"], ["place_order", "o1", "c1", 1000],
            ["place_order", "o1", "c1", 1]]),
    ]
    return {"cases": _cases(run, scripts)}


# --------------------------------------------------------------------------
# cqrs
# --------------------------------------------------------------------------
def cqrs_cases() -> dict:
    def run(ops):
        products: dict[str, dict] = {}  # write model: sku -> {"price": int, "stock": int}
        events: list[dict] = []  # the write side's event log, position = index + 1
        rows: dict[str, dict] = {}  # read model: sku -> row (with category)
        checkpoint = [0]

        def create(sku, name, category, price):
            if not sku or not name or not category or price <= 0 or sku in products:
                raise _Fail
            products[sku] = {"price": price, "stock": 0}
            events.append({"type": "ProductCreated", "sku": sku, "name": name, "category": category,
                           "price_cents": price})

        def change_price(sku, price):
            if sku not in products or price <= 0:
                raise _Fail
            products[sku]["price"] = price
            events.append({"type": "PriceChanged", "sku": sku, "price_cents": price})

        def adjust(sku, delta):
            if sku not in products or delta == 0 or products[sku]["stock"] + delta < 0:
                raise _Fail
            products[sku]["stock"] += delta
            events.append({"type": "StockAdjusted", "sku": sku, "delta": delta,
                           "quantity": products[sku]["stock"]})

        def project():
            applied = 0
            for event in events[checkpoint[0]:]:
                if event["type"] == "ProductCreated":
                    rows[event["sku"]] = {"sku": event["sku"], "name": event["name"], "category": event["category"],
                                          "price_cents": event["price_cents"], "in_stock": False}
                elif event["type"] == "PriceChanged":
                    rows[event["sku"]]["price_cents"] = event["price_cents"]
                else:
                    rows[event["sku"]]["in_stock"] = event["quantity"] > 0
                checkpoint[0] += 1
                applied += 1
            return applied

        def lag():
            return len(events) - checkpoint[0]

        def list_category(category):
            return [{k: r[k] for k in ("sku", "name", "price_cents", "in_stock")}
                    for _, r in sorted(rows.items()) if r["category"] == category]

        def categories():
            return sorted({r["category"] for r in rows.values()})

        return _run({"create_product": create, "change_price": change_price, "adjust_stock": adjust,
                     "project": project, "lag": lag, "list_category": list_category,
                     "categories": categories}, ops)

    scripts = [
        ("read side is stale until projected", [
            ["create_product", "p1", "Mug", "kitchen", 1200], ["list_category", "kitchen"], ["lag"], ["project"],
            ["list_category", "kitchen"], ["lag"]]),
        ("price and stock changes reach the view on the next projection", [
            ["create_product", "p1", "Mug", "kitchen", 1200], ["project"], ["adjust_stock", "p1", 5],
            ["change_price", "p1", 999], ["list_category", "kitchen"], ["lag"], ["project"],
            ["list_category", "kitchen"], ["adjust_stock", "p1", -5], ["project"], ["list_category", "kitchen"]]),
        ("commands are validated by the write model", [
            ["create_product", "p1", "Mug", "kitchen", 0], ["create_product", "p1", "Mug", "kitchen", 1200],
            ["create_product", "p1", "Cup", "kitchen", 100], ["create_product", "p2", "", "kitchen", 100],
            ["create_product", "p3", "Cup", "", 100], ["change_price", "p9", 100], ["change_price", "p1", -1],
            ["adjust_stock", "p1", -1], ["adjust_stock", "p1", 0], ["adjust_stock", "p9", 1], ["lag"], ["project"]]),
        ("rows are grouped by category and sorted by sku", [
            ["create_product", "b2", "Pan", "kitchen", 2500], ["create_product", "a1", "Lamp", "living", 4000],
            ["create_product", "a3", "Bowl", "kitchen", 800], ["adjust_stock", "a3", 2], ["project"], ["categories"],
            ["list_category", "kitchen"], ["list_category", "living"], ["list_category", "garden"]]),
        ("projecting twice applies each event once", [
            ["create_product", "p1", "Mug", "kitchen", 1200], ["adjust_stock", "p1", 3], ["project"], ["project"],
            ["adjust_stock", "p1", -3], ["adjust_stock", "p1", 1], ["lag"], ["project"], ["lag"],
            ["list_category", "kitchen"]]),
    ]
    return {"cases": _cases(run, scripts)}


# --------------------------------------------------------------------------
# eventsourcing
# --------------------------------------------------------------------------
def event_sourcing_cases() -> dict:
    def run(ops):
        streams: dict[str, list[dict]] = {}  # the append-only store

        def version(sid):
            return len(streams.get(sid, []))

        def append(sid, expected, new_events):
            if version(sid) != expected:
                raise _Fail  # optimistic concurrency conflict
            streams.setdefault(sid, []).extend(new_events)
            return version(sid)

        def load(sid):
            # Replay: the state is never stored, only derived.
            state = None
            for e in streams.get(sid, []):
                if e["type"] == "AccountOpened":
                    state = {"balance": 0, "open": True}
                elif e["type"] == "MoneyDeposited":
                    state["balance"] += e["amount_cents"]
                elif e["type"] == "MoneyWithdrawn":
                    state["balance"] -= e["amount_cents"]
                elif e["type"] == "AccountClosed":
                    state["open"] = False
            return state

        def existing_open(sid):
            state = load(sid)
            if state is None or not state["open"]:
                raise _Fail
            return state

        def open_(sid, owner):
            if version(sid) != 0:
                raise _Fail
            return append(sid, 0, [{"type": "AccountOpened", "owner": owner}])

        def deposit(sid, amount):
            existing_open(sid)
            if amount <= 0:
                raise _Fail
            return append(sid, version(sid), [{"type": "MoneyDeposited", "amount_cents": amount}])

        def withdraw(sid, amount):
            state = existing_open(sid)
            if amount <= 0 or amount > state["balance"]:
                raise _Fail
            return append(sid, version(sid), [{"type": "MoneyWithdrawn", "amount_cents": amount}])

        def close(sid):
            if existing_open(sid)["balance"] != 0:
                raise _Fail
            return append(sid, version(sid), [{"type": "AccountClosed"}])

        def balance(sid):
            state = load(sid)
            if state is None:
                raise _Fail
            return state["balance"]

        def history(sid):
            return [e["type"] for e in streams.get(sid, [])]

        def append_deposit(sid, expected, amount):
            return append(sid, expected, [{"type": "MoneyDeposited", "amount_cents": amount}])

        return _run({"open": open_, "deposit": deposit, "withdraw": withdraw, "close": close, "balance": balance,
                     "version": version, "history": history, "append_deposit": append_deposit}, ops)

    scripts = [
        ("balance is rebuilt by replaying events", [
            ["open", "a1", "ann"], ["deposit", "a1", 5000], ["withdraw", "a1", 1200], ["balance", "a1"],
            ["history", "a1"], ["version", "a1"], ["deposit", "a1", 0], ["withdraw", "a1", -5], ["version", "a1"]]),
        ("overdraft is rejected and nothing is appended", [
            ["open", "a1", "ann"], ["deposit", "a1", 1000], ["withdraw", "a1", 1001], ["version", "a1"],
            ["withdraw", "a1", 1000], ["balance", "a1"], ["withdraw", "a1", 1]]),
        ("unknown and closed accounts reject commands", [
            ["deposit", "ghost", 100], ["balance", "ghost"], ["version", "ghost"], ["history", "ghost"],
            ["open", "a1", "ann"], ["close", "a1"], ["deposit", "a1", 100], ["withdraw", "a1", 1], ["close", "a1"],
            ["open", "a1", "bob"], ["balance", "a1"], ["history", "a1"]]),
        ("appends carry the expected version", [
            ["open", "a1", "ann"], ["deposit", "a1", 500], ["append_deposit", "a1", 1, 300],
            ["append_deposit", "a1", 2, 300], ["append_deposit", "a1", 2, 300], ["balance", "a1"], ["version", "a1"]]),
        ("closing needs a zero balance", [
            ["open", "a1", "ann"], ["deposit", "a1", 100], ["close", "a1"], ["withdraw", "a1", 100], ["close", "a1"],
            ["history", "a1"]]),
        ("streams are independent", [
            ["open", "a1", "ann"], ["open", "a2", "bob"], ["deposit", "a2", 700], ["deposit", "a1", 100],
            ["balance", "a1"], ["balance", "a2"], ["version", "a1"], ["append_deposit", "a2", 1, 5]]),
    ]
    return {"cases": _cases(run, scripts)}


# --------------------------------------------------------------------------
# idempotentconsumer
# --------------------------------------------------------------------------
def idempotent_consumer_cases() -> dict:
    def run(retention_ms, ops):
        now = [0]
        balances: dict[str, int] = {}
        processed: dict[str, int] = {}  # message id -> time it was processed
        dupes = [0]
        fail_next = [False]

        def purge():
            for mid in [m for m, t in processed.items() if now[0] - t >= retention_ms]:
                del processed[mid]

        def handle(mid, body):
            purge()
            if mid in processed:
                dupes[0] += 1
                return False
            account, amount = body.split(":")
            amount = int(amount)
            if amount <= 0:
                raise _Fail
            if fail_next[0]:
                # The write and the id record commit together, so nothing changes.
                fail_next[0] = False
                raise _Fail
            balances[account] = balances.get(account, 0) + amount
            processed[mid] = now[0]
            return True

        def advance(ms):
            now[0] += ms

        def arm():
            fail_next[0] = True

        def remembered():
            purge()
            return len(processed)

        return _run({"handle": handle, "fail_next": arm, "balance": lambda a: balances.get(a, 0),
                     "advance": advance, "remembered": remembered, "duplicates": lambda: dupes[0]}, ops)

    scripts = [
        ("duplicate delivery is skipped", 60000, [
            ["handle", "m1", "acct-1:500"], ["handle", "m1", "acct-1:500"], ["handle", "m2", "acct-1:250"],
            ["balance", "acct-1"], ["duplicates"], ["remembered"]]),
        ("failed effect is rolled back and the redelivery is processed", 60000, [
            ["handle", "m1", "a:500"], ["fail_next"], ["handle", "m2", "a:300"], ["balance", "a"], ["remembered"],
            ["handle", "m2", "a:300"], ["balance", "a"], ["handle", "m2", "a:300"], ["duplicates"]]),
        ("invalid message is never recorded", 60000, [
            ["handle", "m1", "a:0"], ["handle", "m1", "a:0"], ["remembered"], ["balance", "a"], ["duplicates"]]),
        ("ids are forgotten after the retention window", 1000, [
            ["handle", "m1", "a:100"], ["advance", 999], ["handle", "m1", "a:100"], ["advance", 1], ["remembered"],
            ["handle", "m1", "a:100"], ["balance", "a"]]),
        ("retention keeps memory bounded", 100, [
            ["handle", "m1", "a:1"], ["advance", 50], ["handle", "m2", "b:2"], ["remembered"], ["advance", 50],
            ["remembered"], ["advance", 50], ["remembered"], ["balance", "a"], ["balance", "b"]]),
    ]
    return {"cases": [{"name": n, "retention_ms": r, "ops": o, "expected": run(r, o)} for n, r, o in scripts]}


# --------------------------------------------------------------------------
# deadletterqueue
# --------------------------------------------------------------------------
def dead_letter_queue_cases() -> dict:
    def run(max_attempts, ops):
        queue: list[dict] = []  # {"id", "body", "attempts"}
        dead: list[dict] = []
        processed: list[str] = []
        fixed = [False]

        def handler(msg):
            body = msg["body"]
            if body.startswith("poison") and not fixed[0]:
                return f"cannot process {body}"
            if body.startswith("flaky:") and msg["attempts"] <= int(body.split(":")[1]):
                return "temporary failure"
            return None  # success

        def process():
            if not queue:
                return None
            msg = queue.pop(0)
            msg["attempts"] += 1
            reason = handler(msg)
            if reason is None:
                processed.append(msg["id"])
                outcome = "acked"
            elif msg["attempts"] >= max_attempts:
                dead.append({"id": msg["id"], "body": msg["body"], "reason": reason, "attempts": msg["attempts"]})
                outcome = "dead_lettered"
            else:
                queue.append(msg)  # to the back: later messages are not blocked
                outcome = "retried"
            return {"id": msg["id"], "outcome": outcome, "attempt": msg["attempts"]}

        def drain():
            out = []
            while queue:
                out.append(process())
            return out

        def publish(mid, body):
            queue.append({"id": mid, "body": body, "attempts": 0})

        def deploy_fix():
            fixed[0] = True

        def redrive():
            count = len(dead)
            for d in dead:
                queue.append({"id": d["id"], "body": d["body"], "attempts": 0})
            dead.clear()
            return count

        return _run({"publish": publish, "process": process, "drain": drain,
                     "dead_letters": lambda: [dict(d) for d in dead], "deploy_fix": deploy_fix,
                     "redrive": redrive, "depth": lambda: len(queue), "processed": lambda: list(processed)}, ops)

    scripts = [
        ("poison message is dead-lettered and later messages still flow", 3, [
            ["publish", "m1", "hello"], ["publish", "m2", "poison"], ["publish", "m3", "world"], ["drain"],
            ["dead_letters"], ["processed"], ["depth"]]),
        ("transient failure succeeds within the attempt budget", 3, [
            ["publish", "m1", "flaky:2"], ["publish", "m2", "hello"], ["drain"], ["dead_letters"], ["processed"]]),
        ("one attempt means no retries", 1, [
            ["publish", "m1", "flaky:1"], ["process"], ["process"], ["dead_letters"], ["depth"]]),
        ("redrive moves dead letters back after a fix", 2, [
            ["publish", "m1", "poison-a"], ["publish", "m2", "poison-b"], ["drain"], ["redrive"], ["depth"],
            ["dead_letters"], ["drain"], ["deploy_fix"], ["redrive"], ["drain"], ["processed"], ["redrive"],
            ["dead_letters"]]),
        ("empty queue", 3, [["process"], ["drain"], ["redrive"], ["depth"], ["dead_letters"], ["processed"]]),
    ]
    return {
        "invalid_max_attempts": [0, -1],
        "cases": [{"name": n, "max_attempts": m, "ops": o, "expected": run(m, o)} for n, m, o in scripts],
    }


def extend(files: dict) -> None:
    """Add this group's fixture files (new keys only)."""
    new = {
        "databaseperservice": database_per_service_cases(),
        "cqrs": cqrs_cases(),
        "eventsourcing": event_sourcing_cases(),
        "idempotentconsumer": idempotent_consumer_cases(),
        "deadletterqueue": dead_letter_queue_cases(),
    }
    for key, payload in new.items():
        if key in files:
            raise SystemExit(f"fixture {key!r} already exists")
        files[key] = payload

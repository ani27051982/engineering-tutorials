"""Model 3: wide-column / key-value, single-table design (DynamoDB or Cassandra style).

Every item has a **partition key** (which node holds it) and a **sort key**
(its order inside the partition). A query reads one partition, a key range
of it, in sort-key order, and nothing else: there are no joins and no
ad-hoc filters that use an index you did not build. So the table is designed
backwards from the access patterns, one key layout per page:

==========================  ===================================  ==========================
partition key (pk)          sort key (sk)                        serves
==========================  ===================================  ==========================
``USER#<u>``                ``PROFILE``                          the user
``USER#<u>``                ``ORDER#<created>#<order>``          order history (1 query)
``USER#<u>``                ``BOUGHT#<product>``                 also-bought, second hop
``PRODUCT#<p>``             ``~META``                            product page, stock
``PRODUCT#<p>``             ``REVIEW#<created>#<review>``        product page (same query)
``BUYERS#<p>``              ``<u>``                              also-bought, first hop
``IDEMP#<u>#<key>``         ``IDEMP``                            idempotent order placement
``DAY#<day>#<shard>``       ``<created>#<order>``                revenue report
==========================  ===================================  ==========================

``~META`` sorts after ``REVIEW#``, so one query read backwards returns the
product and its newest reviews. Top sellers come from a **global secondary
index** (GSI1: pk ``CAT#<category>#<0..3>``, sk ``<units>#<inverted product>``),
which is a separate table updated asynchronously from the base table: a GSI
read can miss a write made a moment ago (eventual consistency), and only
products that have sold have the GSI key (a sparse index). A category is a
low-cardinality key, so every sale in it would update one GSI partition;
``gsi_shards=4`` spreads a category over four (each product stays in one, so
merging the four top-N lists is exact), at the price of four queries per read.
The buyers of a product live in their own partition (``BUYERS#<p>``), not in
the product's, so a best seller's page partition takes one write per order.

Multi-item writes go through ``transact_write`` (all or nothing, condition
checks, at most 100 items, writes billed double). A change to ``~META`` is an
:class:`Update`: it is computed from the item as it is when the transaction
runs, never written back from a copy read earlier, and it leaves every other
attribute alone. One order with 2 lines writes 9 items and changes 2 index
entries. The key of an entry holds the units sold, so each change is two index
writes (delete the old entry, put the new one); the cost model reaches the same
sum by counting the entry once at the double price of a transaction. (A review
moves no index key, so there the model counts one index write too many.)

The table itself has no throughput limit. A real partition key takes about
1,000 write units a second; :class:`~sqlnosql.partitioning.WriteLimiter`
applies that to the recorded costs in example 3 and in the load simulation.

The report feed partition
``DAY#<day>`` takes every order of the day; ``report_feed="single"`` makes it
one partition (a hot partition), ``"sharded"`` adds a suffix 0..7 (write
sharding), ``"scan"`` keeps no feed and scans the whole table.
``report_feed="single", gsi_shards=1`` is the "bad keys" design of the load test.

Routing keys: the partition key itself; GSI partitions as ``GSI1#<pk>``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import json
import math
import threading
from collections.abc import Callable
from dataclasses import dataclass

from sqlnosql.clock import Clock, FakeClock
from sqlnosql.cost import ConditionFailed, Cost, FailureInjector, NotFound, OutOfStock
from sqlnosql.domain import DAY_MS, Dataset
from sqlnosql.models.base import (HISTORY_LIMIT, PAGE_REVIEWS, TOP_N, check_items, first_order, line_view,
                                  month_of, order_view, rating_avg, request_hash, review_view, top)
from sqlnosql.partitioning import stable_hash

#: Most items a transaction may write (DynamoDB's limit).
MAX_TXN_ITEMS = 100
#: Items a Scan returns per page (about 1 MB of small items).
SCAN_PAGE = 1_000
#: Queries the client runs in parallel when it fans out.
FANOUT = 32
#: Suffixes of a write-sharded report partition.
FEED_SHARDS = 8

Item = dict
Condition = Callable[[Item | None], bool]


@dataclass(frozen=True)
class Update:
    """An UpdateItem: ``change`` gets the stored item and returns the attributes to set.

    A relative change (``stock = stock - :q``) must be computed from the stored item.
    A Put of a whole item built from an earlier read would undo whatever another
    writer did in between, even when its condition (``stock >= :q``) still holds.
    """

    pk: str
    sk: str
    change: Callable[[Item], Item]


class Table:
    """Partitions of items kept in sort-key order; every item stored as JSON (copies on read)."""

    def __init__(self, name: str) -> None:
        """An empty table."""
        self.name = name
        self.sks: dict[str, list[str]] = {}
        self.items: dict[tuple[str, str], str] = {}

    def get(self, pk: str, sk: str) -> Item | None:
        """One item, or ``None``."""
        text = self.items.get((pk, sk))
        return None if text is None else json.loads(text)

    def put(self, item: Item, condition: Condition | None = None) -> Item | None:
        """Write a whole item; return the old one. ``condition(old)`` must hold or nothing changes."""
        key = (item["pk"], item["sk"])
        old = self.get(*key)
        if condition is not None and not condition(old):
            raise ConditionFailed(f"{self.name} {key}")
        if old is None:
            bisect.insort(self.sks.setdefault(item["pk"], []), item["sk"])
        self.items[key] = json.dumps(item, sort_keys=True, separators=(",", ":"))
        return old

    def delete(self, pk: str, sk: str) -> Item | None:
        """Remove an item; return it."""
        old = self.get(pk, sk)
        if old is not None:
            del self.items[(pk, sk)]
            lst = self.sks[pk]
            lst.pop(bisect.bisect_left(lst, sk))
        return old

    def query(self, pk: str, prefix: str = "", start: str | None = None, forward: bool = True,
              limit: int | None = None) -> list[Item]:
        """Items of one partition whose sk starts with ``prefix`` (or is >= ``start``), in sk order."""
        sks = self.sks.get(pk, [])
        if start is not None:
            chosen = sks[bisect.bisect_left(sks, start):]
        else:
            lo = bisect.bisect_left(sks, prefix)
            hi = bisect.bisect_left(sks, prefix + "\uffff")
            chosen = sks[lo:hi]
        if not forward:
            chosen = chosen[::-1]
        return [self.get(pk, sk) for sk in chosen[:limit]]

    def scan(self) -> list[Item]:
        """Every item."""
        return [json.loads(t) for t in self.items.values()]

    def __len__(self) -> int:
        return len(self.items)


class GlobalSecondaryIndex:
    """A second table keyed by two attributes of the base items, updated after ``lag_ms``.

    Base writes are queued; :meth:`pump` applies the ones that are due. Reads
    of the index never see the base table directly, so a read inside the lag
    misses the newest write (the test ``test_gsi_read_misses_a_write_made_inside_the_lag``).
    """

    def __init__(self, name: str, pk_attr: str, sk_attr: str, clock: Clock, lag_ms: float) -> None:
        """An empty index."""
        self.name, self.pk_attr, self.sk_attr = name, pk_attr, sk_attr
        self.clock, self.lag_ms = clock, lag_ms
        self.table = Table(name)
        self.where: dict[tuple[str, str], tuple[str, str]] = {}  # base key -> index key
        self.pending: list[tuple[float, int, tuple[str, str], Item | None]] = []
        self._seq = 0
        self.applied = 0

    def enqueue(self, base_key: tuple[str, str], item: Item | None) -> None:
        """Queue the new state of a base item (``None`` = deleted)."""
        self._seq += 1
        self.pending.append((self.clock.now_ms() + self.lag_ms, self._seq, base_key, item))

    def apply(self, base_key: tuple[str, str], item: Item | None) -> None:
        """Put the index entry of ``base_key`` in line with ``item`` now."""
        old = self.where.pop(base_key, None)
        if old is not None:
            self.table.delete(*old)
        if item is not None and self.pk_attr in item:
            key = (item[self.pk_attr], f"{item[self.sk_attr]}#{base_key[0]}")
            self.table.put({**item, "pk": key[0], "sk": key[1]})
            self.where[base_key] = key
        self.applied += 1

    def pump(self) -> int:
        """Apply every queued change that is due; return how many are still waiting."""
        now = self.clock.now_ms()
        due = [p for p in self.pending if p[0] <= now]
        self.pending = [p for p in self.pending if p[0] > now]
        for _, _, key, item in sorted(due):
            self.apply(key, item)
        return len(self.pending)

    def catch_up(self) -> None:
        """Apply everything queued, as if the lag had passed."""
        for _, _, key, item in sorted(self.pending):
            self.apply(key, item)
        self.pending = []


def _units_sk(units: int, product_id: str) -> str:
    """Sort key of GSI1: units, then the product id inverted so ties list the smaller id first."""
    return f"{units:010d}#{9999 - int(product_id[1:]):04d}"


class WideStore:
    """The single-table design with GSI1 for top sellers and a report feed."""

    name = "wide"

    def __init__(self, clock: Clock | None = None, gsi_lag_ms: float = 100.0, report_feed: str = "sharded",
                 gsi_shards: int = 4, fail: FailureInjector | None = None) -> None:
        """``report_feed`` is ``"sharded"`` (DAY#d#0..7), ``"single"`` (DAY#d) or ``"scan"`` (no feed);
        ``gsi_shards`` is how many GSI1 partitions one category is spread over."""
        if report_feed not in ("sharded", "single", "scan"):
            raise ValueError("report_feed is sharded, single or scan")
        self.clock = clock or FakeClock(0)
        self.table = Table("shop")
        self.gsi = GlobalSecondaryIndex("GSI1", "gsi1pk", "gsi1sk", self.clock, gsi_lag_ms)
        self.report_feed = report_feed
        self.gsi_shards = gsi_shards
        self.fail = fail or FailureInjector()
        self.lock = threading.RLock()
        self.last_day = 0
        self.stats = {"transactions": 0, "transactions_cancelled": 0, "gsi_updates": 0}

    # -- writes that keep the GSI in step ---------------------------------------
    def _put(self, item: Item, condition: Condition | None = None) -> None:
        self.table.put(item, condition)
        if item["sk"] == "~META":
            self._index(item)

    def _index(self, item: Item) -> None:
        self.gsi.enqueue((item["pk"], item["sk"]), item)
        self.stats["gsi_updates"] += 1

    def _charge_index(self, cost: Cost, item: Item) -> None:
        """The index entry of a changed ``~META`` is billed too, and lands on its own partition."""
        if item["sk"] == "~META" and "gsi1pk" in item:
            cost.write(f"GSI1#{item['gsi1pk']}")

    def _update_meta(self, cost: Cost, product_id: str, **attrs) -> None:
        """A plain UpdateItem on ``~META``: set ``attrs``, keep everything else."""
        cost.trip()
        old = self.table.get(f"PRODUCT#{product_id}", "~META")
        self._put({**old, **attrs})
        cost.write(old["pk"])
        self._charge_index(cost, old)

    def transact_write(self, cost: Cost, ops: list[tuple[Item | Update, Condition | None]]) -> list[Item]:
        """All or nothing: check every condition, then write every item (one round trip); return the new items.

        Raises :class:`ConditionFailed` naming the first item whose condition failed;
        nothing is written then. Each condition check reads its item. An error or a
        crash between two items puts the items already written back, and the index
        only hears about a transaction that went through.
        """
        if len(ops) > MAX_TXN_ITEMS:
            raise ValueError(f"a transaction writes at most {MAX_TXN_ITEMS} items")
        cost.trip()
        cost.txn = True
        self.stats["transactions"] += 1
        new: list[Item] = []
        for op, cond in ops:
            pk, sk = (op.pk, op.sk) if isinstance(op, Update) else (op["pk"], op["sk"])
            old = self.table.get(pk, sk)
            if cond is not None:
                cost.read(pk)
            if (cond is not None and not cond(old)) or (isinstance(op, Update) and old is None):
                self.stats["transactions_cancelled"] += 1
                raise ConditionFailed(pk)
            new.append({**old, **op.change(old)} if isinstance(op, Update) else op)
        written: list[tuple[Item, Item | None]] = []
        try:
            for item in new:
                written.append((item, self.table.put(item)))
                self.fail.tick()
        except BaseException:
            for item, old in reversed(written):
                if old is None:
                    self.table.delete(item["pk"], item["sk"])
                else:
                    self.table.put(old)
            raise
        for item in new:
            cost.write(item["pk"])
            if item["sk"] == "~META":
                self._index(item)
                self._charge_index(cost, item)
        return new

    def _feed_pk(self, created_ms: int, order_id: str) -> str | None:
        day = created_ms // DAY_MS
        if self.report_feed == "single":
            return f"DAY#{day}"
        if self.report_feed == "sharded":
            return f"DAY#{day}#{stable_hash(order_id) % FEED_SHARDS}"
        return None

    def _order_items(self, user_id: str, order_id: str, created_ms: int, idem: str | None,
                     lines: list[dict]) -> list[Item]:
        total = sum(ln["qty"] * ln["unit_price_cents"] for ln in lines)
        out = [{"pk": f"USER#{user_id}", "sk": f"ORDER#{created_ms:013d}#{order_id}", "order_id": order_id,
                "created_ms": created_ms, "total_cents": total, "lines": lines}]
        for ln in lines:
            out.append({"pk": f"USER#{user_id}", "sk": f"BOUGHT#{ln['product_id']}", "name": ln["name"]})
            out.append({"pk": f"BUYERS#{ln['product_id']}", "sk": user_id})
        feed = self._feed_pk(created_ms, order_id)
        if feed is not None:
            out.append({"pk": feed, "sk": f"{created_ms:013d}#{order_id}", "lines": [
                {"category": ln["category"], "qty": ln["qty"], "unit_price_cents": ln["unit_price_cents"]}
                for ln in lines]})
        if idem is not None:
            out.append({"pk": f"IDEMP#{user_id}#{idem}", "sk": "IDEMP", "order_id": order_id, "total_cents": total,
                        "request_hash": request_hash([(ln["product_id"], ln["qty"]) for ln in lines])})
        self.last_day = max(self.last_day, created_ms // DAY_MS)
        return out

    def gsi_pk(self, category: str, product_id: str) -> str:
        """GSI1 partition of a product: its category, write-sharded by product id."""
        if self.gsi_shards == 1:
            return f"CAT#{category}"
        return f"CAT#{category}#{stable_hash(product_id) % self.gsi_shards}"

    def _meta(self, pid: str, name: str, cat: str, price: int, stock: int, units: int, rsum: int,
              rcount: int) -> Item:
        item = {"pk": f"PRODUCT#{pid}", "sk": "~META", "product_id": pid, "name": name, "category": cat,
                "price_cents": price, "stock": stock, "units_sold": units, "rating_sum": rsum,
                "rating_count": rcount}
        return {**item, **self._gsi_keys(item)}

    def _gsi_keys(self, item: Item) -> Item:
        """GSI1 keys of a product. The index is sparse: only products that have sold are in it.

        (On DynamoDB the sort key would be the number ``units_sold`` itself, so one
        ``ADD units_sold :q`` moves the entry; here it also carries the product id for ties.)
        """
        if item["units_sold"] <= 0:
            return {}
        pid = item["product_id"]
        return {"gsi1pk": self.gsi_pk(item["category"], pid), "gsi1sk": _units_sk(item["units_sold"], pid)}

    def _sell(self, qty: int) -> Callable[[Item], Item]:
        """``SET stock = stock - :q, units_sold = units_sold + :q`` with the index key that follows from it."""
        def change(m: Item) -> Item:
            new = {**m, "stock": m["stock"] - qty, "units_sold": m["units_sold"] + qty}
            return {"stock": new["stock"], "units_sold": new["units_sold"], **self._gsi_keys(new)}
        return change

    # -- loading --------------------------------------------------------------
    def load(self, ds: Dataset) -> None:
        """Write the items of the dataset, then bring GSI1 up to date."""
        with self.lock:
            prod = {p.product_id: p for p in ds.products}
            sold: dict[str, int] = {}
            for o in ds.orders:
                for ln in o.lines:
                    sold[ln.product_id] = sold.get(ln.product_id, 0) + ln.qty
            rs: dict[str, list[int]] = {}
            for r in ds.reviews:
                a = rs.setdefault(r.product_id, [0, 0])
                a[0] += r.rating
                a[1] += 1
            for u in ds.users:
                self.table.put({"pk": f"USER#{u.user_id}", "sk": "PROFILE", "name": u.name, "email": u.email,
                                "city": u.city})
            for p in ds.products:
                s, c = rs.get(p.product_id, [0, 0])
                self._put(self._meta(p.product_id, p.name, p.category, p.price_cents, p.stock,
                                     sold.get(p.product_id, 0), s, c))
            for o in ds.orders:
                lines = [{"product_id": ln.product_id, "name": prod[ln.product_id].name,
                          "category": prod[ln.product_id].category, "qty": ln.qty,
                          "unit_price_cents": ln.unit_price_cents} for ln in o.lines]
                for item in self._order_items(o.user_id, o.order_id, o.created_ms, None, lines):
                    self.table.put(item)
            for r in ds.reviews:
                self.table.put({"pk": f"PRODUCT#{r.product_id}", "sk": f"REVIEW#{r.created_ms:013d}#{r.review_id}",
                                "review_id": r.review_id, "user_id": r.user_id, "rating": r.rating,
                                "created_ms": r.created_ms})
            self.gsi.catch_up()

    # -- 1. order history -------------------------------------------------------
    def order_history(self, user_id: str, limit: int = HISTORY_LIMIT) -> tuple[list[dict], Cost]:
        """Query USER#u, sk begins with ORDER#, backwards, limit: one partition, one round trip."""
        cost = Cost(self.name, "order_history")
        pk = f"USER#{user_id}"
        with self.lock:
            cost.trip()
            items = self.table.query(pk, "ORDER#", forward=False, limit=limit)
        cost.read(pk, len(items))
        return [order_view(i["order_id"], i["created_ms"], i["total_cents"],
                           [line_view(ln["product_id"], ln["name"], ln["qty"], ln["unit_price_cents"])
                            for ln in i["lines"]]) for i in items], cost

    # -- 2. product page --------------------------------------------------------
    def product_page(self, product_id: str, reviews: int = PAGE_REVIEWS) -> tuple[dict, Cost]:
        """Query PRODUCT#p backwards from ~META: the product, then its newest reviews."""
        cost = Cost(self.name, "product_page")
        pk = f"PRODUCT#{product_id}"
        with self.lock:
            cost.trip()
            items = self.table.query(pk, start="REVIEW#", forward=False, limit=1 + reviews)
        cost.read(pk, len(items))
        if not items or items[0]["sk"] != "~META":
            raise NotFound(product_id)
        m = items[0]
        return {"product_id": product_id, "name": m["name"], "category": m["category"],
                "price_cents": m["price_cents"], "stock": m["stock"],
                "rating_avg": rating_avg(m["rating_sum"], m["rating_count"]), "review_count": m["rating_count"],
                "reviews": [review_view(r["review_id"], r["user_id"], r["rating"], r["created_ms"])
                            for r in items[1:]]}, cost

    # -- 3. top sellers ---------------------------------------------------------
    def top_sellers(self, category: str, n: int = TOP_N) -> tuple[list[dict], Cost]:
        """Query each GSI1 partition of the category backwards (in parallel) and merge: eventually consistent.

        Merging per-partition top-N lists is exact here because each product lives
        in exactly one partition (compare the sharded-SQL partial sums).
        """
        cost = Cost(self.name, "top_sellers")
        pks = [f"CAT#{category}"] if self.gsi_shards == 1 else [f"CAT#{category}#{s}" for s in range(self.gsi_shards)]
        found: list[Item] = []
        with self.lock:
            self.gsi.pump()
            cost.trip(len(pks), parallel=True)
            for pk in pks:
                items = self.gsi.table.query(pk, forward=False, limit=n)
                cost.read(f"GSI1#{pk}", len(items))
                found.extend(items)
        found.sort(key=lambda i: (-i["units_sold"], i["product_id"]))
        return [{"product_id": i["product_id"], "name": i["name"], "units": i["units_sold"]} for i in found[:n]], cost

    # -- 4. place order ---------------------------------------------------------
    def place_order(self, user_id: str, items: list[tuple[str, int]], order_id: str, now_ms: int,
                    idempotency_key: str | None = None) -> tuple[dict, Cost]:
        """BatchGet the products, then one TransactWriteItems with a condition on every stock."""
        items = check_items(items)
        cost = Cost(self.name, "place_order")
        with self.lock:
            if idempotency_key is not None:
                cost.trip()
                idem_pk = f"IDEMP#{user_id}#{idempotency_key}"
                cost.read(idem_pk)
                found = self.table.get(idem_pk, "IDEMP")
                if found:
                    return first_order(found["order_id"], found["total_cents"], found["request_hash"], items), cost
            cost.trip(2, parallel=True)  # GetItem PROFILE and BatchGetItem of the products, together
            cost.read(f"USER#{user_id}")
            if self.table.get(f"USER#{user_id}", "PROFILE") is None:
                raise NotFound(user_id)
            metas = {}
            for pid, _ in items:
                m = self.table.get(f"PRODUCT#{pid}", "~META")
                if m is None:
                    raise NotFound(pid)
                cost.read(f"PRODUCT#{pid}")
                metas[pid] = m
            ops: list[tuple[Item | Update, Condition | None]] = [
                (Update(f"PRODUCT#{pid}", "~META", self._sell(qty)),
                 lambda old, q=qty: old is not None and old["stock"] >= q) for pid, qty in items]
            lines = [{"product_id": pid, "name": metas[pid]["name"], "category": metas[pid]["category"],
                      "qty": qty, "unit_price_cents": metas[pid]["price_cents"]} for pid, qty in items]
            new_items = self._order_items(user_id, order_id, now_ms, idempotency_key, lines)
            for it in new_items:
                cond = (lambda old: old is None) if it["pk"].startswith("IDEMP#") else None
                ops.append((it, cond))
            try:
                self.transact_write(cost, ops)
            except ConditionFailed as exc:
                if str(exc).startswith("IDEMP#"):
                    raise AssertionError("unreachable under the store lock") from exc
                raise OutOfStock(str(exc).removeprefix("PRODUCT#")) from exc
        return {"order_id": order_id, "total_cents": new_items[0]["total_cents"], "duplicate": False}, cost

    # -- 5. add review ----------------------------------------------------------
    def add_review(self, review_id: str, user_id: str, product_id: str, rating: int,
                   now_ms: int) -> tuple[dict, Cost]:
        """Read ~META and the user, then one transaction: the review item and the rating (no lost update).

        The new sum and count come from the item that was read, so the update is a
        compare-and-set on the count: on a real table a loser reads again and retries
        (example 2), under this store's lock nobody can come in between.
        """
        cost = Cost(self.name, "add_review")
        pk = f"PRODUCT#{product_id}"
        with self.lock:
            cost.trip()  # one BatchGetItem for the product and the user
            m = self.table.get(pk, "~META")
            if m is None or self.table.get(f"USER#{user_id}", "PROFILE") is None:
                raise NotFound(f"{user_id} or {product_id}")
            cost.read(pk)
            cost.read(f"USER#{user_id}")
            version = m["rating_count"]
            new = {"rating_sum": m["rating_sum"] + rating, "rating_count": version + 1}
            self.transact_write(cost, [
                ({"pk": pk, "sk": f"REVIEW#{now_ms:013d}#{review_id}", "review_id": review_id, "user_id": user_id,
                  "rating": rating, "created_ms": now_ms}, lambda old: old is None),
                (Update(pk, "~META", lambda _: new),
                 lambda old: old is not None and old["rating_count"] == version)])
        return {"review_id": review_id, "product_id": product_id,
                "rating_avg": rating_avg(new["rating_sum"], new["rating_count"]),
                "review_count": new["rating_count"]}, cost

    # -- 6. also bought ---------------------------------------------------------
    def also_bought(self, product_id: str, n: int = TOP_N) -> tuple[list[dict], Cost]:
        """Query the buyers of X, then one query per buyer (sent in parallel): 1 + B requests."""
        cost = Cost(self.name, "also_bought")
        pk = f"BUYERS#{product_id}"
        with self.lock:
            cost.trip()
            buyers = [i["sk"] for i in self.table.query(pk)]
            cost.read(pk, len(buyers))
            counts: dict[str, int] = {}
            names: dict[str, str] = {}
            for start in range(0, len(buyers), FANOUT):
                cost.trip(len(buyers[start:start + FANOUT]), parallel=True)
            for uid in buyers:
                upk = f"USER#{uid}"
                got = self.table.query(upk, "BOUGHT#")
                cost.read(upk, len(got))
                for i in got:
                    pid = i["sk"].removeprefix("BOUGHT#")
                    if pid != product_id:
                        counts[pid] = counts.get(pid, 0) + 1
                        names[pid] = i["name"]
        return top(counts, names, n, "buyers"), cost

    # -- 7. report --------------------------------------------------------------
    def revenue_report(self) -> tuple[list[dict], Cost]:
        """Query every DAY# partition of the feed (or scan the whole table without one)."""
        cost = Cost(self.name, "revenue_report", scatter=self.report_feed == "scan")
        acc: dict[tuple[str, int], list[int]] = {}

        def add(item: Item, created_ms: int) -> None:
            for ln in item["lines"]:
                a = acc.setdefault((ln["category"], month_of(created_ms)), [0, 0])
                a[0] += ln["qty"] * ln["unit_price_cents"]
                a[1] += ln["qty"]

        with self.lock:
            if self.report_feed == "scan":
                everything = self.table.scan()
                pages = max(1, math.ceil(len(everything) / SCAN_PAGE))
                cost.trip(pages)
                for it in everything:
                    cost.read(it["pk"])
                    if it["sk"].startswith("ORDER#"):
                        add(it, it["created_ms"])
            else:
                shards = range(FEED_SHARDS) if self.report_feed == "sharded" else [None]
                pks = [f"DAY#{d}" if s is None else f"DAY#{d}#{s}" for d in range(self.last_day + 1) for s in shards]
                for start in range(0, len(pks), FANOUT):
                    cost.trip(len(pks[start:start + FANOUT]), parallel=True)
                for fpk in pks:
                    got = self.table.query(fpk)
                    cost.read(fpk, len(got))
                    for it in got:
                        add(it, int(it["sk"].split("#")[0]))
        return [{"category": c, "month": m, "revenue_cents": r, "units": q}
                for (c, m), (r, q) in sorted(acc.items())], cost

    # -- schema changes and helpers ---------------------------------------------
    def add_product(self, product_id: str, name: str, category: str, price_cents: int, stock: int) -> None:
        """List a new product: no sales yet, so it is not in the sparse GSI1."""
        with self.lock:
            self._put(self._meta(product_id, name, category, price_cents, stock, 0, 0, 0))

    def backfill(self, attr: str, value) -> Cost:
        """Add an attribute to every product: a scan plus one update per product (no ALTER TABLE).

        GSI1 carries every attribute of the product, so each entry is written again too.
        """
        cost = Cost(self.name, "backfill", scatter=True)
        with self.lock:
            everything = self.table.scan()
            cost.trip(max(1, math.ceil(len(everything) / SCAN_PAGE)))
            for it in everything:
                cost.read(it["pk"])
                if it["sk"] == "~META":
                    self._update_meta(cost, it["product_id"], **{attr: value})
        return cost

    def rename_product(self, product_id: str, name: str) -> Cost:
        """~META and its GSI1 entry change; the order items and BOUGHT items keep the name that was bought."""
        cost = Cost(self.name, "rename_product")
        with self.lock:
            cost.read(f"PRODUCT#{product_id}")
            self._update_meta(cost, product_id, name=name)
        return cost

    def stock(self, product_id: str) -> int:
        """Current stock (strongly consistent read of the base table)."""
        with self.lock:
            return self.table.get(f"PRODUCT#{product_id}", "~META")["stock"]

    def partition_sizes(self) -> dict[str, int]:
        """Items per partition key."""
        with self.lock:
            return {pk: len(sks) for pk, sks in self.table.sks.items() if sks}

    def counts(self) -> dict[str, int]:
        """Items in the base table and in GSI1, and GSI updates still waiting."""
        with self.lock:
            return {"items": len(self.table), "gsi1_items": len(self.gsi.table), "gsi1_pending": len(self.gsi.pending)}

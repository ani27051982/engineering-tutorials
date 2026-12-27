"""Model 2: a document store (MongoDB style), in memory, JSON documents.

Documents are stored as JSON text, so every read returns a copy and every
write is measured in bytes against a size limit (16 KB here, MongoDB's 16 MB
scaled down so this small dataset can hit it). Updates to one document are
atomic; updates to several are only atomic inside a multi-document
transaction, which this store offers (``transactions=True``) at a price.

The design is driven by the pages, not by the entities:

* ``orders`` embed their lines with a **snapshot** of the product (name,
  category, price paid), so the order history page is one indexed query and
  the revenue report needs no join. The price of that: a product rename does
  not reach old orders (often what you want for an invoice, sometimes not).
* ``products`` embed a **computed** rating summary and units sold, and the
  newest five reviews (**subset pattern**), so the product page is one
  document read and the top-sellers list one index scan. The price: every
  order and every review writes to the product document too.
* ``reviews`` are a separate collection (**referencing**): embedding all of
  them would make a popular product's document grow without bound.

Routing keys: ``u:<user>`` for users and orders (shard key user_id),
``pr:<product>`` for products, ``rv:<product>`` for reviews.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import json
import threading
from collections.abc import Callable
from dataclasses import dataclass

from sqlnosql.cost import Cost, DocumentTooLarge, FailureInjector, InjectedCrash, NotFound, OutOfStock
from sqlnosql.domain import Dataset
from sqlnosql.models.base import (HISTORY_LIMIT, PAGE_REVIEWS, TOP_N, check_items, first_order, line_view,
                                  month_of, order_view, rating_avg, request_hash, review_view, top)

#: The size limit used by the lesson (MongoDB's limit is 16 MB; scaled down 1,024 times).
MAX_DOC_BYTES = 16_384


class DuplicateKey(Exception):
    """A unique index already holds the value."""


def doc_size(doc: dict) -> int:
    """Bytes of the document as stored (compact JSON)."""
    return len(json.dumps(doc, sort_keys=True, separators=(",", ":")))


def _get_path(doc: dict, path: str) -> list:
    """Values at a dotted path; a list along the way yields one value per element (multikey)."""
    vals = [doc]
    for part in path.split("."):
        nxt = []
        for v in vals:
            if isinstance(v, list):
                nxt.extend(x.get(part) for x in v if isinstance(x, dict) and part in x)
            elif isinstance(v, dict) and part in v:
                nxt.append(v[part])
        vals = nxt
    flat = []
    for v in vals:
        flat.extend(v if isinstance(v, list) else [v])
    return flat


@dataclass(frozen=True)
class Index:
    """A secondary index: equality on ``field`` (a dotted path), ordered by ``sort``."""

    name: str
    field: str
    sort: Callable[[dict], tuple] = lambda d: (d["_id"],)
    unique: bool = False


class Collection:
    """Documents by ``_id`` plus secondary indexes, with single-document atomic updates."""

    def __init__(self, name: str, indexes: tuple[Index, ...] = (), max_bytes: int = MAX_DOC_BYTES,
                 undo: Callable[[str, str, str | None], None] | None = None) -> None:
        """Create an empty collection; ``undo`` is called with the old JSON before each change."""
        self.name = name
        self.docs: dict[str, str] = {}
        self.indexes = {ix.name: ix for ix in indexes}
        self.entries: dict[str, dict] = {ix.name: {} for ix in indexes}
        self.max_bytes = max_bytes
        self.undo = undo

    def _keys(self, ix: Index, doc: dict) -> list[tuple]:
        return [(v, ix.sort(doc)) for v in dict.fromkeys(_get_path(doc, ix.field)) if v is not None]

    def _index(self, doc: dict, add: bool) -> None:
        for ix in self.indexes.values():
            for value, sortkey in self._keys(ix, doc):
                lst = self.entries[ix.name].setdefault(value, [])
                item = (sortkey, doc["_id"])
                if add:
                    bisect.insort(lst, item)
                else:
                    lst.pop(bisect.bisect_left(lst, item))

    def _check_unique(self, doc: dict) -> None:
        for ix in self.indexes.values():
            if ix.unique:
                for value, _ in self._keys(ix, doc):
                    if any(i != doc["_id"] for _, i in self.entries[ix.name].get(value, [])):
                        raise DuplicateKey(f"{self.name}.{ix.name} already has {value!r}")

    def _store(self, doc: dict, old: dict | None) -> None:
        text = json.dumps(doc, sort_keys=True, separators=(",", ":"))
        if len(text) > self.max_bytes:
            raise DocumentTooLarge(f"{self.name}/{doc['_id']} would be {len(text):,} bytes "
                                   f"(limit {self.max_bytes:,})")
        self._check_unique(doc)
        if self.undo is not None:
            self.undo(self.name, doc["_id"], None if old is None else self.docs[doc["_id"]])
        if old is not None:
            self._index(old, add=False)
        self.docs[doc["_id"]] = text
        self._index(doc, add=True)

    def insert(self, doc: dict) -> None:
        """Insert; the ``_id`` and every unique index must be free."""
        if doc["_id"] in self.docs:
            raise DuplicateKey(f"{self.name} already has _id {doc['_id']!r}")
        self._store(doc, None)

    def get(self, _id: str) -> dict | None:
        """A copy of the document, or ``None``."""
        text = self.docs.get(_id)
        return None if text is None else json.loads(text)

    def replace(self, doc: dict) -> None:
        """Write a whole document back (used by the lazy migration)."""
        self._store(doc, self.get(doc["_id"]))

    def find(self, index: str, value, limit: int | None = None, descending: bool = False) -> list[dict]:
        """Documents whose ``index`` field equals ``value``, in index order."""
        lst = self.entries[index].get(value, [])
        ids = [i for _, i in (reversed(lst) if descending else lst)]
        return [self.get(i) for i in ids[:limit]]

    def update(self, _id: str, update: dict, cond: dict | None = None) -> dict | None:
        """Atomic update of one document; ``None`` if missing or the condition failed.

        ``update`` supports ``$inc``, ``$set`` and ``$push`` with ``$each``, ``$sort``
        (on one field, -1 = descending) and ``$slice`` (keep the first n). ``cond``
        maps a field to ``("$gte", n)`` or ``("$eq", v)``: a compare-and-set.
        """
        doc = self.get(_id)
        if doc is None:
            return None
        for field, (op, v) in (cond or {}).items():
            have = doc.get(field)
            if (op == "$gte" and not (have is not None and have >= v)) or (op == "$eq" and have != v):
                return None
        old = json.loads(self.docs[_id])
        for field, by in update.get("$inc", {}).items():
            target, key = _parent(doc, field)
            target[key] = target.get(key, 0) + by
        for field, v in update.get("$set", {}).items():
            target, key = _parent(doc, field)
            target[key] = v
        for field, spec in update.get("$push", {}).items():
            arr = doc.setdefault(field, []) + list(spec["$each"])
            if "$sort" in spec:
                (skey, direction), = spec["$sort"].items()
                arr.sort(key=lambda x: (x[skey], x.get("review_id", "")), reverse=direction < 0)
            if "$slice" in spec:
                arr = arr[:spec["$slice"]]
            doc[field] = arr
        self._store(doc, old)
        return doc

    def delete(self, _id: str) -> None:
        """Remove a document (used to undo an insert)."""
        doc = self.get(_id)
        if doc is not None:
            if self.undo is not None:
                self.undo(self.name, _id, self.docs[_id])
            self._index(doc, add=False)
            del self.docs[_id]

    def scan(self) -> list[dict]:
        """Every document (a collection scan)."""
        return [json.loads(t) for t in self.docs.values()]


def _parent(doc: dict, path: str) -> tuple[dict, str]:
    parts = path.split(".")
    for p in parts[:-1]:
        doc = doc.setdefault(p, {})
    return doc, parts[-1]


class DocumentStore:
    """The document model: orders with line snapshots, products with computed fields."""

    name = "document"

    def __init__(self, transactions: bool = True, max_doc_bytes: int = MAX_DOC_BYTES,
                 fail: FailureInjector | None = None) -> None:
        """``transactions=False`` places orders with single-document writes and compensation only."""
        self.transactions = transactions
        self.fail = fail or FailureInjector()
        self.lock = threading.RLock()
        self._undo_log: list[tuple[str, str, str | None]] | None = None
        hook = self._record_undo
        self.users = Collection("users", (), max_doc_bytes, hook)
        self.products = Collection("products", (
            Index("by_category", "category", lambda d: (-d["units_sold"], d["_id"])),), max_doc_bytes, hook)
        self.orders = Collection("orders", (
            Index("by_user", "user_id", lambda d: (d["created_ms"], d["_id"])),
            Index("by_product", "lines.product_id"),
            Index("by_idempotency_key", "idempotency_key", unique=True)), max_doc_bytes, hook)
        self.reviews = Collection("reviews", (
            Index("by_product", "product_id", lambda d: (d["created_ms"], d["_id"])),), max_doc_bytes, hook)
        self.collections = {c.name: c for c in (self.users, self.products, self.orders, self.reviews)}
        self.schema_version = 1
        self.migrated = 0

    # -- transactions: an undo log of the old JSON of every document changed ------
    def _record_undo(self, coll: str, _id: str, old: str | None) -> None:
        if self._undo_log is not None:
            self._undo_log.append((coll, _id, old))

    def _abort(self) -> None:
        log, self._undo_log = self._undo_log or [], None
        for coll, _id, old in reversed(log):
            c = self.collections[coll]
            if c.get(_id) is not None:
                c._index(c.get(_id), add=False)
                del c.docs[_id]
            if old is not None:
                c.docs[_id] = old
                c._index(json.loads(old), add=True)

    # -- loading --------------------------------------------------------------
    def load(self, ds: Dataset) -> None:
        """Build the documents: snapshots, computed fields and the newest-reviews subset."""
        with self.lock:
            prod = {p.product_id: p for p in ds.products}
            sold: dict[str, int] = {}
            for o in ds.orders:
                for ln in o.lines:
                    sold[ln.product_id] = sold.get(ln.product_id, 0) + ln.qty
            by_product: dict[str, list] = {}
            for r in ds.reviews:
                by_product.setdefault(r.product_id, []).append(r)
            for u in ds.users:
                self.users.insert({"_id": u.user_id, "name": u.name, "email": u.email, "city": u.city})
            for p in ds.products:
                revs = by_product.get(p.product_id, [])
                recent = sorted(revs, key=lambda r: (r.created_ms, r.review_id), reverse=True)[:PAGE_REVIEWS]
                self.products.insert({
                    "_id": p.product_id, "name": p.name, "category": p.category, "price_cents": p.price_cents,
                    "stock": p.stock, "units_sold": sold.get(p.product_id, 0),
                    "rating": {"sum": sum(r.rating for r in revs), "count": len(revs)},
                    "recent_reviews": [_review_doc(r.review_id, r.user_id, r.rating, r.created_ms) for r in recent],
                    "schema_version": 1})
            for o in ds.orders:
                self.orders.insert(_order_doc(o.order_id, o.user_id, o.created_ms, None, [
                    (ln.product_id, prod[ln.product_id].name, prod[ln.product_id].category, ln.qty,
                     ln.unit_price_cents) for ln in o.lines]))
            for r in ds.reviews:
                self.reviews.insert({"_id": r.review_id, "product_id": r.product_id, "user_id": r.user_id,
                                     "rating": r.rating, "created_ms": r.created_ms})

    # -- 1. order history -------------------------------------------------------
    def order_history(self, user_id: str, limit: int = HISTORY_LIMIT) -> tuple[list[dict], Cost]:
        """One indexed query; the lines and product names are inside each order."""
        cost = Cost(self.name, "order_history")
        with self.lock:
            cost.trip()
            docs = self.orders.find("by_user", user_id, limit, descending=True)
        cost.read(f"u:{user_id}", len(docs))
        return [order_view(d["_id"], d["created_ms"], d["total_cents"],
                           [line_view(ln["product_id"], ln["name"], ln["qty"], ln["unit_price_cents"])
                            for ln in d["lines"]]) for d in docs], cost

    # -- 2. product page --------------------------------------------------------
    def product_page(self, product_id: str, reviews: int = PAGE_REVIEWS) -> tuple[dict, Cost]:
        """One document read: rating summary and newest reviews are embedded."""
        cost = Cost(self.name, "product_page")
        with self.lock:
            cost.trip()
            d = self._read_product(product_id, cost)
            if d is None:
                raise NotFound(product_id)
            recent = d["recent_reviews"]
            if reviews > len(recent) and d["rating"]["count"] > len(recent):
                cost.trip()  # the subset is too small for this page: read the reviews collection
                recent = [_review_doc(r["_id"], r["user_id"], r["rating"], r["created_ms"])
                          for r in self.reviews.find("by_product", product_id, reviews, descending=True)]
                cost.read(f"rv:{product_id}", len(recent))
        return {"product_id": product_id, "name": d["name"], "category": d["category"],
                "price_cents": d["price_cents"], "stock": d["stock"],
                "rating_avg": rating_avg(d["rating"]["sum"], d["rating"]["count"]),
                "review_count": d["rating"]["count"],
                "reviews": [review_view(r["review_id"], r["user_id"], r["rating"], r["created_ms"])
                            for r in recent[:reviews]]}, cost

    def _read_product(self, product_id: str, cost: Cost) -> dict | None:
        d = self.products.get(product_id)
        if d is not None:
            cost.read(f"pr:{product_id}")
            if d.get("schema_version", 1) < self.schema_version:
                d = self._migrate(d)
                cost.write(f"pr:{product_id}")
        return d

    # -- 3. top sellers ---------------------------------------------------------
    def top_sellers(self, category: str, n: int = TOP_N) -> tuple[list[dict], Cost]:
        """An index scan on (category, units_sold): the count was kept up to date by every order."""
        cost = Cost(self.name, "top_sellers", scatter=True)
        with self.lock:
            cost.trip()
            docs = [d for d in self.products.find("by_category", category, n) if d["units_sold"] > 0]
        for d in docs:
            cost.read(f"pr:{d['_id']}")
        return [{"product_id": d["_id"], "name": d["name"], "units": d["units_sold"]} for d in docs], cost

    # -- 4. place order ---------------------------------------------------------
    def place_order(self, user_id: str, items: list[tuple[str, int]], order_id: str, now_ms: int,
                    idempotency_key: str | None = None) -> tuple[dict, Cost]:
        """Conditional ``$inc`` on each product, then one order document with its lines.

        Each step is atomic on its own document. With ``transactions=True`` the
        steps run in a multi-document transaction (all or nothing, one extra
        round trip to commit, writes cost double). Without it a failed line is
        compensated, but a crash between the steps leaves stock taken and no order.
        """
        items = check_items(items)
        cost = Cost(self.name, "place_order")
        u = f"u:{user_id}"
        with self.lock:
            if idempotency_key is not None:
                cost.trip()
                cost.read(u)
                found = self.orders.find("by_idempotency_key", _user_key(user_id, idempotency_key), 1)
                if found:
                    return first_order(found[0]["_id"], found[0]["total_cents"], found[0]["request_hash"], items), cost
            cost.trip(2, parallel=True)  # the user and the products ($in), sent together
            cost.read(u)
            if self.users.get(user_id) is None:
                raise NotFound(user_id)
            prods = {}
            for pid, _ in items:
                d = self.products.get(pid)
                if d is None:
                    raise NotFound(pid)
                cost.read(f"pr:{pid}")
                prods[pid] = d
            if self.transactions:
                self._undo_log = []
                cost.txn = True  # the writes from here on are inside a multi-document transaction
            done: list[tuple[str, int]] = []
            try:
                for pid, qty in items:
                    cost.trip()
                    cost.read(f"pr:{pid}")
                    if self.products.update(pid, {"$inc": {"stock": -qty, "units_sold": qty}},
                                            {"stock": ("$gte", qty)}) is None:
                        raise OutOfStock(pid)
                    cost.write(f"pr:{pid}")
                    done.append((pid, qty))
                    self.fail.tick()
                lines = [(pid, prods[pid]["name"], prods[pid]["category"], qty, prods[pid]["price_cents"])
                         for pid, qty in items]
                doc = _order_doc(order_id, user_id, now_ms, idempotency_key, lines, request_hash(items))
                cost.trip()
                self.orders.insert(doc)
                cost.write(u)
                self.fail.tick()
                if self.transactions:
                    cost.trip()  # commitTransaction
                    self._undo_log = None
            except BaseException as exc:  # also an order document over the size limit
                if self.transactions:
                    self._abort()  # the server also aborts a transaction whose client went away
                elif not isinstance(exc, InjectedCrash):  # a crashed client cannot compensate
                    for pid, qty in done:  # compensate the lines already taken
                        cost.trip()
                        self.products.update(pid, {"$inc": {"stock": qty, "units_sold": -qty}})
                        cost.write(f"pr:{pid}")
                raise
        return {"order_id": order_id, "total_cents": doc["total_cents"], "duplicate": False}, cost

    # -- 5. add review ----------------------------------------------------------
    def add_review(self, review_id: str, user_id: str, product_id: str, rating: int,
                   now_ms: int) -> tuple[dict, Cost]:
        """Insert the review and update the product's summary and subset, in one transaction.

        With ``transactions=False`` a crash between the two writes leaves a review
        that the product's rating and count never include.
        """
        cost = Cost(self.name, "add_review")
        with self.lock:
            cost.trip(2, parallel=True)  # the user and the product, sent together
            if self.users.get(user_id) is None or self.products.get(product_id) is None:
                raise NotFound(f"{user_id} or {product_id}")
            cost.read(f"u:{user_id}")
            cost.read(f"pr:{product_id}")
            if self.transactions:
                self._undo_log = []
                cost.txn = True
            inserted = False
            try:
                cost.trip()
                self.reviews.insert({"_id": review_id, "product_id": product_id, "user_id": user_id,
                                     "rating": rating, "created_ms": now_ms})
                inserted = True
                cost.write(f"rv:{product_id}")
                self.fail.tick()
                cost.trip()
                d = self.products.update(product_id, {
                    "$inc": {"rating.sum": rating, "rating.count": 1},
                    "$push": {"recent_reviews": {"$each": [_review_doc(review_id, user_id, rating, now_ms)],
                                                 "$sort": {"created_ms": -1}, "$slice": PAGE_REVIEWS}}})
                cost.read(f"pr:{product_id}")
                cost.write(f"pr:{product_id}")
                self.fail.tick()
                if self.transactions:
                    cost.trip()  # commitTransaction
                    self._undo_log = None
            except BaseException as exc:
                if self.transactions:
                    self._abort()
                elif inserted and not isinstance(exc, InjectedCrash):
                    self.reviews.delete(review_id)  # compensate: the summary was refused
                raise
        return {"review_id": review_id, "product_id": product_id,
                "rating_avg": rating_avg(d["rating"]["sum"], d["rating"]["count"]),
                "review_count": d["rating"]["count"]}, cost

    # -- 6. also bought ---------------------------------------------------------
    def also_bought(self, product_id: str, n: int = TOP_N) -> tuple[list[dict], Cost]:
        """Orders containing X (multikey index), then every order of those buyers ($in)."""
        cost = Cost(self.name, "also_bought", scatter=True)
        with self.lock:
            cost.trip()
            with_x = self.orders.find("by_product", product_id)
            buyers = sorted({d["user_id"] for d in with_x})
            for d in with_x:
                cost.read(f"u:{d['user_id']}")
            cost.trip()
            counts: dict[str, set] = {}
            names: dict[str, str] = {}
            for uid in buyers:
                docs = self.orders.find("by_user", uid)
                cost.read(f"u:{uid}", len(docs))
                for d in docs:
                    for ln in d["lines"]:
                        if ln["product_id"] != product_id:
                            counts.setdefault(ln["product_id"], set()).add(uid)
                            names[ln["product_id"]] = ln["name"]
        return top({p: len(s) for p, s in counts.items()}, names, n, "buyers"), cost

    # -- 7. report --------------------------------------------------------------
    def revenue_report(self) -> tuple[list[dict], Cost]:
        """A collection scan; the category is in each line's snapshot, so there is no join."""
        cost = Cost(self.name, "revenue_report", scatter=True)
        acc: dict[tuple[str, int], list[int]] = {}
        with self.lock:
            cost.trip()
            for d in self.orders.scan():
                cost.read(f"u:{d['user_id']}")
                for ln in d["lines"]:
                    a = acc.setdefault((ln["category"], month_of(d["created_ms"])), [0, 0])
                    a[0] += ln["qty"] * ln["unit_price_cents"]
                    a[1] += ln["qty"]
        return [{"category": c, "month": m, "revenue_cents": r, "units": q}
                for (c, m), (r, q) in sorted(acc.items())], cost

    # -- schema changes and helpers ---------------------------------------------
    def start_migration(self) -> None:
        """Schema version 2 adds ``"currency": "EUR"`` to products, lazily: a document is
        rewritten the next time it is read, so code must handle both versions until a backfill."""
        self.schema_version = 2

    def _migrate(self, d: dict) -> dict:
        d = dict(d, currency="EUR", schema_version=2)
        self.products.replace(d)
        self.migrated += 1
        return d

    def rename_product(self, product_id: str, name: str) -> Cost:
        """The product document changes; order snapshots keep the name that was bought."""
        cost = Cost(self.name, "rename_product")
        with self.lock:
            cost.trip()
            if self.products.update(product_id, {"$set": {"name": name}}) is not None:
                cost.read(f"pr:{product_id}")
                cost.write(f"pr:{product_id}")
        return cost

    def stock(self, product_id: str) -> int:
        """Current stock (for tests and examples)."""
        with self.lock:
            return self.products.get(product_id)["stock"]

    def largest_document(self) -> tuple[str, int]:
        """``(collection/_id, bytes)`` of the largest stored document."""
        with self.lock:
            best = ("", 0)
            for c in self.collections.values():
                for _id, text in c.docs.items():
                    if len(text) > best[1]:
                        best = (f"{c.name}/{_id}", len(text))
            return best

    def counts(self) -> dict[str, int]:
        """Documents per collection."""
        with self.lock:
            return {name: len(c.docs) for name, c in self.collections.items()}


def _review_doc(review_id: str, user_id: str, rating: int, created_ms: int) -> dict:
    return {"review_id": review_id, "user_id": user_id, "rating": rating, "created_ms": created_ms}


def _user_key(user_id: str, idempotency_key: str) -> str:
    """The value of the unique index: a key belongs to its user (a compound index on both fields in MongoDB)."""
    return f"{user_id}#{idempotency_key}"


def _order_doc(order_id: str, user_id: str, created_ms: int, idempotency_key: str | None,
               lines: list[tuple[str, str, str, int, int]], req_hash: str | None = None) -> dict:
    doc = {"_id": order_id, "user_id": user_id, "created_ms": created_ms,
           "total_cents": sum(q * p for _, _, _, q, p in lines),
           "lines": [{"product_id": pid, "name": nm, "category": cat, "qty": q, "unit_price_cents": p}
                     for pid, nm, cat, q, p in lines]}
    if idempotency_key is not None:
        doc["idempotency_key"] = _user_key(user_id, idempotency_key)
        doc["request_hash"] = req_hash
    return doc

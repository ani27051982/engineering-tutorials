"""Model 4: a property graph with index-free adjacency (Neo4j style), in memory.

Nodes have a label and properties; every node keeps its outgoing and
incoming relationships, so following a relationship costs one step per
relationship, however big the graph is. That is what a graph is for:

``(:User)-[:PLACED]->(:Order)-[:CONTAINS {qty, price}]->(:Product)-[:IN]->(:Category)``
``(:User)-[:REVIEWED {rating, at}]->(:Product)``

"Customers who bought X also bought Y" is a four-hop traversal from X:
X <-CONTAINS- orders <-PLACED- buyers -PLACED-> orders -CONTAINS-> Y. The
cost is the nodes and relationships walked, not the size of the tables, and
the query reads like the question. Aggregates over everything (top sellers,
the revenue report) are the opposite: they walk every relationship of their
kind, and a graph has no shortcut for that.

Writes run in an ACID transaction with an undo log (as Neo4j's do). A
relationship is stored at both of its nodes, so writing one touches two
records, and on a partitioned graph those two records are often on two
machines (the cross-partition hop that makes distributed graphs hard).

Routing key: ``n:<node id>`` of the node whose adjacency is read or written.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Callable

from sqlnosql.cost import Cost, FailureInjector, NotFound, OutOfStock
from sqlnosql.domain import Dataset
from sqlnosql.models.base import (HISTORY_LIMIT, PAGE_REVIEWS, TOP_N, check_items, first_order, line_view,
                                  month_of, order_view, rating_avg, request_hash, review_view, top)


class Graph:
    """Nodes with labels and properties; relationships kept at both ends."""

    def __init__(self) -> None:
        """An empty graph."""
        self.label: dict[str, str] = {}
        self.props: dict[str, dict] = {}
        self.out: dict[str, dict[str, list[tuple[str, dict]]]] = {}
        self.inc: dict[str, dict[str, list[tuple[str, dict]]]] = {}
        self.by_label: dict[str, set[str]] = {}
        self.undo: list[Callable[[], None]] | None = None

    def add_node(self, nid: str, label: str, **props) -> None:
        """Create a node."""
        if nid in self.label:
            raise ValueError(f"node {nid} exists")
        self.label[nid], self.props[nid] = label, dict(props)
        self.out[nid], self.inc[nid] = {}, {}
        self.by_label.setdefault(label, set()).add(nid)
        if self.undo is not None:
            self.undo.append(lambda: self._drop_node(nid))

    def _drop_node(self, nid: str) -> None:
        self.by_label[self.label.pop(nid)].discard(nid)
        del self.props[nid], self.out[nid], self.inc[nid]

    def relate(self, src: str, rel: str, dst: str, **props) -> None:
        """Create ``(src)-[rel]->(dst)``, recorded at both nodes."""
        self.out[src].setdefault(rel, []).append((dst, props))
        self.inc[dst].setdefault(rel, []).append((src, props))
        if self.undo is not None:
            self.undo.append(lambda: (self.out[src][rel].pop(), self.inc[dst][rel].pop()))

    def set(self, nid: str, **props) -> None:
        """Change properties of a node."""
        old = dict(self.props[nid])
        self.props[nid].update(props)
        if self.undo is not None:
            self.undo.append(lambda: self.props.__setitem__(nid, old))

    def outgoing(self, nid: str, rel: str) -> list[tuple[str, dict]]:
        """Relationships of type ``rel`` leaving ``nid``."""
        return self.out.get(nid, {}).get(rel, [])

    def incoming(self, nid: str, rel: str) -> list[tuple[str, dict]]:
        """Relationships of type ``rel`` arriving at ``nid``."""
        return self.inc.get(nid, {}).get(rel, [])


def _n(nid: str) -> str:
    return f"n:{nid}"


class GraphStore:
    """The graph model of the shop."""

    name = "graph"

    def __init__(self, fail: FailureInjector | None = None) -> None:
        """An empty graph; ``fail`` can crash a transaction half way."""
        self.g = Graph()
        self.idempotency: dict[tuple[str, str], str] = {}  # unique index on the user and Order.idempotency_key
        self.fail = fail or FailureInjector()
        self.lock = threading.RLock()

    # -- loading --------------------------------------------------------------
    def load(self, ds: Dataset) -> None:
        """Nodes for users, categories, products and orders; relationships for the rest."""
        g = self.g
        with self.lock:
            for u in ds.users:
                g.add_node(u.user_id, "User", name=u.name, email=u.email, city=u.city)
            for c in sorted({p.category for p in ds.products}):
                g.add_node(f"cat:{c}", "Category", name=c)
            for p in ds.products:
                g.add_node(p.product_id, "Product", name=p.name, price_cents=p.price_cents, stock=p.stock)
                g.relate(p.product_id, "IN", f"cat:{p.category}")
            for o in ds.orders:
                g.add_node(o.order_id, "Order", created_ms=o.created_ms, total_cents=o.total_cents)
                g.relate(o.user_id, "PLACED", o.order_id)
                for i, ln in enumerate(o.lines):
                    g.relate(o.order_id, "CONTAINS", ln.product_id, line_no=i, qty=ln.qty,
                             unit_price_cents=ln.unit_price_cents)
            for r in ds.reviews:
                g.relate(r.user_id, "REVIEWED", r.product_id, review_id=r.review_id, rating=r.rating,
                         created_ms=r.created_ms)

    def _tx(self, body: Callable[[], dict]) -> dict:
        """Run ``body`` as one ACID transaction: on any error every change is undone."""
        self.g.undo = []
        try:
            out = body()
        except BaseException:
            for step in reversed(self.g.undo):
                step()
            raise
        finally:
            self.g.undo = None
        return out

    # -- 1. order history -------------------------------------------------------
    def order_history(self, user_id: str, limit: int = HISTORY_LIMIT) -> tuple[list[dict], Cost]:
        """MATCH (u)-[:PLACED]->(o)-[:CONTAINS]->(p): every PLACED edge is read to sort by time."""
        cost = Cost(self.name, "order_history")
        g = self.g
        with self.lock:
            cost.trip()
            placed = g.outgoing(user_id, "PLACED")
            cost.read(_n(user_id), len(placed))
            newest = sorted(((g.props[o]["created_ms"], o) for o, _ in placed), reverse=True)[:limit]
            out = []
            for created, oid in newest:
                cost.read(_n(oid))
                lines = []
                for pid, rel in sorted(g.outgoing(oid, "CONTAINS"), key=lambda e: e[1]["line_no"]):
                    cost.read(_n(oid))
                    cost.read(_n(pid))
                    lines.append(line_view(pid, g.props[pid]["name"], rel["qty"], rel["unit_price_cents"]))
                out.append(order_view(oid, created, g.props[oid]["total_cents"], lines))
        return out, cost

    # -- 2. product page --------------------------------------------------------
    def product_page(self, product_id: str, reviews: int = PAGE_REVIEWS) -> tuple[dict, Cost]:
        """The product node and every incoming REVIEWED relationship (count, sum, newest)."""
        cost = Cost(self.name, "product_page")
        g = self.g
        with self.lock:
            cost.trip()
            if g.label.get(product_id) != "Product":
                raise NotFound(product_id)
            p = g.props[product_id]
            cat = g.outgoing(product_id, "IN")[0][0]
            revs = g.incoming(product_id, "REVIEWED")
            cost.read(_n(product_id), 2 + len(revs))
            newest = sorted(revs, key=lambda e: (e[1]["created_ms"], e[1]["review_id"]), reverse=True)[:reviews]
            return {"product_id": product_id, "name": p["name"], "category": g.props[cat]["name"],
                    "price_cents": p["price_cents"], "stock": p["stock"],
                    "rating_avg": rating_avg(sum(r["rating"] for _, r in revs), len(revs)),
                    "review_count": len(revs),
                    "reviews": [review_view(r["review_id"], u, r["rating"], r["created_ms"]) for u, r in newest]}, cost

    # -- 3. top sellers ---------------------------------------------------------
    def top_sellers(self, category: str, n: int = TOP_N) -> tuple[list[dict], Cost]:
        """(c)<-[:IN]-(p)<-[:CONTAINS]-(): walk every order line of the category's products."""
        cost = Cost(self.name, "top_sellers")
        g = self.g
        units: dict[str, int] = {}
        names: dict[str, str] = {}
        with self.lock:
            cost.trip()
            products = g.incoming(f"cat:{category}", "IN")
            cost.read(_n(f"cat:{category}"), len(products))
            for pid, _ in products:
                lines = g.incoming(pid, "CONTAINS")
                cost.read(_n(pid), 1 + len(lines))
                if lines:
                    units[pid] = sum(rel["qty"] for _, rel in lines)
                    names[pid] = g.props[pid]["name"]
        return top(units, names, n, "units"), cost

    # -- 4. place order ---------------------------------------------------------
    def place_order(self, user_id: str, items: list[tuple[str, int]], order_id: str, now_ms: int,
                    idempotency_key: str | None = None) -> tuple[dict, Cost]:
        """One transaction: check and lower stock, create the order and its relationships."""
        items = check_items(items)
        cost = Cost(self.name, "place_order")
        g = self.g
        with self.lock:
            cost.trip()
            if idempotency_key is not None:
                cost.read(_n(user_id))
                oid = self.idempotency.get((user_id, idempotency_key))
                if oid is not None:
                    return first_order(oid, g.props[oid]["total_cents"], g.props[oid]["request_hash"], items), cost
            cost.read(_n(user_id))
            if g.label.get(user_id) != "User":
                raise NotFound(user_id)
            for pid, _ in items:
                if g.label.get(pid) != "Product":
                    raise NotFound(pid)
                cost.read(_n(pid))

            def body() -> dict:
                total = 0
                for pid, qty in items:
                    if g.props[pid]["stock"] < qty:
                        raise OutOfStock(pid)
                    g.set(pid, stock=g.props[pid]["stock"] - qty)
                    cost.write(_n(pid))
                    self.fail.tick()
                    total += qty * g.props[pid]["price_cents"]
                g.add_node(order_id, "Order", created_ms=now_ms, total_cents=total,
                           idempotency_key=idempotency_key, request_hash=request_hash(items))
                g.relate(user_id, "PLACED", order_id)
                cost.write(_n(order_id), 2)
                cost.write(_n(user_id))
                self.fail.tick()
                for i, (pid, qty) in enumerate(items):
                    g.relate(order_id, "CONTAINS", pid, line_no=i, qty=qty, unit_price_cents=g.props[pid]["price_cents"])
                    cost.write(_n(order_id))
                    cost.write(_n(pid))
                if idempotency_key is not None:
                    self.idempotency[(user_id, idempotency_key)] = order_id
                return {"order_id": order_id, "total_cents": total, "duplicate": False}

            return self._tx(body), cost

    # -- 5. add review ----------------------------------------------------------
    def add_review(self, review_id: str, user_id: str, product_id: str, rating: int,
                   now_ms: int) -> tuple[dict, Cost]:
        """CREATE (u)-[:REVIEWED]->(p), then walk every REVIEWED relationship of the product for the average."""
        cost = Cost(self.name, "add_review")
        g = self.g
        with self.lock:
            cost.trip()
            if g.label.get(user_id) != "User" or g.label.get(product_id) != "Product":
                raise NotFound(f"{user_id} or {product_id}")
            cost.read(_n(user_id))
            cost.read(_n(product_id))
            self._tx(lambda: g.relate(user_id, "REVIEWED", product_id, review_id=review_id, rating=rating,
                                      created_ms=now_ms) or {})
            cost.write(_n(user_id))
            cost.write(_n(product_id))
            revs = g.incoming(product_id, "REVIEWED")
            cost.read(_n(product_id), len(revs))
        return {"review_id": review_id, "product_id": product_id,
                "rating_avg": rating_avg(sum(r["rating"] for _, r in revs), len(revs)),
                "review_count": len(revs)}, cost

    # -- 6. also bought ---------------------------------------------------------
    def also_bought(self, product_id: str, n: int = TOP_N) -> tuple[list[dict], Cost]:
        """(x)<-[:CONTAINS]-()<-[:PLACED]-(b)-[:PLACED]->()-[:CONTAINS]->(y): four hops from X."""
        cost = Cost(self.name, "also_bought")
        g = self.g
        with self.lock:
            cost.trip()
            orders_x = g.incoming(product_id, "CONTAINS")
            cost.read(_n(product_id), len(orders_x))
            buyers: set[str] = set()
            for oid, _ in orders_x:
                cost.read(_n(oid))
                buyers.add(g.incoming(oid, "PLACED")[0][0])
            counts: dict[str, set] = {}
            for uid in sorted(buyers):
                placed = g.outgoing(uid, "PLACED")
                cost.read(_n(uid), len(placed))
                for oid, _ in placed:
                    lines = g.outgoing(oid, "CONTAINS")
                    cost.read(_n(oid), len(lines))
                    for pid, _ in lines:
                        if pid != product_id:
                            counts.setdefault(pid, set()).add(uid)
            names = {}
            for pid in counts:
                cost.read(_n(pid))
                names[pid] = g.props[pid]["name"]
        return top({p: len(s) for p, s in counts.items()}, names, n, "buyers"), cost

    # -- 7. report --------------------------------------------------------------
    def revenue_report(self) -> tuple[list[dict], Cost]:
        """MATCH (o:Order)-[:CONTAINS]->(p)-[:IN]->(c): a label scan of every order."""
        cost = Cost(self.name, "revenue_report", scatter=True)
        g = self.g
        acc: dict[tuple[str, int], list[int]] = {}
        with self.lock:
            cost.trip()
            for oid in sorted(g.by_label.get("Order", ())):
                month = month_of(g.props[oid]["created_ms"])
                lines = g.outgoing(oid, "CONTAINS")
                cost.read(_n(oid), 1 + len(lines))
                for pid, rel in lines:
                    cost.read(_n(pid))
                    cat = g.props[g.outgoing(pid, "IN")[0][0]]["name"]
                    a = acc.setdefault((cat, month), [0, 0])
                    a[0] += rel["qty"] * rel["unit_price_cents"]
                    a[1] += rel["qty"]
        return [{"category": c, "month": m, "revenue_cents": r, "units": q}
                for (c, m), (r, q) in sorted(acc.items())], cost

    # -- helpers ----------------------------------------------------------------
    def rename_product(self, product_id: str, name: str) -> Cost:
        """One node property; every traversal sees it (like the SQL join)."""
        cost = Cost(self.name, "rename_product")
        with self.lock:
            cost.trip()
            self.g.set(product_id, name=name)
            cost.read(_n(product_id))
            cost.write(_n(product_id))
        return cost

    def stock(self, product_id: str) -> int:
        """Current stock (for tests and examples)."""
        with self.lock:
            return self.g.props[product_id]["stock"]

    def counts(self) -> dict[str, int]:
        """Nodes per label and relationships per type."""
        with self.lock:
            out = {f"nodes_{lbl.lower()}": len(ids) for lbl, ids in sorted(self.g.by_label.items())}
            rels: dict[str, int] = {}
            for adj in self.g.out.values():
                for rel, edges in adj.items():
                    rels[rel] = rels.get(rel, 0) + len(edges)
            out.update({f"rels_{k.lower()}": v for k, v in sorted(rels.items())})
            return out

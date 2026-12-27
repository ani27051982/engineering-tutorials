"""The five worked examples. Each returns plain JSON-able data (the golden files).

1. :func:`access_patterns`: every page on every model, with round trips, items
   read and written, and whether all four gave the same answer.
2. :func:`consistency`: an ACID transaction, single-document atomicity, a GSI
   read that misses a fresh write, conditional writes against overselling and
   lost updates.
3. :func:`scaling`: sharded SQL (single-shard, scatter-gather, two-phase
   commit), rebalancing, a hot partition and write sharding, document size.
4. :func:`schema_changes`: adding a field, renaming a product, an ad-hoc query.
5. :func:`failures`: retries with idempotency keys, a coordinator crash, a slow shard.

Everything runs on the seeded dataset and a virtual clock, so the output is
the same on every machine.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import functools
import json
import random

from sqlnosql.clock import FakeClock
from sqlnosql.cost import ConditionFailed, Cost, DocumentTooLarge, FailureInjector, InjectedCrash, OutOfStock
from sqlnosql.domain import CATEGORIES, DAY_MS, DAYS, LIMITED_STOCK, Dataset, Zipf, generate, product_id, user_id
from sqlnosql.models import MODELS, build
from sqlnosql.models.document import MAX_DOC_BYTES, Collection, DocumentStore, doc_size
from sqlnosql.models.graph import GraphStore
from sqlnosql.models.sql import SqlStore
from sqlnosql.models.wide import Table, WideStore
from sqlnosql.partitioning import HashRing, Router, WriteLimiter, mod_moved_share, moved_share, node_names
from sqlnosql.simulation import PARTITION_WRITE_LIMIT
from sqlnosql.sharded_sql import CoordinatorCrash, ShardBlocked, ShardedSql, ShardTimeout

#: "Now" for every example: the day after the dataset ends.
NOW_MS = DAYS * DAY_MS

HEAVY_USER, TYPICAL_USER = "u0000", "u0054"
BEST_SELLER, TYPICAL_PRODUCT = "p0000", "p0058"
LIMITED = "p0039"  # starts with LIMITED_STOCK units


@functools.lru_cache(maxsize=1)
def dataset() -> Dataset:
    """The seeded dataset every example uses."""
    return generate()


def fresh(model: str, clock: FakeClock | None = None, **kw):
    """A new store of ``model`` loaded with the dataset."""
    store = build(model, clock=clock or FakeClock(NOW_MS), **kw)
    store.load(dataset())
    return store


def _cost(c: Cost) -> dict:
    return {"round_trips": c.round_trips, "serial": c.serial, "reads": c.reads, "writes": c.writes,
            "two_phase_write": c.txn, "scatter": c.scatter, "model_latency_ms": c.latency_ms()}


def _canon(x) -> str:
    return json.dumps(x, sort_keys=True)


# ---------------------------------------------------------------------------
# 1. access patterns
# ---------------------------------------------------------------------------
READ_CASES = (
    ("order history, heavy user", "order_history", (HEAVY_USER,)),
    ("order history, typical user", "order_history", (TYPICAL_USER,)),
    ("product page, best seller", "product_page", (BEST_SELLER,)),
    ("product page, typical product", "product_page", (TYPICAL_PRODUCT,)),
    ("top sellers in a category", "top_sellers", ("books",)),
    ("customers also bought (best seller)", "also_bought", (BEST_SELLER,)),
    ("customers also bought (typical)", "also_bought", (TYPICAL_PRODUCT,)),
    ("revenue by category and month", "revenue_report", ()),
)


def access_patterns() -> dict:
    """Every access pattern on every model: the counts behind "easy" and "painful"."""
    clock = FakeClock(NOW_MS)
    stores = {m: fresh(m, clock) for m in MODELS}
    cases = []
    for label, op, args in READ_CASES:
        answers, costs = {}, {}
        for m, s in stores.items():
            answers[m], c = getattr(s, op)(*args)
            costs[m] = _cost(c)
        cases.append({"case": label, "op": op, "args": list(args), "models": costs,
                      "same_answer": len({_canon(a) for a in answers.values()}) == 1})
    writes = (
        ("place an order (2 lines)", "place_order",
         (TYPICAL_USER, [(BEST_SELLER, 1), (TYPICAL_PRODUCT, 2)], "n000001", NOW_MS, "key-ex1")),
        ("add a review", "add_review", ("rn00001", TYPICAL_USER, TYPICAL_PRODUCT, 5, NOW_MS)),
    )
    for label, op, args in writes:
        answers, costs = {}, {}
        for m, s in stores.items():
            answers[m], c = getattr(s, op)(*args)
            costs[m] = _cost(c)
        cases.append({"case": label, "op": op, "args": [a if not isinstance(a, list) else [list(x) for x in a]
                                                         for a in args], "models": costs,
                      "same_answer": len({_canon(a) for a in answers.values()}) == 1})
    clock.advance(1_000)  # let the GSI catch up, then check the pages again
    after = {}
    for label, op, args in (("order history after the order", "order_history", (TYPICAL_USER,)),
                            ("product page after the review", "product_page", (TYPICAL_PRODUCT,)),
                            ("top sellers after the order", "top_sellers", ("books",))):
        after[label] = len({_canon(getattr(s, op)(*args)[0]) for s in stores.values()}) == 1
    return {"dataset": dataset().summary(), "cases": cases, "agree_after_writes": after,
            "items_written_per_order": {m: next(c for c in cases if c["op"] == "place_order")["models"][m]["writes"]
                                        for m in MODELS}}


# ---------------------------------------------------------------------------
# 2. consistency
# ---------------------------------------------------------------------------
def consistency() -> dict:
    """Transactions, single-document atomicity, GSI lag, conditional writes, lost updates."""
    out: dict = {}
    # (a) one order whose second line cannot be served, then a crash half way: per model.
    rows = []
    for m in MODELS:
        for variant, kw in (("", {}), (" without transactions", {"transactions": False})):
            if variant and m != "document":
                continue
            fail = FailureInjector()
            s = fresh(m, fail=fail, **kw)
            before = s.stock(BEST_SELLER)
            try:  # the second line asks for more than the limited edition has
                s.place_order(TYPICAL_USER, [(BEST_SELLER, 1), (LIMITED, LIMITED_STOCK + 10)], "n1", NOW_MS)
                result = "accepted"
            except OutOfStock:
                result = "out_of_stock"
            after_oos = s.stock(BEST_SELLER)
            fail.arm(1)  # crash right after the first write
            try:
                s.place_order(TYPICAL_USER, [(BEST_SELLER, 1), (TYPICAL_PRODUCT, 1)], "n2", NOW_MS)
                crash = "no crash"
            except InjectedCrash:
                crash = "crashed"
            after_crash = s.stock(BEST_SELLER)
            history = [o["order_id"] for o in s.order_history(TYPICAL_USER)[0]]
            rows.append({"model": m + variant, "out_of_stock_result": result,
                         "stock_taken_by_rejected_order": before - after_oos,
                         "crash": crash, "stock_taken_by_crashed_order": after_oos - after_crash,
                         "crashed_order_visible": "n2" in history})
    out["all_or_nothing"] = rows

    # (b) GSI lag: a new product's first sale, read from the index at once and after the lag.
    clock = FakeClock(NOW_MS)
    w = fresh("wide", clock, gsi_lag_ms=100.0)
    w.add_product("p9000", "Brand New Lamp 9000", "garden", 2_500, 50)
    w.place_order(TYPICAL_USER, [("p9000", 3)], "n3", NOW_MS)
    reads = []
    for at in (0, 50, 99, 100, 150):
        clock.set(NOW_MS + at)
        listed = [r for r in w.top_sellers("garden", 50)[0] if r["product_id"] == "p9000"]
        reads.append({"ms_after_write": at, "gsi_has_it": bool(listed), "units": listed[0]["units"] if listed else 0,
                      "base_table_stock": w.stock("p9000")})
    out["gsi_lag"] = {"lag_ms": 100.0, "reads": reads}

    # (c) two buyers race for the last unit: a plain write oversells, a conditional write does not.
    race = {}
    for mode in ("read_modify_write", "conditional"):
        t = Table("t")
        t.put({"pk": "PRODUCT#p1", "sk": "~META", "stock": 1})
        seen_a = t.get("PRODUCT#p1", "~META")
        seen_b = t.get("PRODUCT#p1", "~META")  # both read stock = 1 before either writes
        sold = 0
        for seen in (seen_a, seen_b):
            if seen["stock"] < 1:
                continue
            cond = (lambda old, v=seen["stock"]: old["stock"] == v) if mode == "conditional" else None
            try:
                t.put({**seen, "stock": seen["stock"] - 1}, cond)
                sold += 1
            except ConditionFailed:
                pass
        race[mode] = {"units_in_stock": 1, "units_sold": sold, "stock_after": t.get("PRODUCT#p1", "~META")["stock"]}
    out["last_unit_race"] = race

    # (d) lost update: 200 rating updates from two writers that interleave read and write.
    lost = {}
    for mode in ("read_modify_write", "versioned"):
        t = Table("t")
        t.put({"pk": "P", "sk": "~META", "rating_sum": 0, "rating_count": 0})
        rng = random.Random(5)
        applied = retries = 0
        for _ in range(100):
            a, b = t.get("P", "~META"), t.get("P", "~META")  # both writers read first
            for seen in (a, b):
                while True:
                    new = {**seen, "rating_sum": seen["rating_sum"] + rng.randint(1, 5),
                           "rating_count": seen["rating_count"] + 1}
                    cond = (lambda old, v=seen["rating_count"]: old["rating_count"] == v) if mode == "versioned" else None
                    try:
                        t.put(new, cond)
                        applied += 1
                        break
                    except ConditionFailed:
                        retries += 1
                        seen = t.get("P", "~META")  # re-read and try again
        lost[mode] = {"updates": 200, "counted": t.get("P", "~META")["rating_count"], "retries": retries}
    out["lost_update"] = lost
    return out


# ---------------------------------------------------------------------------
# 3. scaling
# ---------------------------------------------------------------------------
def _sample_orders(n: int, seed: int) -> list[tuple[str, list[tuple[str, int]]]]:
    rng = random.Random(seed)
    who, what = Zipf(300, 0.8, rng), Zipf(120, 1.0, rng)
    out = []
    for _ in range(n):
        items: dict[str, int] = {}
        for _ in range(1 + (rng.random() < 0.55) + (rng.random() < 0.25)):
            i = what.draw()
            if i % 40 != 39:  # leave the limited editions alone: this sample is about load, not stock
                items.setdefault(product_id(i), 1)
        if not items:
            items[product_id(0)] = 1
        out.append((user_id(who.draw()), list(items.items())))
    return out


def scaling() -> dict:
    """Sharded SQL, rebalancing, a hot partition and write sharding, document size limits."""
    ds = dataset()
    out: dict = {}
    sharded = []
    single = SqlStore()
    single.load(ds)
    for n in (4, 16):
        sh = ShardedSql(n)
        sh.load(ds)
        per = sh.rows_per_shard()
        hist = [sh.order_history(u.user_id)[1]["shards_contacted"] for u in ds.users[:100]]
        top_ok, info = sh.top_sellers("books")
        top_bug, _ = sh.top_sellers("books", merge="per_shard_top_n")
        orders = _sample_orders(400, 11)
        two_phase = 0
        for i, (uid, items) in enumerate(orders):
            two_phase += sh.place_order(uid, items, f"s{i:05d}", NOW_MS)["two_phase"]
        sharded.append({
            "shards": n, "orders_per_shard_max_over_mean": round(max(per.values()) / (sum(per.values()) / n), 2),
            "busiest_shard_orders": max(per.values()),
            "order_history_shards_contacted_mean": round(sum(hist) / len(hist), 2),
            "top_sellers_shards_contacted": info["shards_contacted"], "top_sellers_round_trips": info["round_trips"],
            "top_sellers_correct": top_ok == single.top_sellers("books")[0],
            "per_shard_top_n_merge": {"units": [r["units"] for r in top_bug],
                                      "correct_units": [r["units"] for r in top_ok],
                                      "correct": top_bug == top_ok},
            "orders_placed": len(orders), "two_phase_commit_share": round(two_phase / len(orders), 3)})
    out["sharded_sql"] = sharded

    keys = [f"u:{u.user_id}" for u in ds.users] + [f"p:{p.product_id}" for p in ds.products]
    out["rebalance"] = [{"from_nodes": n, "to_nodes": n + 1,
                         "ring_moved": round(moved_share(keys, HashRing(node_names(n)),
                                                         HashRing(node_names(n)).with_node(f"node-{n:02d}")), 3),
                         "mod_n_moved": round(mod_moved_share(keys, n, n + 1), 3), "ideal": round(1 / (n + 1), 3)}
                        for n in (4, 16)]

    # Hot partition: 3,000 orders in one second, 1,000 write units a second per partition key.
    # An order is one transaction, so each of its writes takes two units.
    hot = []
    designs = (("feed in one partition per day, GSI by category", "single", 1),
               ("feed write-sharded x8, GSI by category", "sharded", 1),
               ("feed x8 and GSI write-sharded x4 (default)", "sharded", 4),
               ("no feed, reports scan the table", "scan", 4))
    for design, feed, gsi_shards in designs:
        clock = FakeClock(NOW_MS)
        w = fresh("wide", clock, report_feed=feed, gsi_shards=gsi_shards)
        per_key: dict[str, int] = {}
        limiter = WriteLimiter(PARTITION_WRITE_LIMIT)
        total = throttled = 0
        for i, (uid, items) in enumerate(_sample_orders(3_000, 21)):
            clock.set(NOW_MS + i // 3)
            _, c = w.place_order(uid, items, f"h{i:05d}", int(clock.now_ms()))
            throttled += not limiter.admit(clock.now_ms(), c)
            for k, units in c.write_units().items():
                per_key[k] = per_key.get(k, 0) + int(units)
                total += int(units)
        key, hottest = max(per_key.items(), key=lambda kv: (kv[1], kv[0]))
        router = Router(16)
        per_node: dict[str, int] = {}
        for k, wr in per_key.items():
            per_node[router.node(k)] = per_node.get(router.node(k), 0) + wr
        _, rc = w.revenue_report()
        _, tc = w.top_sellers("books")
        feed_keys = {k: v for k, v in per_key.items() if k.startswith("DAY#")}
        gsi_keys = {k: v for k, v in per_key.items() if k.startswith("GSI1#")}
        top3 = sorted(per_key.items(), key=lambda kv: (-kv[1], kv[0]))[:3]
        hot.append({"design": design, "report_feed": feed, "gsi_shards": gsi_shards, "orders": 3_000,
                    "write_units": total, "hottest_partition": key, "top_partitions": [list(kv) for kv in top3],
                    "hottest_partition_units_per_s": hottest, "hottest_partition_share": round(hottest / total, 3),
                    "throttled_orders": throttled,
                    "feed_partitions": len(feed_keys), "feed_max_units_per_s": max(feed_keys.values(), default=0),
                    "gsi_max_units_per_s": max(gsi_keys.values(), default=0),
                    "best_seller_units_per_s": per_key[f"PRODUCT#{BEST_SELLER}"],
                    "top_sellers_round_trips": tc.round_trips,
                    "hottest_node_share_16": round(max(per_node.values()) / total, 3),
                    "report_round_trips": rc.round_trips, "report_reads": rc.reads})
    out["hot_partition"] = {"partition_write_units_per_s": PARTITION_WRITE_LIMIT, "runs": hot}

    # Document size: embed every order in the user document (unbounded array) until it fails.
    users = Collection("users_embedded")
    doc = {"_id": HEAVY_USER, "name": "User 0", "orders": []}
    users.insert(doc)
    heavy = [o for o in ds.orders if o.user_id == HEAVY_USER]
    accepted, sizes = 0, []
    for o in heavy:
        try:
            users.update(HEAVY_USER, {"$push": {"orders": {"$each": [
                {"order_id": o.order_id, "created_ms": o.created_ms, "total_cents": o.total_cents,
                 "lines": [{"product_id": ln.product_id, "qty": ln.qty, "unit_price_cents": ln.unit_price_cents}
                           for ln in o.lines]}]}}})
            accepted += 1
            sizes.append(doc_size(users.get(HEAVY_USER)))
        except DocumentTooLarge:
            break
    per_order = round((sizes[-1] - sizes[0]) / (len(sizes) - 1))
    reviews = [r for r in ds.reviews if r.product_id == BEST_SELLER]
    embedded = [{"review_id": r.review_id, "user_id": r.user_id, "rating": r.rating, "created_ms": r.created_ms}
                for r in reviews]
    d = fresh("document")
    page = d.products.get(BEST_SELLER)
    # Embed review after review (the 74 real ones again and again) until the next one does not fit.
    fit = 0
    while doc_size({**page, "recent_reviews": [embedded[i % len(embedded)] for i in range(fit + 1)]}) <= MAX_DOC_BYTES:
        fit += 1
    out["document_size"] = {
        "limit_bytes": MAX_DOC_BYTES, "user": HEAVY_USER, "user_orders": len(heavy),
        "orders_embedded_before_limit": accepted, "bytes_per_embedded_order": per_order,
        "day_limit_reached": heavy[accepted].created_ms // DAY_MS if accepted < len(heavy) else None,
        "product": BEST_SELLER, "product_reviews": len(reviews),
        "product_doc_bytes_subset": doc_size(page),
        "product_doc_bytes_all_reviews_embedded": doc_size({**page, "recent_reviews": embedded}),
        "embedded_reviews_that_fit": fit,
        "largest_document": dict(zip(("id", "bytes"), d.largest_document()))}
    return out


# ---------------------------------------------------------------------------
# 4. schema changes and ad-hoc queries
# ---------------------------------------------------------------------------
def schema_changes() -> dict:
    """Add a field, rename a product (joins at read time against copies at write time), an ad-hoc query."""
    ds = dataset()
    out: dict = {}
    sql, doc, wide, graph = (fresh(m) for m in MODELS)
    add = {"sql": _cost(sql.add_column("ALTER TABLE products ADD COLUMN currency TEXT NOT NULL DEFAULT 'EUR'"))}
    add["sql"]["rows_rewritten"] = 0
    doc.start_migration()
    rng = random.Random(3)
    popular = Zipf(len(ds.products), 1.0, rng)
    for _ in range(1_000):
        doc.product_page(product_id(popular.draw()))
    add["document"] = {"strategy": "lazy, on read", "product_page_reads": 1_000, "migrated": doc.migrated,
                       "still_old_version": len(ds.products) - doc.migrated,
                       "migrated_share": round(doc.migrated / len(ds.products), 3)}
    add["wide"] = _cost(wide.backfill("currency", "EUR"))
    add["graph"] = {"strategy": "schemaless: set the property when it is next written"}
    out["add_field"] = add

    copies = {
        "sql": 1, "graph": 1,
        "document": 1 + sum(any(ln["product_id"] == BEST_SELLER for ln in o["lines"]) for o in doc.orders.scan()),
        "wide": sum(1 for it in wide.table.scan()
                    if (it["sk"] == "~META" and it["pk"] == f"PRODUCT#{BEST_SELLER}")
                    or it["sk"] == f"BOUGHT#{BEST_SELLER}"
                    or (it["sk"].startswith("ORDER#") and any(ln["product_id"] == BEST_SELLER for ln in it["lines"])))}
    buyer = next(o.user_id for o in reversed(ds.orders) if any(ln.product_id == BEST_SELLER for ln in o.lines))
    renamed = {}
    for m, s in (("sql", sql), ("document", doc), ("wide", wide), ("graph", graph)):
        c = s.rename_product(BEST_SELLER, "Compact Novel 0 (2nd edition)")
        hist = s.order_history(buyer)[0]
        names = {ln["name"] for o in hist for ln in o["lines"] if ln["product_id"] == BEST_SELLER}
        renamed[m] = {"writes": c.writes, "stored_copies_of_name": copies[m],
                      "old_orders_show": sorted(names)[0] if names else None}
    out["rename_product"] = {"product": BEST_SELLER, "buyer": buyer, "models": renamed}

    # Ad-hoc: revenue by the buyer's city (nobody designed for this question).
    adhoc = {}
    c = Cost("sql", "revenue_by_city", scatter=True)
    rows = sql._q(c, """SELECT u.city, SUM(l.qty * l.unit_price_cents) FROM order_lines l
                        JOIN orders o ON o.order_id = l.order_id JOIN users u ON u.user_id = o.user_id
                        GROUP BY u.city ORDER BY u.city""")
    lines = sum(1 for o in ds.orders for _ in o.lines)
    c.read("all", lines + len(ds.orders) + len(ds.users))
    adhoc["sql"] = {**_cost(c), "how": "one new GROUP BY joining users"}
    answer = dict(rows)
    c = Cost("document", "revenue_by_city", scatter=True)
    c.trip()
    acc: dict[str, int] = {}
    city = {}
    for u in doc.users.scan():
        city[u["_id"]] = u["city"]
    c.read("all", len(city))
    for o in doc.orders.scan():
        c.read("all")
        acc[city[o["user_id"]]] = acc.get(city[o["user_id"]], 0) + o["total_cents"]
    adhoc["document"] = {**_cost(c), "how": "aggregation with $lookup of users (orders hold no city)",
                         "same_answer": acc == answer}
    c = Cost("wide", "revenue_by_city", scatter=True)
    items = wide.table.scan()
    c.trip(max(1, -(-len(items) // 1_000)))
    c.read("all", len(items))
    wcity = {it["pk"].removeprefix("USER#"): it["city"] for it in items if it["sk"] == "PROFILE"}
    wacc: dict[str, int] = {}
    for it in items:
        if it["sk"].startswith("ORDER#"):
            cty = wcity[it["pk"].removeprefix("USER#")]
            wacc[cty] = wacc.get(cty, 0) + it["total_cents"]
    adhoc["wide"] = {**_cost(c), "how": "scan the whole table, join in the client (or build a new GSI or feed)",
                     "same_answer": wacc == answer}
    c = Cost("graph", "revenue_by_city", scatter=True)
    c.trip()
    gacc: dict[str, int] = {}
    for uid in sorted(graph.g.by_label["User"]):
        placed = graph.g.outgoing(uid, "PLACED")
        c.read("all", 1 + len(placed))
        cty = graph.g.props[uid]["city"]
        for oid, _ in placed:
            gacc[cty] = gacc.get(cty, 0) + graph.g.props[oid]["total_cents"]
    adhoc["graph"] = {**_cost(c), "how": "MATCH (u:User)-[:PLACED]->(o): walk every user", "same_answer": gacc == answer}
    out["adhoc_revenue_by_city"] = {"answer": answer, "models": adhoc}
    return out


# ---------------------------------------------------------------------------
# 5. failures
# ---------------------------------------------------------------------------
def failures() -> dict:
    """A retried request, a coordinator crash in two-phase commit, a slow and a dead shard."""
    out: dict = {}
    retry = {}
    for m in MODELS:
        s = fresh(m)
        before = len(s.order_history(TYPICAL_USER, 100)[0])
        first, _ = s.place_order(TYPICAL_USER, [(TYPICAL_PRODUCT, 1)], "r1", NOW_MS, "client-key-1")
        again, c = s.place_order(TYPICAL_USER, [(TYPICAL_PRODUCT, 1)], "r2", NOW_MS + 1, "client-key-1")
        with_key = len(s.order_history(TYPICAL_USER, 100)[0]) - before
        s.place_order(TYPICAL_USER, [(TYPICAL_PRODUCT, 1)], "r3", NOW_MS + 2)
        s.place_order(TYPICAL_USER, [(TYPICAL_PRODUCT, 1)], "r4", NOW_MS + 3)
        without_key = len(s.order_history(TYPICAL_USER, 100)[0]) - before - with_key
        retry[m] = {"orders_with_key": with_key, "retry_answer": again["order_id"], "duplicate": again["duplicate"],
                    "retry_round_trips": c.round_trips, "orders_without_key": without_key}
    out["idempotent_retry"] = retry

    sh = ShardedSql(4)
    sh.load(dataset())
    uid, items = TYPICAL_USER, [(BEST_SELLER, 1), ("p0003", 1)]
    stock_before = sh.stock(BEST_SELLER)
    try:
        sh.place_order(uid, items, "t1", NOW_MS, crash_after_decision=True)
        crashed = False
    except CoordinatorCrash:
        crashed = True
    in_doubt = sorted(sh.in_doubt)
    blocked_shard = in_doubt[0]
    other = next(p.product_id for p in dataset().products if sh.product_shard(p.product_id) == blocked_shard)
    try:
        sh.place_order(next(u.user_id for u in dataset().users if sh.user_shard(u.user_id) == blocked_shard),
                       [(other, 1)], "t2", NOW_MS)
        blocked = False
    except ShardBlocked:
        blocked = True
    try:
        visible_before = "yes" if sh.has_order(uid, "t1") else "no"
    except ShardBlocked:
        visible_before = "blocked: the in-doubt transaction holds its locks"
    recovered = sh.recover()
    out["two_phase_commit_crash"] = {
        "participants": in_doubt, "coordinator_crashed": crashed, "in_doubt_shards": len(in_doubt),
        "other_write_blocked": blocked, "order_visible_while_in_doubt": visible_before,
        "recovery": recovered, "order_visible_after_recovery": sh.has_order(uid, "t1"),
        "stock_taken": stock_before - sh.stock(BEST_SELLER)}

    slow = []
    for case, until_ms, partial_ok, queries in (("pause of 100 ms", 100.0, False, 1),
                                                ("shard down", 1e12, False, 1),
                                                ("shard down, partial results allowed", 1e12, True, 1),
                                                ("shard down, the next query (breaker open)", 1e12, True, 2)):
        clock = FakeClock(0)
        sh = ShardedSql(16, clock, seed=7)
        sh.load(dataset())
        ok, _ = sh.top_sellers("books")
        healthy_ms = clock.now_ms()
        sh.slow_until[sh.names[5]] = clock.now_ms() + until_ms
        for _ in range(queries):
            start = clock.now_ms()
            sh.stats.update(timeouts=0, retries=0, fast_failures=0)
            try:
                got, info = sh.top_sellers("books", partial_ok=partial_ok)
                result = "partial" if info["partial"] else "complete"
                correct = got == ok
                missing = info["missing_shards"]
            except ShardTimeout:
                result, correct, missing = "error", False, [sh.names[5]]
        slow.append({"case": case, "result": result, "correct": correct, "missing_shards": missing,
                     "elapsed_ms": round(clock.now_ms() - start, 1), "healthy_elapsed_ms": round(healthy_ms, 1),
                     "timeouts": sh.stats["timeouts"], "retries": sh.stats["retries"],
                     "fast_failures": sh.stats["fast_failures"]})
    out["slow_shard"] = {"timeout_ms": 50.0, "retries": 2, "backoff": "10 ms x 2^attempt x uniform(0.5, 1.5)",
                         "breaker_open_ms": 1_000.0, "runs": slow}
    return out


__all__ = ["access_patterns", "consistency", "dataset", "failures", "fresh", "scaling", "schema_changes",
           "CATEGORIES", "GraphStore", "DocumentStore", "WideStore"]

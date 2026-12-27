"""Unit tests for the relational (sqlite3) and the graph model.

Author: Animesh Kumar Dubey
"""

import sqlite3

import pytest

from sqlnosql.domain import DAY_MS, DAYS
from sqlnosql.examples import fresh

pytestmark = pytest.mark.unit

NOW = DAYS * DAY_MS


def test_sql_schema_enforces_constraints():
    s = fresh("sql")
    db = s.db
    with pytest.raises(sqlite3.IntegrityError):  # stock never negative
        db.execute("UPDATE products SET stock = -1 WHERE product_id = 'p0001'")
    with pytest.raises(sqlite3.IntegrityError):  # a line must point at a real order
        db.execute("INSERT INTO order_lines VALUES ('nope', 0, 'p0001', 1, 100)")
    with pytest.raises(sqlite3.IntegrityError):  # a review must point at a real user
        db.execute("INSERT INTO reviews VALUES ('rx', 'p0001', 'u9999', 5, 0)")


def test_sql_order_history_is_one_join_query():
    s = fresh("sql")
    hist, cost = s.order_history("u0054")
    assert cost.round_trips == 1 and not cost.scatter
    assert cost.reads == len(hist) + sum(len(o["lines"]) * 2 for o in hist)  # orders + lines + products


def test_sql_queries_use_the_indexes():
    s = fresh("sql")
    plans = {
        "orders_by_user": "SELECT * FROM orders WHERE user_id = 'u0001' ORDER BY created_ms DESC",
        "lines_by_product": "SELECT * FROM order_lines WHERE product_id = 'p0001'",
        "reviews_by_product": "SELECT * FROM reviews WHERE product_id = 'p0001' ORDER BY created_ms DESC",
        "products_by_category": "SELECT * FROM products WHERE category = 'books'",
    }
    for index, q in plans.items():
        plan = " ".join(r[-1] for r in s.db.execute("EXPLAIN QUERY PLAN " + q))
        assert index in plan, (index, plan)


@pytest.mark.parametrize("op,args,indexes", [
    ("order_history", ("u0001",), {"orders_by_user"}),
    ("product_page", ("p0001",), {"reviews_by_product"}),
    ("top_sellers", ("books",), {"products_by_category", "lines_by_product"}),
    ("also_bought", ("p0001",), {"lines_by_product"}),
])
def test_sql_pages_never_scan_a_table(op, args, indexes):
    s = fresh("sql")
    statements, q = [], s._q
    s._q = lambda cost, sql, params=(): statements.append((sql, params)) or q(cost, sql, params)
    getattr(s, op)(*args)
    plan = [r[-1] for sql, params in statements for r in s.db.execute("EXPLAIN QUERY PLAN " + sql, params)]
    tables = ("users", "products", "orders", "order_lines", "reviews")
    aliases = ("o", "l", "p", "r")
    assert not [line for line in plan if line.startswith("SCAN") and line.split()[1] in (*tables, *aliases)], plan
    assert all(any(ix in line for line in plan) for ix in indexes), plan


def test_sql_product_page_reads_each_review_once():
    s = fresh("sql")
    statements, q = [], s._q
    s._q = lambda cost, sql, params=(): statements.append((sql, params)) or q(cost, sql, params)
    s.product_page("p0000")
    plan = [r[-1] for r in s.db.execute("EXPLAIN QUERY PLAN " + statements[0][0], statements[0][1])]
    assert sum("reviews" in line or line.split()[1] == "r" for line in plan) == 1, plan


def test_sql_top_sellers_and_reports_are_scatter_gather_when_sharded_by_user():
    s = fresh("sql")
    assert s.top_sellers("books")[1].scatter and s.revenue_report()[1].scatter
    assert not s.order_history("u0001")[1].scatter


def test_sql_add_column_is_one_statement_and_rename_reaches_old_orders():
    s = fresh("sql")
    cost = s.add_column("ALTER TABLE products ADD COLUMN currency TEXT NOT NULL DEFAULT 'EUR'")
    assert cost.round_trips == 1 and cost.writes == 0
    assert s.db.execute("SELECT currency FROM products WHERE product_id = 'p0001'").fetchone() == ("EUR",)
    s.place_order("u0054", [("p0058", 1)], "o1", NOW)
    s.rename_product("p0058", "Renamed")
    assert s.order_history("u0054")[0][0]["lines"][0]["name"] == "Renamed"  # joined at read time


def test_sql_place_order_round_trips_grow_with_lines():
    s = fresh("sql")
    _, one = s.place_order("u0054", [("p0058", 1)], "o1", NOW)
    _, three = s.place_order("u0054", [("p0058", 1), ("p0001", 1), ("p0002", 1)], "o2", NOW)
    assert three.round_trips - one.round_trips == 2  # one conditional UPDATE per line
    assert not one.txn  # a local ACID transaction, not a distributed protocol


def test_graph_order_history_walks_edges():
    g = fresh("graph")
    hist, cost = g.order_history("u0000")
    placed = len(g.g.outgoing("u0000", "PLACED"))
    assert placed == 125 and len(hist) == 5
    assert cost.reads > placed  # it walks every PLACED edge to find the newest


def test_graph_also_bought_is_a_two_hop_traversal():
    g, ref = fresh("graph"), fresh("sql")
    got, cost = g.also_bought("p0058")
    assert got == ref.also_bought("p0058")[0]
    assert cost.round_trips == 1 and not cost.scatter  # index-free adjacency: no scatter


def test_graph_order_keeps_its_idempotency_key_as_a_property():
    g = fresh("graph")
    g.place_order("u0054", [("p0058", 1)], "o1", NOW, "k")
    assert g.g.props["o1"]["idempotency_key"] == "k"


def test_graph_writes_are_atomic_and_rename_reaches_old_orders():
    g = fresh("graph")
    _, cost = g.place_order("u0054", [("p0058", 1)], "o1", NOW)
    assert cost.round_trips == 1 and cost.writes > 0
    g.rename_product("p0058", "Renamed")
    assert g.order_history("u0054")[0][0]["lines"][0]["name"] == "Renamed"

"""Diagrams of system-design/databases/sql-vs-nosql (Python 3.12).

architecture: clients and the HTTP API with ``?model=``; the same shop stored four ways
              (normalised tables, documents with embedded snapshots, one wide table with
              partition and sort keys plus a lagging GSI, a property graph); how each scales
              out (hash ring, routing keys, scatter-gather, two-phase commit).
algorithms:   (1) every access pattern on every model: round trips and items read, coloured by
              modelled latency; (2) consistency: all or nothing, GSI lag, the last unit, lost
              updates; (3) schema changes and an ad-hoc query.
scaling:      (1) the virtual-clock load test on 1, 4 and 16 nodes per model; (2) SQL sharded
              by user; (3) a hot partition in a flash sale and write sharding; (4) document
              size limits and rebalancing.

Every number drawn is read from databases/sql-vs-nosql/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "databases/sql-vs-nosql"

MODELS = ("sql", "document", "wide", "graph")
KIND = {"sql": "blue", "document": "teal", "wide": "amber", "graph": "purple"}
LIGHT = (203, 208, 216)


def _lines(c, x, y, texts, size=16, step=23, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _n(n: int, word: str) -> str:
    return f"{n:,} {word}" + ("" if n == 1 else "s")


def _case(ap, name):
    return next(x for x in ap["cases"] if x["case"] == name)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    ap = golden(PATTERN, "access_patterns.json")
    sc = golden(PATTERN, "scaling.json")
    ds = ap["dataset"]
    order = _case(ap, "place an order (2 lines)")["models"]
    red, green = PAL["red"][0], PAL["green"][0]
    c = Canvas(1590, "SQL vs NoSQL: one shop, four data models, one API",
               "databases/sql-vs-nosql/ (Python 3.12, standard library and sqlite3). The access patterns stay the "
               "same; only the storage layout, and so the cost, changes.")
    cl = box(c, 30, 140, 330, 340, "Clients", ["order history, product page,", "top sellers, also bought,",
                                               "orders, reviews, reports"], "gray", title_size=20, line_size=17)
    api = box(c, 430, 140, 1010, 340, "HTTP API (ShopService)", [
        "?model=sql | document | wide | graph (reads: all)",
        "same JSON answer from every model, plus its cost:",
        "round trips, items read and written, latency",
        "optional Idempotency-Key on every order"], "gray", title_size=20, line_size=17)
    met = box(c, 1115, 140, 1770, 230, "GET /metrics", ["db_operations_total, items read per model, latency "
                                                        "histograms"], "gray", title_size=20, line_size=17)
    dsb = box(c, 1115, 250, 1770, 340, "Seeded dataset", [
        f"{ds['users']} users, {ds['products']} products, {ds['orders']:,} orders, {ds['order_lines']:,} lines, "
        f"{ds['reviews']} reviews, {ds['days']} days"], "gray", title_size=20, line_size=17)
    c.arrow([(cl.x1, cl.cy), (api.x0, api.cy)])
    c.text_c(380, cl.cy - 18, "JSON", 17, color=QUIET)
    c.arrow([(api.x1, met.cy), (met.x0, met.cy)])
    c.text_c(1062, met.cy - 18, "counts", 17, color=QUIET)
    c.arrow([(dsb.x0, dsb.cy), (api.x1, dsb.cy)], dash=True)
    c.text_c(1062, dsb.cy - 18, "fills all four", 16, color=QUIET)

    xs = [(30, 450), (470, 890), (910, 1330), (1350, 1770)]
    titles = {"sql": "Relational (sqlite3)", "document": "Document store", "wide": "Wide column, one table",
              "graph": "Property graph"}
    bodies = {
        "sql": [("users", "user_id PK"), ("products", "stock CHECK >= 0"), ("orders", "key UNIQUE per user"),
                ("order_lines", "FK order, FK product"), ("reviews", "FK product, FK user")],
        "document": [("users", "{name, city}"), ("products", "{rating, units_sold,"),
                     ("", "recent_reviews[5]}"), ("orders", "{lines[]: name, price"),
                     ("", "snapshot at purchase}"), ("reviews", "separate (unbounded)")],
        "wide": [("USER#u", "PROFILE, ORDER#t#o,"), ("", "BOUGHT#p"), ("PRODUCT#p", "REVIEW#t#r, ~META"),
                 ("BUYERS#p", "one item per buyer"), ("DAY#d#0..7", "report feed"),
                 ("GSI1 CAT#c#0..3", "units sold, 100 ms lag")],
        "graph": [("(User)", "-[PLACED]->(Order)"), ("(Order)", "-[CONTAINS {qty}]->"),
                  ("(Product)", "-[IN]->(Category)"), ("(User)", "-[REVIEWED]->(Product)"),
                  ("", "edges stored on both ends")],
    }
    notes = {
        "sql": ["joins at read time: a rename", "reaches every old order"],
        "document": ["embed what is read together,", "reference what grows"],
        "wide": ["one key layout per page,", "no joins, no ad-hoc filters"],
        "graph": ["traversals are cheap,", "aggregations walk everything"],
    }
    bus = 390
    mids = [(x0 + x1) / 2 for x0, x1 in xs]
    c.line([(api.cx, api.y1), (api.cx, bus)])
    c.line([(mids[0], bus), (mids[-1], bus)])
    for (x0, x1), m, mid in zip(xs, MODELS, mids):
        k = KIND[m]
        c.arrow([(mid, bus), (mid, 440)])
        zone(c, x0, 440, x1, 915, titles[m], k)
        y = 488
        for name, desc in bodies[m]:
            if name:
                c.text(x0 + 20, y, name, 16, bold=True, mono=True, color=PAL[k][0])
            c.text(x0 + 20 + (142 if m != "wide" else 168), y, desc, 16, color=INK)
            y += 34
        _lines(c, x0 + 20, 702, [(n, QUIET, False) for n in notes[m]], size=17, step=25, width=400)
        o = order[m]
        mark = ", 2x write cost" if o["two_phase_write"] else ""
        chip(c, x0 + 20, 768, f"2-line order: {_n(o['round_trips'], 'trip')}, {o['writes']} writes{mark}", k,
             size=16, h=34, pad=8)
        oh = _case(ap, "order history, heavy user")["models"][m]
        chip(c, x0 + 20, 814, f"heavy user's history: {oh['reads']} items read", k, size=16, h=34, pad=8)
        pp = _case(ap, "product page, best seller")["models"][m]
        chip(c, x0 + 20, 860, f"best seller page: {_n(pp['round_trips'], 'trip')}, {_n(pp['reads'], 'item')}", k,
             size=16, h=34, pad=8)
        c.arrow([(mid, 915), (mid, 1005)], color=green)
    c.text(mids[1] + 14, 950, "the cost of each operation, by routing key", 17, color=green)

    # Scaling out: keys, the ring, and what an operation then needs.
    sh = sc["sharded_sql"][1]
    zone(c, 30, 1005, 1770, 1465, "Scaling out (simulated): the same routing for every model", "green")
    ws = box(c, 60, 1055, 480, 1205, "Write sharding", ["a wide partition key takes 1,000", "write units/s (2 per order write),",
                                                        "so hot keys get suffixes (#0..7)"], "green",
             title_size=20, line_size=17)
    k1 = box(c, 590, 1055, 1010, 1205, "Routing keys", ["u:<user> orders and lines", "pr:<product> stock, page, reviews",
                                                        "PK itself in the wide model", "n:<node> in the graph"], "green",
             title_size=20, line_size=17)
    r = box(c, 1120, 1055, 1740, 1205, "Hash ring and Router (partitioning.py)",
            ["16 nodes x 64 virtual nodes,", "BLAKE2b (stable across processes);",
             "splits the work of an operation over the nodes"], "green", title_size=20, line_size=17)
    c.arrow([(ws.x1, ws.cy), (k1.x0, k1.cy)], dash=True)
    c.arrow([(k1.x1, k1.cy), (r.x0, r.cy)], color=green)
    guard = box(c, 60, 1310, 420, 1445, "Guarded shard calls", ["50 ms timeout, two jittered", "retries and a circuit",
                                                                "breaker per shard"], "red", title_size=20,
                line_size=17)
    sg = box(c, 500, 1310, 860, 1445, "Scatter-gather", ["ask every node,", "merge partial sums",
                                                         f"top sellers: {sh['top_sellers_round_trips']} trips"],
             "red", title_size=20, line_size=17)
    one = box(c, 930, 1310, 1310, 1445, "One node, or a few", ["document and wide: a user's",
                                                               "history is on one node;", "SQL and graph fan out"],
              "green", title_size=20, line_size=17)
    tp = box(c, 1380, 1310, 1740, 1445, "Two-phase commit", ["order on user's shard,", "stock on product's shard",
                                                             f"{sh['two_phase_commit_share']:.0%} of orders on 16 shards"],
             "red", title_size=20, line_size=17)
    c.line([(r.cx, r.y1), (r.cx, 1245)], color=green)
    c.line([(sg.cx, 1245), (tp.cx, 1245)], color=green)
    for b, when in [(sg, "no partition key"), (one, "reads by key"), (tp, "writes on 2+ nodes")]:
        c.arrow([(b.cx, 1245), (b.cx, b.y0)], color=green)
        c.text(b.cx + 14, 1264, when, 17, color=green)
    c.arrow([(sg.x0, sg.cy), (guard.x1, guard.cy)], color=red)
    legend(c, [("gray", "clients, API, data"), ("blue", "relational"), ("teal", "document"), ("amber", "wide column"),
               ("purple", "graph"), ("green", "partitioning"), ("red", "cross-node work"), ("arrow", "request"),
               ("arrow-green", "routing in the simulation"), ("arrow-red", "call to each shard"),
               ("dash", "loads the data, shapes keys")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _patterns(c, ap):
    zone(c, 20, 140, 1780, 650, "1. Every access pattern on every model: round trips / items read, "
                                "latency on one idle node (same answer from all four)", "blue")
    x0, colw = 470, 320
    for i, m in enumerate(MODELS):
        c.text(x0 + i * colw, 184, m, 16, bold=True, color=PAL[KIND[m]][0])
    for j, case in enumerate(ap["cases"]):
        y = 216 + j * 40
        c.text(40, y + 4, case["case"], 15, bold=True)
        lats = [case["models"][m]["model_latency_ms"] for m in MODELS]
        best = min(lats)
        for i, m in enumerate(MODELS):
            v = case["models"][m]
            ratio = v["model_latency_ms"] / best
            kind = "green" if ratio < 1.5 else "amber" if ratio < 4 else "red"
            x = x0 + i * colw
            c.rect(x, y, x + 300, y + 30, 6, PAL[kind][1], PAL[kind][0], 1.4)
            mark = (" scatter" if v["scatter"] else "") + (" 2x" if v["two_phase_write"] else "")
            c.text(x + 10, y + 6, f"{v['round_trips']} / {v['reads']:,}{mark}", 14, bold=True)
            c.text(x + 290, y + 6, f"{v['model_latency_ms']:.1f} ms", 14, color=QUIET, anchor="r")
    w = ap["items_written_per_order"]
    _lines(c, 40, 620, [
        "Green: within 1.5x of the best model, amber: within 4x, red: more. Items written per 2-line order: "
        + ", ".join(f"{m} {w[m]}" for m in MODELS) + ". scatter = no partition key; 2x = multi-item "
        "transaction billed at twice the write cost.",
    ], size=14, step=20, width=1720)


def _consistency(c, k):
    zone(c, 20, 670, 890, 1110, "2. Consistency: what each model promises", "purple")
    y = 712
    for r in k["all_or_nothing"]:
        leaked = r["stock_taken_by_crashed_order"]
        kind = "red" if leaked else "green"
        c.circle(48, y + 10, 8, PAL[kind][0])
        c.text(66, y, f"{r['model']}: crash mid-order leaks {leaked} unit" + ("s" if leaked != 1 else ""), 15,
               bold=bool(leaked), color=PAL[kind][0] if leaked else INK)
        y += 28
    g = k["gsi_lag"]
    c.text(40, y + 10, f"Wide GSI read after an order (lag {g['lag_ms']:g} ms):", 15, bold=True)
    x = 40
    for r in g["reads"]:
        b = chip(c, x, y + 40, f"+{r['ms_after_write']} ms {'sees' if r['gsi_has_it'] else 'misses'}",
                 "green" if r["gsi_has_it"] else "red", size=14, h=30, pad=8)
        x = b.x1 + 8
    lr, lu = k["last_unit_race"], k["lost_update"]
    _lines(c, 40, y + 90, [
        (f"Last unit, two buyers: read-then-write sold {lr['read_modify_write']['units_sold']}, a conditional "
         f"write sold {lr['conditional']['units_sold']}.", INK, False),
        (f"{lu['read_modify_write']['updates']} interleaved rating updates: a blind write kept "
         f"{lu['read_modify_write']['counted']}, a version condition kept {lu['versioned']['counted']} "
         f"({lu['versioned']['retries']} retries).", INK, False),
        "SQL: ACID transaction. Document: one document atomic, many need a transaction. Wide: "
        "TransactWriteItems with conditions, GSI eventual. Graph: one transaction.",
    ], size=15, step=22, width=830)


def _schema(c, s):
    zone(c, 910, 670, 1780, 1110, "3. Schema changes and a question nobody designed for", "teal")
    a = s["add_field"]
    c.text(930, 712, "Add a field to every product:", 15, bold=True)
    rows = [("sql", f"ALTER TABLE: {a['sql']['round_trips']} statement, {a['sql']['rows_rewritten']} rows "
                    "rewritten"),
            ("document", f"lazy on read: {a['document']['migrated']} of 120 after "
                         f"{a['document']['product_page_reads']:,} page reads"),
            ("wide", f"backfill: {a['wide']['round_trips']} trips, {a['wide']['writes']} writes, "
                     f"{a['wide']['model_latency_ms']:.0f} ms"),
            ("graph", "schemaless: set it on the next write")]
    for i, (m, t) in enumerate(rows):
        c.text(930, 742 + i * 26, m, 14, bold=True, color=PAL[KIND[m]][0])
        c.text(1040, 742 + i * 26, t, 14)
    rn = s["rename_product"]
    c.text(930, 852, f"Rename {rn['product']}: copies of its name, what old orders show:", 15, bold=True)
    for i, m in enumerate(MODELS):
        v = rn["models"][m]
        new = "2nd edition" in (v["old_orders_show"] or "")
        c.text(930, 880 + i * 26, m, 14, bold=True, color=PAL[KIND[m]][0])
        c.text(1040, 880 + i * 26, f"{v['stored_copies_of_name']} cop{'y' if v['stored_copies_of_name'] == 1 else 'ies'}"
                                   f", old orders show the {'new' if new else 'old'} name", 14)
    ad = s["adhoc_revenue_by_city"]["models"]
    c.text(930, 990, "Revenue by the buyer's city (ad hoc):", 15, bold=True)
    for i, m in enumerate(MODELS):
        v = ad[m]
        c.text(930 + (i % 2) * 420, 1018 + (i // 2) * 26, f"{m}: {_n(v['round_trips'], 'trip')}, {v['reads']:,} reads",
               14, color=PAL[KIND[m]][0])
    c.text(930, 1076, "Snapshots are right for invoices, wrong for a catalogue.", 14, color=QUIET)


def algorithms() -> Canvas:
    c = Canvas(1200, "SQL vs NoSQL: what each access pattern costs, and what each model promises",
               "Every number is a worked example from databases/sql-vs-nosql/tests/regression/golden/ (make golden).")
    _patterns(c, golden(PATTERN, "access_patterns.json"))
    _consistency(c, golden(PATTERN, "consistency.json"))
    _schema(c, golden(PATTERN, "schema_changes.json"))
    legend(c, [("green", "within 1.5x of the best, or safe"), ("amber", "within 4x"),
               ("red", "costlier, or unsafe"), ("purple", "consistency"), ("teal", "schema changes")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _load(c, sim):
    w = sim["workload"]
    zone(c, 20, 140, 1780, 720,
         f"1. Load test on a virtual clock: {w['operations']:,} operations in {w['duration_ms'] / 1000:g} s "
         f"({w['rate_per_s']:g}/s + a flash sale of {w['sale_rate_per_s']:,.0f} orders/s), 1, 4 and 16 nodes",
         "teal")
    for x, h in ((40, "model"), (380, "errors (bar)"), (760, "p99"), (880, "cross-node"),
                 (1020, "hottest partition"), (1330, "capacity, ops/s (bar)")):
        c.text(x, 184, h, 15, bold=True, color=PAL["teal"][0])
    names = []
    for r in sim["rows"]:
        if r["name"] not in names:
            names.append(r["name"])
    cap_max = max(r["capacity_ops_per_s"] for r in sim["rows"])
    y = 214
    for name in names:
        rows = [r for r in sim["rows"] if r["name"] == name]
        c.text(40, y + 2, name, 15, bold=True, color=PAL[KIND[rows[0]["model"]]][0])
        for r in rows:
            c.text(362, y + 2, f"{r['nodes']:>2}", 14, color=QUIET, anchor="r")
            er = r["error_rate"]
            kind = "red" if er > 0.05 else "amber" if er > 0.005 else "green"
            c.rect(380, y + 2, 380 + max(3, 260 * er), y + 18, 4, PAL[kind][1], PAL[kind][0], 1.2)
            c.text(380 + max(3, 260 * er) + 8, y + 1, f"{er:.1%}", 13, color=PAL[kind][0], bold=er > 0.05)
            c.text(760, y + 1, f"{r['latency_ms']['p99']:.0f} ms", 13)
            c.text(880, y + 1, f"{r['cross_node_share']:.0%}", 13)
            part = r["hottest_partition"] + (f" ({r['throttled']} throttled)" if r["throttled"] else "")
            c.text(1020, y + 1, part, 13, color=PAL["red"][0] if r["throttled"] else INK, bold=bool(r["throttled"]))
            wbar = 380 * r["capacity_ops_per_s"] / cap_max
            c.rect(1330, y + 2, 1330 + wbar, y + 18, 4, PAL["teal"][1], PAL["teal"][0], 1.2)
            c.text(1330 + wbar + 8, y + 1, f"{r['capacity_ops_per_s']:,}", 13)
            y += 23
        y += 6
    _lines(c, 40, y + 2, [
        "Capacity = ops/s the layout carries with its busiest node at 100% (throttled orders did no work, so bad "
        "keys look roomy). SQL and graph carry the least on 16 nodes: they do the most work per operation, and most "
        "of their operations touch several nodes. Bad keys lose orders to throttling on any number of nodes; "
        "only the wide model has a limit per partition key here.",
    ], size=14, step=20, width=1720)


def _sharded(c, sc):
    zone(c, 20, 740, 890, 1010, "2. SQL sharded by user id", "blue")
    y = 784
    for r in sc["sharded_sql"]:
        bug = r["per_shard_top_n_merge"]
        c.text(40, y, f"{r['shards']} shards", 16, bold=True)
        _lines(c, 160, y, [
            (f"orders max/mean {r['orders_per_shard_max_over_mean']}, order history contacts "
             f"{r['order_history_shards_contacted_mean']} shards, top sellers {r['top_sellers_round_trips']} trips, "
             f"2PC on {r['two_phase_commit_share']:.0%} of orders", INK, False),
            (f"merging each shard's top 5: {bug['units']} instead of {bug['correct_units']}", PAL["red"][0], False),
        ], size=14, step=20, width=710)
        y += 84
    rb = sc["rebalance"]
    c.text(40, 964, "Add a node: " + "; ".join(
        f"{r['from_nodes']} to {r['to_nodes']} moves {r['ring_moved']:.0%} (ring) vs {r['mod_n_moved']:.0%} "
        "(mod N)" for r in rb), 14, color=QUIET)


def _hot(c, sc):
    hp = sc["hot_partition"]
    zone(c, 910, 740, 1780, 1010, f"3. Wide table, flash sale of {hp['runs'][0]['orders']:,} orders in 1 s: "
                                   "hottest partition", "amber")
    limit = hp["partition_write_units_per_s"]
    scale = 300 / 6000
    for i, r in enumerate(hp["runs"]):
        y = 782 + i * 52
        c.text(930, y, r["design"].replace(" (default)", ", default"), 14, bold=True)
        v = r["hottest_partition_units_per_s"]
        kind = "red" if v > limit else "green"
        c.rect(930, y + 22, 930 + v * scale, y + 40, 4, PAL[kind][1], PAL[kind][0], 1.2)
        c.line([(930 + limit * scale, y + 18), (930 + limit * scale, y + 44)], INK, 2)
        c.text(930 + v * scale + 8, y + 22, f"{r['hottest_partition']}: {v:,}/s, throttled "
                                            f"{r['throttled_orders']:,} orders; report {r['report_round_trips']} trips",
               13, color=PAL[kind][0] if v > limit else INK)
    c.text(930, 988, f"Black tick: the partition limit, {limit:,} write units/s; an order writes 2 units to each key. Orders "
                      "above it are throttled.", 13,
           color=QUIET)


def _docs(c, sc):
    d = sc["document_size"]
    zone(c, 20, 1030, 1780, 1170, "4. Document size: embed what stays small", "teal")
    full = 700
    y = 1076
    c.text(40, y, f"{d['user']}'s orders embedded", 15, bold=True)
    frac = d["orders_embedded_before_limit"] / d["user_orders"]
    c.rect(330, y, 330 + full, y + 22, 4, PAL["gray"][1], PAL["gray"][0], 1.2)
    c.rect(330, y, 330 + full * frac, y + 22, 4, PAL["red"][1], PAL["red"][0], 1.2)
    c.text(1040, y + 1, f"{d['orders_embedded_before_limit']} of {d['user_orders']} fit in "
                        f"{d['limit_bytes'] // 1024} KB ({d['bytes_per_embedded_order']} bytes each): full on day "
                        f"{d['day_limit_reached']}", 14, color=PAL["red"][0])
    y += 40
    c.text(40, y, f"{d['product']} with reviews", 15, bold=True)
    for i, (label, size, kind) in enumerate(((f"newest 5: {d['product_doc_bytes_subset']} B",
                                              d["product_doc_bytes_subset"], "green"),
                                             (f"all {d['product_reviews']}: {d['product_doc_bytes_all_reviews_embedded']:,} B",
                                              d["product_doc_bytes_all_reviews_embedded"], "amber"))):
        x = 330 + i * 360
        c.rect(x, y, x + max(4, 340 * size / d["limit_bytes"]), y + 22, 4, PAL[kind][1], PAL[kind][0], 1.2)
        c.text(x + max(4, 340 * size / d["limit_bytes"]) + 8, y + 1, label, 13)
    c.text(1040, y + 1, f"{d['embedded_reviews_that_fit']} embedded reviews fill {d['limit_bytes'] // 1024} KB", 14, color=QUIET)


def scaling() -> Canvas:
    c = Canvas(1250, "SQL vs NoSQL at scale: nodes, shards, hot partitions, document limits",
               "databases/sql-vs-nosql/ (Python 3.12). Numbers from load_simulation.json and scaling.json "
               "(virtual clock, deterministic).")
    _load(c, golden(PATTERN, "load_simulation.json"))
    sc = golden(PATTERN, "scaling.json")
    _sharded(c, sc)
    _hot(c, sc)
    _docs(c, sc)
    legend(c, [("green", "within limits"), ("amber", "busy or growing"), ("red", "errors, throttled, too big"),
               ("blue", "sharded SQL"), ("teal", "capacity"), ("gray", "room up to the 16 KB limit")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

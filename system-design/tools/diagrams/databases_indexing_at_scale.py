"""Diagrams of system-design/databases/indexing-at-scale (Java 21).

architecture: client, HTTP API, the cost-based planner and executor, the orders table (heap
              pages, primary key and secondary B+ trees, online builds) on a buffer pool over
              a simulated disk of 4 KiB pages, the 16-shard copy with local and global
              indexes, and the LSM engine used in the comparison.
algorithms:   (1) B+ tree vs LSM tree under one workload (write, read and space
              amplification) and how splits fill pages; (2) composite column order, covering
              and partial indexes; (3) where the planner switches from an index to a full
              scan; (4) online vs blocking builds, the missing catch-up, bloat and REINDEX.
scaling:      (1) the virtual-clock load test (engines, 0/3/8 indexes, local vs global index
              on 16 shards); (2) hot index pages from key choice; (3) failures: an index
              shard down, reordered and duplicate messages, growing to 20 shards.

Every number drawn is read from databases/indexing-at-scale/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "databases/indexing-at-scale"


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800, gap=0):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
        y += gap
    return y


def _bar(c, x, y, label, value, peak, kind, width=380, label_w=230, text=None, size=15):
    """One horizontal bar with its label on the left and its value on the right."""
    c.text(x, y + 3, label, size)
    w = max(4, width * value / peak) if peak else 4
    c.rect(x + label_w, y, x + label_w + w, y + 24, 5, PAL[kind][1], PAL[kind][0], 1.6)
    c.text(x + label_w + w + 8, y + 3, text if text is not None else f"{value:g}", size, bold=True,
           color=PAL[kind][0])


def _p(v):
    return "/".join(f"{x:g}" for x in v)


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    cc = golden(PATTERN, "composite_and_covering.json")
    sh = golden(PATTERN, "secondary_indexes_sharded.json")
    bt = golden(PATTERN, "btree_vs_lsm.json")
    table = cc["table"]
    amber = PAL["amber"][0]
    c = Canvas(1520, "Indexing at scale: B+ trees, LSM trees, a planner and sharded indexes",
               "databases/indexing-at-scale/ (Java 21). The table reads and writes its pages through a buffer pool "
               "over a simulated disk, so page I/O is counted.")
    cl = box(c, 30, 140, 240, 290, "Client", ["POST /orders", "GET /query, /explain", "POST /indexes"], "gray",
             title_size=20, line_size=17)
    api = box(c, 310, 140, 610, 290, "HTTP API and service", ["X-Request-Id, JSON logs", "503 + Retry-After",
                                                              "GET /metrics (Prometheus)"], "gray", title_size=20,
              line_size=17)
    pl = box(c, 690, 140, 990, 290, "Cost-based planner", ["ANALYZE statistics (sampled)", "SeqScan, IndexScan or",
                                                           "IndexOnlyScan,", "PostgreSQL-like page costs"],
             "purple", title_size=20, line_size=17)
    ex = box(c, 1060, 140, 1250, 290, "Executor", ["runs the plan,", "counts pages,", "disk reads and", "heap fetches"],
             "purple", title_size=20, line_size=17)
    c.arrow([(cl.x1, 215), (api.x0, 215)])
    c.arrow([(api.x1, 215), (pl.x0, 215)])
    c.text_c(650, 197, "query", 17, color=QUIET)
    c.arrow([(pl.x1, 215), (ex.x0, 215)])
    c.text_c(1025, 197, "plan", 17, color=QUIET)
    c.arrow([(500, api.y1), (500, 380)])
    c.text(514, 322, "insert, get, delete, build an index", 17, color=QUIET)
    c.arrow([(1155, ex.y1), (1155, 380)])
    c.text(1141, 322, "scan, fetch rows", 17, color=QUIET, anchor="r")

    mt = box(c, 30, 380, 270, 930, "Metrics and logs",
             ["GET /metrics:", "plans chosen", "pages per query", "disk reads per query", "buffer pool hit ratio",
              "leaf fill per index", "build progress", "async index lag", "", "JSON log lines:", "one per request, with",
              "its id and plan;", "index builds, ANALYZE"], "gray", title_size=20, line_size=17)
    c.arrow([(330, api.y1), (330, mt.cy), (mt.x1, mt.cy)])

    # The table and its trees.
    zone(c, 400, 380, 1250, 930, f"orders table: {table['rows']:,} rows in the examples, "
                                 f"{table['rowsPerPage']} rows per 4 KiB heap page", "blue")
    hp = box(c, 420, 430, 650, 580, "Heap pages", [f"{table['heapPages']:,} pages", "rows in insert order",
                                                   "row = (page, slot)"], "blue", title_size=20, line_size=17)
    pk = box(c, 715, 430, 945, 580, "Primary B+ tree", ["id to heap page",
                                                    f"{table['indexes'][0]['entries']:,} entries",
                                                    f"{table['indexes'][0]['leafPages']:,} leaf pages"],
             "blue", title_size=20, line_size=17)
    ob = box(c, 1010, 430, 1230, 580, "Online build", ["backfill in batches,", "log concurrent", "changes, catch up",
                                                       "in steps"], "amber", title_size=20, line_size=17)
    stroke, fill = PAL["blue"]
    c.rect(420, 645, 1230, 915, 14, fill, stroke, 2.5)
    c.text(440, 656, "Secondary indexes (B+ trees; key = columns + id)", 19, bold=True)
    y = 690
    for ix in table["indexes"][1:]:
        extra = ""
        if ix.get("include"):
            extra = " include " + ",".join(ix["include"])
        if ix.get("where"):
            extra = " where " + ", ".join(f"{k} = {v}" for k, v in ix["where"].items())
        c.text(440, y, ix["name"], 16, bold=True)
        c.text(668, y, "(" + ", ".join(ix["columns"]) + ")" + extra, 16, color=INK)
        c.text(1100, y, f"{ix['entries']:,} entries", 16, color=QUIET, anchor="r")
        c.text(1212, y, f"{ix['leafPages']:,} pages", 16, color=QUIET, anchor="r")
        y += 27
    _lines(c, 440, y + 8, ["An entry is the key columns, the row id and its heap page. An included column is in the "
                           "leaf too, so a query that needs only those columns never reads the heap."],
           size=16, step=22, width=775)
    c.arrow([(pk.x0, pk.cy), (hp.x1, pk.cy)])
    c.arrow([(pk.x1, pk.cy), (ob.x0, pk.cy)], color=amber)
    c.arrow([(hp.cx, 645), (hp.cx, hp.y1)])
    c.text(hp.cx + 14, 602, "heap page of each entry", 17, color=QUIET)
    c.arrow([(ob.cx, ob.y1), (ob.cx, 645)], color=amber)
    c.text(ob.cx - 14, 602, "new index entries", 17, color=amber, anchor="r")

    # Pages and disk.
    zone(c, 1340, 130, 1770, 930, "Storage: pages and a disk", "green")
    lv = bt["lsmTree"]["levelled"]
    lsm = box(c, 1360, 180, 1750, 400, "LSM tree (only compared)",
              ["memtable + WAL, SSTables with", "fence keys and Bloom filters,",
               f"levelled (here {len(lv['levels'])} levels) or tiered;", "measured against a B+ tree with",
               f"{bt['bplusTree']['leafCapacity']} entries per leaf, fanout {bt['bplusTree']['fanout']}"],
              "red", title_size=20, line_size=17)
    bp = box(c, 1360, 480, 1750, 650, "Buffer pool (LRU)", ["logical reads, hits, misses", "dirty pages written back on",
                                                            "eviction or checkpoint"],
             "green", title_size=20, line_size=17)
    ps = box(c, 1360, 750, 1750, 910, "PageStore: simulated disk", ["4 KiB pages per file;", "counts every read and "
                                                                                             "write"],
             "green", title_size=20, line_size=17)
    c.arrow([(1250, bp.cy), (bp.x0, bp.cy)])
    c.text_c(1295, bp.cy - 18, "pages", 17, color=QUIET)
    c.arrow([(bp.cx, bp.y1), (bp.cx, ps.y0)])
    c.text(bp.cx + 14, 689, "miss, write back", 17, color=QUIET)
    c.arrow([(lsm.cx, lsm.y1), (lsm.cx, bp.y0)], dash=True)
    c.text(lsm.cx + 14, 417, "reads; flushes and", 17, color=QUIET)
    c.text(lsm.cx + 14, 440, "merges bypass it", 17, color=QUIET)

    # The sharded copy.
    lg = sh["localVsGlobal"]
    st = sh["staleRead"]
    teal = PAL["teal"][0]
    zone(c, 30, 1010, 1770, 1400, f"Sharded copy: 16 shards, {sh['growTo20Shards']['slots']} hash slots "
                                  "(rows by order id), secondary index on userId", "teal")
    c.arrow([(365, api.y1), (365, 1010)])
    c.text(379, 958, "POST and GET /sharded/orders", 17, color=QUIET)
    rows = box(c, 60, 1055, 1740, 1125, "Rows (ShardedOrders, ShardMap)",
               ["a row lives on the shard of hash(order id); the index on userId is kept in one of three ways"],
               "teal", title_size=19, line_size=17)
    local = box(c, 60, 1190, 600, 1325, "Local index (one per shard)",
                [f"write: {lg['shardsWrittenLocal']} shard",
                 f"read by user: ask all {lg['shardsAskedLocal']} shards", "always consistent with its shard"],
                "teal", title_size=20, line_size=17)
    sync = box(c, 630, 1190, 1170, 1325, "Global index, synchronous",
               [f"write: {lg['shardsWrittenGlobalSync']} shards before the ack",
                f"read: {lg['shardsAskedGlobalCovering']} index shard (covering)",
                f"{lg['shardsAskedGlobalWithRowFetch']} shards with row fetch"],
               "teal", title_size=20, line_size=17)
    late = box(c, 1200, 1190, 1740, 1325, "Global index, asynchronous",
               [f"write: {lg['shardsWrittenGlobalAsync']} shard + outbox message",
                f"applied {st['lagMinMs']:g} to {st['lagMaxMs']:g} ms later", "version guard + recheck on fetch"],
               "teal", title_size=20, line_size=17)
    for b, how in [(local, "on the same shard"), (sync, "on the user's shard, before the ack"),
                   (late, "through an outbox, later")]:
        c.arrow([(b.cx, rows.y1), (b.cx, b.y0)], dash=b is late, color=teal)
        c.text(b.cx + 14, 1146, how, 17, color=teal)
    _lines(c, 60, 1337, [
        ("An index on userId stays with the rows (local: cheap writes, scatter-gather reads) or is partitioned by "
         "userId (global: one-shard reads, a second shard per write).", INK, False),
        ("The asynchronous index is eventually consistent: a read right after a write can miss it, and a stale entry "
         "can point at a row that moved, so every fetched row is checked again (a covering read fetches none).", QUIET, False),
    ], size=16, step=24, width=1690)
    legend(c, [("gray", "client, API, metrics"), ("purple", "planner and executor"), ("blue", "table and B+ trees"),
               ("amber", "online build"), ("green", "pages and disk"), ("red", "LSM, only compared"),
               ("teal", "sharded copy"), ("arrow", "call or lookup"), ("arrow-amber", "index build"),
               ("dash", "examples, simulation"), ("arrow-teal", "index write, at once"),
               ("dash-teal", "index write, later")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _engines(c, bt):
    zone(c, 20, 140, 890, 730, "1. B+ tree vs LSM tree, same workload (btree_vs_lsm.json)", "teal")
    same = {r["engine"]: r for r in bt["sameWorkload"]}
    y = 182
    kinds = {"B+ tree": "blue", "LSM levelled": "teal", "LSM tiered": "green"}
    for title, field in (("write amplification (bytes written per byte inserted)", "writeAmplification"),
                         ("pages read per point lookup", "readAmplificationPagesPerGet"),
                         ("space amplification (bytes on disk per live byte)", "spaceAmplification")):
        c.text(40, y, title, 15, bold=True)
        y += 28
        peak = max(r[field] for r in same.values())
        for name, r in same.items():
            _bar(c, 50, y, name, r[field], peak, kinds[name], width=420, label_w=170)
            y += 30
        y += 8
    ins = bt["bplusTree"]["insert100k"]
    c.text(40, y, "100,000 inserts: how full the B+ tree leaves end up", 15, bold=True)
    y += 28
    for label, r, kind in (("increasing, append split", ins["increasingKeysAppendSplit"], "green"),
                           ("increasing, 50/50 split", ins["increasingKeysHalfSplit"], "red"),
                           ("random keys", ins["randomKeys"], "amber")):
        _bar(c, 50, y, label, r["leafFill"], 1.0, kind, width=300, label_w=230,
             text=f"{r['leafFill']:.0%} full, {r['leafPages']:,} leaves")
        y += 30


def _indexes(c, cc):
    zone(c, 910, 140, 1780, 730, "2. Column order, covering and partial indexes (composite_and_covering.json)",
         "blue")

    def plan(sec, name):
        return next(p for p in sec["plans"] if p["plan"] == name)

    co = cc["columnOrder"]
    q = co["query"]
    y = 182
    y = _lines(c, 930, y, [(f"WHERE userId = {q['userId']} AND createdAt in a 5-day range "
                            f"({co['actualRows']} rows): equality column first, range column last", INK, True)],
               size=15, step=22, width=830)
    good, bad = plan(co, "IndexScan(orders_user_created)"), plan(co, "IndexScan(orders_created_user)")
    peak = bad["pageAccesses"]
    _bar(c, 940, y, "(userId, createdAt)", good["pageAccesses"], peak, "green", width=330, label_w=200,
         text=f"{good['pageAccesses']} pages, {good['indexEntries']} entries")
    y += 30
    _bar(c, 940, y, "(createdAt, userId)", bad["pageAccesses"], peak, "red", width=330, label_w=200,
         text=f"{bad['pageAccesses']} pages, {bad['indexEntries']:,} entries")
    y += 44
    cov = cc["covering"]
    a = plan(cov["allColumns"], "IndexScan(orders_user_created)")
    b = plan(cov["indexedColumnsOnly"], "IndexOnlyScan(orders_user_created)")
    y = _lines(c, 930, y, [(f"WHERE userId = 42 ({cov['allColumns']['actualRows']} rows): include amount so "
                            "the index covers the query", INK, True)], size=15, step=22, width=830)
    _bar(c, 940, y, "SELECT * (heap fetch)", a["pageAccesses"], a["pageAccesses"], "amber", width=330, label_w=200,
         text=f"IndexScan, {a['pageAccesses']} pages")
    y += 30
    _bar(c, 940, y, "id, createdAt, amount", b["pageAccesses"], a["pageAccesses"], "green", width=330,
         label_w=200, text=f"IndexOnlyScan, {b['pageAccesses']} pages")
    y += 44
    pa = cc["partial"]
    idx = {i["name"]: i for i in cc["table"]["indexes"]}
    pend, stat = idx["orders_pending"], idx["orders_status_created"]
    y = _lines(c, 930, y, [(f"Pending orders in a range ({pa['actualRows']} rows): a partial index holds only "
                            "the rows its WHERE matches", INK, True)], size=15, step=22, width=830)
    _bar(c, 940, y, "orders_pending (partial)", pend["leafPages"], stat["leafPages"], "green", width=330, label_w=200,
         text=f"{pend['entries']:,} entries, {pend['leafPages']} leaves")
    y += 30
    _bar(c, 940, y, "(status, createdAt)", stat["leafPages"], stat["leafPages"], "blue", width=330, label_w=200,
         text=f"{stat['entries']:,} entries, {stat['leafPages']:,} leaves")
    y += 40
    pp, ps = plan(pa, "IndexScan(orders_pending)"), plan(pa, "IndexScan(orders_status_created)")
    y = _lines(c, 930, y, [f"Both read about {pp['pageAccesses']} pages here, but the partial index is "
                       f"{stat['leafPages'] // pend['leafPages']}x smaller to keep in memory and to update; "
                       f"the planner estimated {ps['estimatedCost']:g} vs {pp['estimatedCost']:g}."],
           size=15, step=22, width=830)
    paid = cc["statusEquality"][0]
    y += 14
    c.text(930, y, "Rules the numbers back", 15, bold=True)
    y += 28
    _lines(c, 940, y, [
        ("1. Equality columns first, the range column last: the range then reads one contiguous slice.", INK, False),
        ("2. Include the columns a hot query selects, and it never touches the heap.", INK, False),
        ("3. Index only the rows you query (WHERE status = pending): smaller, cheaper to write.", INK, False),
        (f"4. An index on a column most rows share is not used: status = paid matches "
         f"{paid['actualRows'] / 100_000:.0%} of rows, so the planner scans.", INK, False),
    ], size=15, step=22, width=820, gap=4)


def _planner(c, cc):
    zone(c, 20, 760, 890, 1250, "3. When the planner prefers a full scan (selectivityCrossover)", "purple")
    y = 802
    y = _lines(c, 40, y, ["WHERE amount BETWEEN ... on 100,000 rows in 3,031 heap pages. Actual cost of each plan, "
                          "in the planner's units, after running it on a cold cache:"], size=15, step=22, width=830)
    cols = [(40, "share of rows"), (190, "rows"), (290, "chosen"), (510, "index scan"), (650, "full scan"),
            (780, "right?")]
    for x, h in cols:
        c.text(x, y + 6, h, 15, bold=True, color=PAL["purple"][0])
    y += 38
    for s in cc["selectivityCrossover"]:
        idx = next(p for p in s["plans"] if p["plan"].startswith("IndexScan"))
        seq = next(p for p in s["plans"] if p["plan"] == "SeqScan")
        ok = s["chosen"] == s["bestByActualCost"]
        chosen = "index scan" if s["chosen"].startswith("IndexScan") else "full scan"
        c.text(40, y, f"{s['share']:.1%}", 15, bold=True)
        c.text(190, y, f"{s['actualRows']:,}", 15)
        c.text(290, y, chosen, 15, bold=True, color=PAL["green" if chosen == "index scan" else "blue"][0])
        c.text(510, y, f"{idx['actualCost']:,.0f}", 15, color=INK)
        c.text(650, y, f"{seq['actualCost']:,.0f}", 15, color=INK)
        c.text(780, y, "yes" if ok else "no", 15, bold=True, color=PAL["green" if ok else "red"][0])
        y += 30
    ws = cc["withoutStatistics"]
    y += 10
    y = _lines(c, 40, y, [
        ("Random heap reads cost 4x a sequential page, so past a few percent of the rows the full scan wins.",
         INK, False),
        (f"Without ANALYZE the planner guesses: status = paid is estimated at {ws['paidNeverAnalyzed']['estimatedRows']} "
         f"rows (really {ws['paidNeverAnalyzed']['actualRows']:,}) and it picks the index; a narrow amount range is "
         f"guessed at {ws['narrowRangeNeverAnalyzed']['estimatedRows']:,} rows (really "
         f"{ws['narrowRangeNeverAnalyzed']['actualRows']}) and it scans the table.", QUIET, False),
    ], size=15, step=22, width=830, gap=6)
    rp = cc["randomPageCost"]
    hdd, ssd = rp["randomPageCost4"], rp["randomPageCost1_1"]
    best = {k: next(p for p in v["plans"] if p["plan"] == v["bestByActualCost"])["actualCost"]
            for k, v in (("cancelled", hdd), ("shipped", cc["statusEquality"][1]))}
    _lines(c, 40, y + 4, [
        (f"Two misses with random_page_cost 4: for status = shipped and cancelled it scans (4,281), though the index "
         f"costs {best['shipped']:,.0f} and {best['cancelled']:,.0f}: the heap fetches come in id order, so read-ahead "
         "makes them nearly sequential.", QUIET, False),
        (f"With 1.1 (an SSD) it picks the index for cancelled ({hdd['actualRows']:,} rows), which really is cheaper "
         f"({ssd['plans'][0]['actualCost']:,.0f} vs 4,281).", QUIET, False),
    ], size=15, step=22, width=830, gap=6)


def _builds(c, wb):
    zone(c, 910, 760, 1780, 1250, "4. Index writes, online builds and bloat (write_cost_and_builds.json)", "amber")
    y = 802
    c.text(930, y, "Pages touched per insert, by secondary indexes", 15, bold=True)
    y += 28
    rows = wb["pagesPerInsert"]
    peak = rows[-1]["pageAccessesPerInsert"]
    for r in rows:
        _bar(c, 940, y, f"{r['secondaryIndexes']} index" + ("" if r["secondaryIndexes"] == 1 else "es"), r["pageAccessesPerInsert"], peak, "amber", width=330,
             label_w=120, text=f"{r['pageAccessesPerInsert']:g} pages, {r['pageWritesPerInsert']:g} written")
        y += 30
    ob = wb["onlineVsBlockingBuild"]
    y += 12
    c.text(930, y, f"Build an index on {ob['blocking']['entries']:,} rows while 10,000 inserts/s arrive", 15,
           bold=True)
    y += 28
    peak = ob["blocking"]["longestInsertWaitMs"]
    _bar(c, 940, y, "blocking build", ob["blocking"]["longestInsertWaitMs"], peak, "red", width=330, label_w=160,
         text=f"inserts wait up to {ob['blocking']['longestInsertWaitMs']:g} ms")
    y += 30
    _bar(c, 940, y, "online build", ob["online"]["longestInsertWaitMs"], peak, "green", width=330, label_w=160,
         text=f"up to {ob['online']['longestInsertWaitMs']:g} ms")
    y += 34
    nc = wb["buildWithoutCatchUp"]
    y = _lines(c, 930, y, [
        (f"Online: {ob['online']['batches']} batches, {ob['online']['changesLogged']:,} concurrent changes logged and "
         f"applied in {ob['online']['catchUpSteps']} catch-up steps; verify passes.", INK, False),
        (f"Without the catch-up: {nc['verify'].replace('orders_seller_status', 'the index')}.", PAL["red"][0], False),
    ], size=15, step=22, width=830, gap=4)
    y += 8
    b0, b4 = wb["bloatAndRebuild"]
    c.text(930, y, "Delete 90% of the rows, then REINDEX", 15, bold=True)
    y += 28
    for label, v, kind in ((f"empty pages only: {b0['leafFillAfterDeletes']:.0%} full", b0["leafPagesAfterDeletes"],
                            "red"),
                           (f"merge below 40%: {b4['leafFillAfterDeletes']:.0%} full", b4["leafPagesAfterDeletes"],
                            "amber"),
                           (f"after REINDEX: {b0['leafFillAfterRebuild']:.0%} full", b0["leafPagesAfterRebuild"],
                            "green")):
        _bar(c, 940, y, label, v, b0["leafPagesAfterDeletes"], kind, width=330, label_w=250, text=f"{v} leaves")
        y += 30


def algorithms() -> Canvas:
    bt = golden(PATTERN, "btree_vs_lsm.json")
    cc = golden(PATTERN, "composite_and_covering.json")
    wb = golden(PATTERN, "write_cost_and_builds.json")
    c = Canvas(1340, "How the index structures behave, measured in pages",
               "Each panel is one worked example; the numbers are page accesses counted by the buffer pool, "
               "from the golden files.")
    _engines(c, bt)
    _indexes(c, cc)
    _planner(c, cc)
    _builds(c, wb)
    legend(c, [("blue", "B+ tree"), ("teal", "LSM levelled"), ("green", "better choice"),
               ("amber", "cost or middle ground"), ("red", "bug or worst case"), ("purple", "planner")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def scaling() -> Canvas:
    lt = golden(PATTERN, "load_test.json")
    hp = golden(PATTERN, "hot_pages.json")
    sh = golden(PATTERN, "secondary_indexes_sharded.json")
    c = Canvas(1280, "At scale: the load test, hot index pages and failures",
               "Virtual-clock simulation (load_test.json): the same numbers on every machine. "
               "A 10,000,000-row table is modelled from a 100,000-row sample.")
    se = lt["storageEngines"]
    zone(c, 20, 140, 1780, 440, f"1. Storage engines: {se['opsPerSec']:,} ops/s for {se['seconds']} s, "
                                "4 disk channels, buffer pool = 10% of the B+ tree", "teal")
    cols = [(40, "workload"), (190, "engine"), (360, "point p50/p95/p99 ms"), (620, "range p50/p95/p99 ms"),
            (880, "insert p99 ms"), (1040, "pages per point read"), (1260, "write amp."), (1410, "space amp."),
            (1560, "stalls")]
    for x, h in cols:
        c.text(x, 182, h, 15, bold=True, color=PAL["teal"][0])
    y = 214
    for r in se["runs"]:
        kind = "blue" if r["engine"] == "B+ tree" else "teal" if "levelled" in r["engine"] else "green"
        c.text(40, y, r["workload"], 15)
        c.text(190, y, r["engine"], 15, bold=True, color=PAL[kind][0])
        c.text(360, y, _p(r["pointMs"]), 15, color=INK)
        c.text(620, y, _p(r["rangeMs"]), 15, color=INK)
        c.text(880, y, f"{r['insertMs'][2]:g}", 15, color=INK)
        c.text(1040, y, f"{r['pagesPerPointRead']:g}", 15, color=INK)
        c.text(1260, y, f"{r['writeAmplification']:g}", 15, bold=True, color=PAL[kind][0])
        c.text(1410, y, f"{r['spaceAmplification']:g}", 15, color=INK)
        c.text(1560, y, f"{r['writeStalls']}", 15, color=INK)
        y += 28
    _lines(c, 40, y + 4, [
        "The B+ tree rewrites a 4 KiB page for every 100-byte insert (write amplification above 40) and has the "
        "fastest range scans; tiered compaction writes the least and has the slowest, levelled sits between. Point reads "
        "cost about the same in all three: Bloom filters leave the LSM one page to read.",
    ], size=15, step=22, width=1700)

    wc = lt["secondaryIndexWriteCost"]
    zone(c, 20, 470, 880, 770, f"2. Insert throughput by secondary indexes ({wc['writers']} writers)", "amber")
    y = 515
    peak = wc["runs"][0]["insertsPerSec"]
    for r in wc["runs"]:
        _bar(c, 40, y, f"{r['secondaryIndexes']} indexes", r["insertsPerSec"], peak, "amber", width=380,
             label_w=110, text=f"{r['insertsPerSec']:,.0f}/s")
        y += 32
    y += 6
    for r in wc["runs"]:
        c.text(40, y, f"{r['secondaryIndexes']} indexes: p99 {r['insertMs'][2]:g} ms, {r['pagesPerInsert']:g} pages "
                      f"and {r['diskReadsPerInsert']:g} disk reads per insert", 15, color=QUIET)
        y += 26
    _lines(c, 40, y + 6, ["Each index is one more random leaf to find, read from disk when it is cold, and "
                          "write back."], size=15, step=22, width=820)

    ss = lt["shardedSecondaryIndexes"]
    zone(c, 900, 470, 1780, 770, f"3. Index on userId, {ss['shards']} shards, {ss['queriesPerSec']:,} queries/s "
                                 f"+ {ss['insertsPerSec']:,} inserts/s", "purple")
    cols = [(920, "index"), (1060, "shards/query"), (1190, "query p99"), (1310, "insert p50"),
            (1430, "cross-shard"), (1560, "stale reads")]
    for x, h in cols:
        c.text(x, 515, h, 15, bold=True, color=PAL["purple"][0])
    y = 547
    for r in ss["runs"]:
        c.text(920, y, r["index"], 15, bold=True)
        c.text(1060, y, f"{r['shardsPerQuery']:g}", 15, color=INK)
        c.text(1190, y, f"{r['queryMs'][2]:g} ms", 15, color=INK)
        c.text(1310, y, f"{r['insertMs'][0]:g} ms", 15, color=INK)
        c.text(1430, y, f"{r['crossShardInserts']:.0%}", 15, color=INK)
        bad = r["staleFollowUps"] > 0
        c.text(1560, y, f"{r['staleFollowUps']:.0%}", 15, bold=True, color=PAL["red" if bad else "green"][0])
        y += 30
    asy = ss["runs"][2]
    _lines(c, 920, y + 6, [
        "A local read waits for the slowest of 16 shards; a synchronous global index makes most inserts "
        f"cross-shard; the asynchronous one lags (up to {asy['indexLagMaxMs']:g} ms here), so a read 5 ms after "
        "a write often misses it.",
        (f"Shard requests per second: local {ss['runs'][0]['shardRequestsPerSec']:,.0f}, global sync "
         f"{ss['runs'][1]['shardRequestsPerSec']:,.0f}, global async {ss['runs'][2]['shardRequestsPerSec']:,.0f} "
         "(a follow-up read per insert included): the scatter-gather costs 16 shard reads per query.", INK, False),
    ], size=15, step=22, width=840, gap=6)

    zone(c, 20, 800, 880, 1190, "4. Hot index pages: which key to index (hot_pages.json)", "red")
    y = 842
    kinds = {"sequential": "red", "random_uuid": "amber", "hashed_prefix_16": "green"}
    names = {"sequential": "sequential id", "random_uuid": "random UUID", "hashed_prefix_16": "16 hashed prefixes"}
    c.text(40, y, "share of 64 concurrent inserts landing on the busiest leaf", 15, bold=True)
    y += 28
    for r in hp:
        _bar(c, 50, y, names[r["keys"]], r["hottestLeafShareOf64Inserts"], 1.0, kinds[r["keys"]], width=300,
             label_w=190, text=f"{r['hottestLeafShareOf64Inserts']:.1%}")
        y += 30
    y += 8
    c.text(40, y, "disk reads per insert, buffer pool = 10% of the index", 15, bold=True)
    y += 28
    for r in hp:
        _bar(c, 50, y, names[r["keys"]], r["diskReadsPerInsertWithPoolAt10Percent"], 1.0, kinds[r["keys"]],
             width=300, label_w=190, text=f"{r['diskReadsPerInsertWithPoolAt10Percent']:g}, leaves "
                                          f"{r['leafFill']:.0%} full")
        y += 30
    y += 8
    _lines(c, 40, y, [f"Range-partitioned over 16 shards, sequential ids send "
                      f"{hp[0]['hottestShardShareRangePartitioned16']:.0%} of inserts to one shard; hashed prefixes "
                      f"{hp[2]['hottestShardShareRangePartitioned16']:.1%}."], size=15, step=22, width=820)

    zone(c, 900, 800, 1780, 1190, "5. Failures and growth (secondary_indexes_sharded.json)", "gray")
    y = 842
    down = sh["indexShardDown"]
    c.text(920, y, f"Shard {down['globalSync']['downShard']} (rows and index) down for {down['globalSync']['downForMs']} ms "
                   f"during {down['globalSync']['inserts']:,} inserts", 15, bold=True)
    y += 28
    for label, r, kind in (("global sync", down["globalSync"], "red"), ("global async", down["globalAsync"], "amber")):
        _bar(c, 930, y, label, r["writesRefused"], down["globalSync"]["writesRefused"], kind, width=200, label_w=140,
             text=f"{r['writesRefused']} refused, {r['retries']} retries, {r['missingEntriesAfterRecovery']} missing "
                  "after")
        y += 30
    ro = sh["reorderedUpdates"]
    rc = sh["recheckOnFetch"]
    dup = sh["duplicateMessages"]
    gr = sh["growTo20Shards"]
    hu = sh["hotUser"][1]
    y += 8
    _lines(c, 920, y, [
        (f"Reordered index messages: {ro[0]['ghostEntries']} ghost entries without a version guard, "
         f"{ro[1]['ghostEntries']} with it.", INK, False),
        (f"Reading the async index without rechecking the row returned {rc[0]['rowsOfAnotherUserReturned']} rows of "
         f"another user in 1,000 queries; with the recheck {rc[1]['rowsOfAnotherUserReturned']}.", INK, False),
        (f"20% duplicate messages ({dup['duplicatesDelivered']:,} delivered): {dup['ghostEntries']} ghosts, "
         f"{dup['missingEntries']} missing.", INK, False),
        (f"Grow 16 to 20 shards: {gr['slotsMoved']} of {gr['slots']} slots, {gr['rowsMoved']:,} of {gr['rows']:,} "
         f"rows move (hash mod N would move {gr['hashModNWouldMove']:,}).", INK, False),
        (f"Skewed users (Zipf 1.1): the busiest shard gets {hu['hottestShardShare']:.0%} of global index reads "
         f"(even share {hu['evenShare']:.1%}).", INK, False),
    ], size=15, step=22, width=840, gap=6)
    legend(c, [("blue", "B+ tree"), ("teal", "LSM levelled"), ("green", "LSM tiered, good"),
               ("amber", "cost"), ("red", "hot spot or failure"), ("purple", "shards")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

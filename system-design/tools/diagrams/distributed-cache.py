"""Diagrams for system-design/distributed-cache (Go).

Every number in the second image is read from the folder's golden files:
replica placement (sharding.json), reads with nodes down (failover.json),
the near-cache timeline (near_cache.json) and cache-aside hit ratios and
database time (cache_aside.json).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "distributed-cache"

NODE_COLORS = {"a": "blue", "b": "amber", "c": "purple"}


def paragraph(c: Canvas, x, y, s, width, size=17, color=QUIET, step=24):
    """Wrapped grey text; returns the y below it."""
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def architecture() -> Canvas:
    c = Canvas(960, "Distributed cache: sharded, replicated nodes with a near cache",
               "distributed-cache/ (Go). The application reads through CacheAside; the Client shards keys over "
               "HTTP nodes with consistent hashing.")
    app = box(c, 30, 190, 230, 300, "Application", ["Get / Update"], "gray")
    db = box(c, 30, 640, 230, 780, "SlowDB", ["5 ms per call", "(fake), row", "versions"], "teal")

    zone(c, 280, 150, 1000, 820, "Application process", "purple")
    aside = box(c, 320, 200, 960, 310, "CacheAside  (cacheaside.go)",
                ["read cache -> miss -> read DB -> fill with row version", "update: write DB, then tombstone"],
                "blue")
    cl = box(c, 320, 380, 700, 560, "Client  (client.go)",
             ["ring: 160 vnodes per node", "replication factor 2", "write all, read first live",
              "failover on node down"], "blue")
    near = box(c, 740, 380, 960, 560, "Near cache", ["nearcache.go", "hot keys only", "revalidate after 5 s",
                                                   "with If-None-Match"], "amber")
    box(c, 320, 650, 700, 780, "Versions", ["Counter for Set, or the", "database row version", "for fills"],
        "gray")
    box(c, 740, 650, 960, 780, "Clock", ["FakeClock in tests:", "TTLs, revalidation,", "DB latency"], "gray")

    nodes = [("Node a", "127.0.0.1:port", "green"), ("Node b  (down)", "503 -> failover", "red"),
             ("Node c", "127.0.0.1:port", "green")]
    nb = [box(c, 1100, 160 + i * 175, 1440, 290 + i * 175, t, ["Store: LRU + TTL", s], k, title_size=21,
              line_size=17) for i, (t, s, k) in enumerate(nodes)]
    box(c, 1520, 160, 1780, 640, "Node HTTP API", ["node.go", "", "GET /cache/{key}", "  ETag: \"v5\"",
                                                  "  304 if unchanged", "PUT ?version=&ttl_ms=",
                                                  "  409 if stale", "DELETE ?version=", "GET /stats",
                                                  "GET /healthz"], "gray", line_size=17)

    c.arrow([(app.x1, 245), (aside.x0, 245)])
    c.arrow([(aside.x0, 285), (258, 285), (258, db.cy), (db.x1, db.cy)], "on miss / update", at=(258, 470),
            color=PAL["teal"][0], label_color=PAL["teal"][0])
    c.arrow([(640, aside.y1), (640, cl.y0)], "Get / SetAt / DeleteAt", at=(640, 345))
    c.arrow([(cl.x1, 470), (near.x0, 470)], both=True)
    c.arrow([(510, cl.y1), (510, 605), (1060, 605), (1060, nb[0].cy), (nb[0].x0, nb[0].cy)], "HTTP",
            at=(860, 605))
    c.arrow([(1060, nb[1].cy), (nb[1].x0, nb[1].cy)], color=PAL["red"][0])
    c.arrow([(1060, nb[2].cy), (nb[2].x0, nb[2].cy)])
    c.arrow([(nb[2].x1, nb[2].cy), (1480, nb[2].cy), (1480, 400), (1520, 400)], dash=True)
    legend(c, [("blue", "client side"), ("amber", "near cache"), ("green", "cache node"), ("red", "node down"),
               ("teal", "database"), ("gray", "support"), ("arrow", "call"), ("dash", "serves")])
    return c


def bar(c: Canvas, x, y, w, h, kind):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 4), y + h, 5, fill, stroke, 2)


def algorithms() -> Canvas:
    c = Canvas(1400, "Distributed cache: placement, failover, the near cache and cache-aside",
               "Every number is read from distributed-cache/tests/regression/golden/*.json.")

    # 1. Sharding with replication factor 2 --------------------------------------
    sh = golden(PATTERN, "sharding.json")
    zone(c, 20, 140, 880, 720, "1. Each key on 2 of 3 nodes", "blue")
    c.text(40, 176, f"replication {sh['replication']}, first keys of sharding.json (primary first)", 17,
           color=QUIET)
    y = 214
    for k, owners in list(sh["replicas_first_10"].items())[:6]:
        c.text(40, y + 6, k, 18, mono=True)
        x = 160
        for j, n in enumerate(owners):
            b = chip(c, x, y, f"{n}  {'primary' if j == 0 else 'replica'}", NODE_COLORS[n], 17, bold=j == 0)
            x = b.x1 + 14
        y += 46
    c.text(40, y + 14, f"{sh['keys']:,} keys written:", 18, bold=True)
    y += 54
    top = max(sh["stored_per_node"].values())
    for n in ("a", "b", "c"):
        c.text(40, y + 4, f"node {n}", 18, bold=True)
        bar(c, 140, y, 420 * sh["stored_per_node"][n] / top, 28, NODE_COLORS[n])
        c.text(570, y + 4, f"{sh['stored_per_node'][n]:,} stored, {sh['primary_counts'][n]:,} as primary", 17,
               color=QUIET)
        y += 40
    paragraph(c, 40, y + 10, "Every node holds about 2/3 of the keys: twice the memory buys surviving any one "
              "node.", 820)

    # 2. Failover reads -------------------------------------------------------------
    fo = golden(PATTERN, "failover.json")
    zone(c, 900, 140, 1780, 720, "2. Reads when nodes go down", "red")
    c.text(920, 176, f"{fo['keys']} keys written to a, b, c; then read them all again (failover.json)", 17,
           color=QUIET)
    rows = [("all healthy", fo["read_all_healthy"]), ("b down", fo["read_all_b_down"]),
            ("b and c down", fo["read_all_b_and_c_down"])]
    y = 230
    for label, r in rows:
        c.text(920, y, label, 19, bold=True)
        hits_w = 560 * r["hits"] / fo["keys"]
        bar(c, 1100, y - 2, hits_w, 30, "green")
        if r["errors"]:
            bar(c, 1100 + hits_w, y - 2, 560 * r["errors"] / fo["keys"], 30, "red")
        c.text(1100, y + 38, f"{r['hits']} hits, {r['errors']} errors, {r['failovers']} replicas skipped", 17,
               color=QUIET)
        y += 100
    y = paragraph(c, 920, y,
                  f"With b and c both down, the {fo['keys_with_both_replicas_on_b_c']} keys whose two replicas "
                  "are exactly b and c have no copy left: the errors.", 840)
    paragraph(c, 920, y + 10,
              f"Writes while b is down reach one replica ({fo['partial_writes_while_b_down']} of "
              f"{fo['writes_while_b_down']} were partial). When b returns with its old data, "
              f"{fo['stale_reads_after_b_returns']} reads return the old value: no read repair, so TTLs "
              "must stay short.", 840)

    # 3. Near cache timeline ----------------------------------------------------
    nc = golden(PATTERN, "near_cache.json")
    zone(c, 20, 740, 1100, 1310, "3. Near cache: a hot key in client A, updated by client B", "amber")
    cfg = nc["config"]
    c.text(40, 776, f"hot after {cfg['hot_after']} reads, revalidate after {cfg['revalidate_after_ms'] / 1000:g} s "
           "(near_cache.json)", 17, color=QUIET)
    kinds = {"cluster": "blue", "near cache": "amber", "revalidated: new version": "green",
             "revalidated: 304 not modified": "teal"}
    y = 816
    for ev in nc["timeline"]:
        c.text(40, y + 4, f"{ev['at_ms'] / 1000:5.1f} s", 17, mono=True)
        c.text(150, y + 4, f"{ev['who']}: {ev['op']}", 17, bold=ev["who"] == "B")
        kind = "red" if ev["who"] == "B" else kinds[ev["source"]]
        chip(c, 340, y, f"{ev['value']}  ({ev['source']})", kind, 16, h=30)
        y += 40
    st = nc["client_a_stats"]
    x = 790
    c.text(x, 816, "Client A, 10 reads:", 18, bold=True)
    for i, (label, v) in enumerate((("near-cache hits", st["near_hits"]), ("cluster hits", st["hits"]),
                                    ("revalidations", st["revalidations"]), ("304 not modified", st["not_modified"]))):
        c.text(x, 852 + i * 30, f"{v}  {label}", 17, color=QUIET)
    c.text(x, 1000, f"{nc['reads_of_hot_key']} reads of the hot key", 18, bold=True)
    c.text(x, 1030, "reaching its owner node:", 18, bold=True)
    bar(c, x, 1070, 280, 28, "red")
    c.text(x, 1104, f"{nc['owner_reads_without']} without a near cache", 17, color=QUIET)
    bar(c, x, 1140, 280 * nc["owner_reads_with_near"] / nc["owner_reads_without"], 28, "green")
    c.text(x, 1174, f"{nc['owner_reads_with_near']} with it", 17, color=QUIET)
    paragraph(c, 40, 1262, "A keeps serving v1 for up to 5 s after B's write: the staleness bought with the speed.",
              1040)

    # 4. Cache-aside -------------------------------------------------------------
    ca = golden(PATTERN, "cache_aside.json")
    zone(c, 1120, 740, 1780, 1310, "4. Cache-aside in front of a slow DB", "teal")
    c.text(1140, 776, f"{ca['reads']:,} skewed reads over {ca['rows_in_db']} rows, "
           f"{ca['db_latency_ms']} ms per DB call", 17, color=QUIET)
    c.text(1140, 800, "(cache_aside.json)", 17, color=QUIET)
    y = 850
    c.text(1140, y, "no cache", 18, bold=True)
    bar(c, 1300, y - 2, 300, 28, "red")
    c.text(1300, y + 32, f"{ca['no_cache_db_time_ms'] / 1000:.1f} s in the database", 17, color=QUIET)
    y += 90
    for row in ca["with_cache"]:
        c.text(1140, y, f"{row['node_capacity']} per node", 18, bold=True)
        w = 300 * row["db_time_ms"] / ca["no_cache_db_time_ms"]
        bar(c, 1300, y - 2, w, 28, "gray")
        c.text(1300, y + 32, f"{row['hit_permille'] / 10:.1f}% hits, {row['db_time_ms'] / 1000:.2f} s in DB", 17,
               color=QUIET)
        y += 90
    paragraph(c, 1140, y, "Bar = time spent in the database. With room for 100 entries per node the hot keys fit, "
              "and ~90% of reads never reach the database.", 620)
    legend(c, [("blue", "node a / cluster"), ("amber", "node b / near cache"), ("purple", "node c"),
               ("green", "hit / revalidated"), ("teal", "304 not modified"), ("gray", "DB time"),
               ("red", "error, miss, or B")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

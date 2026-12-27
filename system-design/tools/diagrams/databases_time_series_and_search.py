"""Diagrams of system-design/databases/time-series-and-search (Python 3.12).

architecture: one service, two stores. The time-series store (4 shards by series hash: head with
              postings, XOR chunks and an out-of-order buffer, 2 h blocks, rollups and retention
              tiers, the query engine with limits) and the search store (4 shards with a replica:
              version map, translog, buffer, refresh into immutable segments, merges, and the
              scatter-gather coordinator with an optional statistics round).
algorithms:   (1) Gorilla compression: bytes per sample by kind of series, jitter, chunk length;
              (2) cardinality: head memory as labels are added, and the series limit;
              (3) near-real-time search: refresh, segments, merges, tombstones, translog;
              (4) distributed scoring: local IDF on skewed shards against DFS, and per-shard k.
scaling:      (1) the metrics load test with a cardinality explosion; (2) the search load test,
              1, 4 and 16 shards, refresh 1 s and 30 s; (3) how to shard a TSDB; (4) search
              shard failures, retries and timeouts.

Every number drawn is read from databases/time-series-and-search/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

import math

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "databases/time-series-and-search"

LIGHT = (203, 208, 216)


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _bar(c, x, y, value, scale, kind, label, h=22, size=14, min_w=3):
    """A horizontal bar of ``value * scale`` pixels with its label after it."""
    w = max(min_w, value * scale)
    c.rect(x, y, x + w, y + h, 5, PAL[kind][1], PAL[kind][0], 1.6)
    c.text(x + w + 8, y + (h - 18) / 2, label, size, bold=True, color=PAL[kind][0])


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    sim = golden(PATTERN, "load_simulation.json")
    mw = sim["metrics_workload"]
    steady = sim["metrics"][0]
    amber = PAL["amber"][0]
    c = Canvas(1340, "Time-series and search: two specialised stores behind one API",
               "databases/time-series-and-search/ (Python 3.12, standard library). Port 18120: POST /write, "
               "GET /query, POST /docs, GET /search, GET /metrics.")
    agents = box(c, 20, 140, 260, 235, "Scrapers, agents", [f"{mw['series']:,} series", "every 10 s"], "gray",
                 title_size=19, line_size=16)
    dash = box(c, 20, 255, 260, 350, "Dashboards, alerts", ["PromQL subset"], "gray", title_size=19, line_size=16)
    apps = box(c, 1540, 140, 1780, 235, "Applications", ["index, update,", "delete documents"], "gray",
               title_size=19, line_size=16)
    users = box(c, 1540, 255, 1780, 350, "Users", ["full-text search"], "gray", title_size=19, line_size=16)
    api = box(c, 340, 140, 1460, 350, "HTTP service (one process, one lock)",
              ["routes, request ids, JSON logs, 400 / 409 / 422 / 429 / 503 with reasons",
               "GET /metrics: Prometheus text for both stores",
               "every read or write first runs what is due: refreshes, block cuts, retention"],
              "purple", title_size=21, line_size=17)
    c.arrow([(agents.x1, 190), (api.x0, 190)])
    c.text_c(296, 172, "/write", 17, color=QUIET)
    c.arrow([(dash.x1, 305), (api.x0, 305)])
    c.text_c(296, 287, "/query", 17, color=QUIET)
    c.arrow([(apps.x0, 190), (api.x1, 190)])
    c.text_c(1504, 172, "/docs", 17, color=QUIET)
    c.arrow([(users.x0, 305), (api.x1, 305)])
    c.text_c(1504, 287, "/search", 17, color=QUIET)

    # time-series store
    zone(c, 20, 420, 890, 1210, f"TSDB: {mw['shards']} shards by series hash", "blue")
    lim = box(c, 45, 480, 455, 630, "Write limits",
              ["series per metric (cardinality)", "out_of_bounds: too late",
               "too_far_in_future: a clock ahead",
               "duplicate_conflict: same time, other value"], "red", title_size=19, line_size=17)
    eng = box(c, 555, 480, 850, 630, "Query engine",
              ["selectors, rate, increase,", "*_over_time, sum/avg/max by;", "series limit checked",
               "on the index first"], "blue", title_size=19, line_size=17)
    head = box(c, 45, 710, 455, 880, "Head (memory), per shard",
               ["series: metric + sorted labels", "postings: label pair -> series refs",
                "open XOR chunk, 120 samples", "out-of-order buffer, 10 min"], "blue", title_size=19, line_size=17)
    blk = box(c, 555, 710, 850, 880, "Blocks (immutable)",
              ["one per 2 h window, cut", "once late samples can no", "longer arrive: chunks and",
               "their own postings"], "teal", title_size=19, line_size=17)
    ret = box(c, 45, 950, 455, 1095, "Retention tiers",
              ["raw 15 days, 1m 90 days, 1h 2 years", "a query picks the tier from", "its age, step and window"], "amber",
              title_size=19, line_size=17)
    roll = box(c, 555, 950, 850, 1095, "Rollups",
               ["1m and 1h rows: count sum", "min max last counter;", "percentiles do not roll up"], "amber",
               title_size=19, line_size=17)
    c.arrow([(430, api.y1), (430, lim.y0)])
    c.text(444, 367, "append, by jump hash of the series", 17, color=QUIET)
    c.arrow([(800, api.y1), (800, eng.y0)])
    c.text(814, 367, "query", 17, color=QUIET)
    c.arrow([(200, lim.y1), (200, head.y0)])
    c.text(214, 646, "accepted samples", 17, color=QUIET)
    c.arrow([(head.x1, 770), (blk.x0, 770)])
    c.text_c(502, 752, "cut", 17, color=QUIET)
    c.arrow([(700, blk.y1), (700, roll.y0)])
    c.text(714, 905, "at the cut", 17, color=QUIET)
    c.arrow([(600, eng.y1), (600, 670), (430, 670), (430, head.y0)], dash=True)
    c.arrow([(700, eng.y1), (700, blk.y0)], dash=True)
    c.arrow([(eng.x1, 555), (871, 555), (871, 1020), (roll.x1, 1020)], dash=True)
    c.arrow([(ret.x1, 990), (505, 990), (505, 840), (blk.x0, 840)], color=amber)
    c.arrow([(ret.x1, 1050), (roll.x0, 1050)], color=amber)
    c.text(45, 1116, f"Steady state: {steady['ingest_points_per_s']:,} points/s, {steady['bytes_per_series']} bytes "
                     f"a series in the head, {steady['marginal_bytes_per_point']} bytes for each further sample.", 17, color=QUIET)
    c.text(45, 1146, "Memory follows series, not samples: a label with unbounded values is the outage.", 17,
           bold=True, color=PAL["red"][0])

    # search store
    zone(c, 910, 420, 1780, 1210, "Search: 4 shards x 2 copies", "green")
    c.rect(935, 480, 1320, 640, 14, PAL["green"][1], PAL["green"][0], 2.5)
    c.text(1127, 492, "Route to a shard", 19, bold=True, anchor="m")
    c.text(1127, 520, "hash(id) mod shards, or by tenant", 17, anchor="m")
    for i in range(4):
        chip(c, 962 + 175 * (i % 2), 550 + 42 * (i // 2), f"shard {i}: p + r", "green", size=17, h=34, pad=14)
    vm = box(c, 935, 740, 1320, 890, "Primary copy: write path",
             ["version map: real-time get", "translog: fsync, then 2xx",
              "buffer: analysed, not searchable"], "green", title_size=19, line_size=17)
    rep = box(c, 935, 965, 1320, 1095, "Replica copy: same write path",
              ["ignores an older external version,", "refreshes half an interval later"], "green", title_size=19,
              line_size=17)
    coord = box(c, 1420, 480, 1755, 680, "Coordinator",
                ["analyse, scatter, gather, merge, fetch", "dfs_query_then_fetch: sum the term",
                 "statistics first, so shards score alike", "per-shard timeout, retry the other",
                 "copy with backoff, report failed shards"],
                "purple", title_size=19, line_size=16)
    seg = box(c, 1420, 740, 1755, 1095, "Immutable segments",
              ["per copy; one copy of each", "shard answers with its top k", "by BM25 score", "",
               "refresh: buffer -> new segment", "delete = tombstone until a merge", "tiered merge, 10 a tier"], "teal",
              title_size=19, line_size=17)
    c.arrow([(1280, api.y1), (1280, 480)])
    c.text(1266, 367, "index, delete", 17, color=QUIET, anchor="r")
    c.arrow([(1440, api.y1), (1440, coord.y0)])
    c.text(1454, 367, "search", 17, color=QUIET)
    c.arrow([(1127, 640), (1127, vm.y0)])
    c.text(1141, 679, "write", 17, color=QUIET)
    for y in (815, 1030):
        c.arrow([(vm.x1, y), (seg.x0, y)])
        c.text_c(1370, y - 18, "refresh", 17, color=QUIET)
    c.arrow([(1127, vm.y1), (1127, rep.y0)])
    c.text(1141, 917, "external version", 17, color=QUIET)
    c.arrow([(coord.cx, coord.y1), (coord.cx, seg.y0)], dash=True)
    c.text(coord.cx + 14, 703, "top k", 17, color=QUIET)
    _lines(c, 935, 1112, [
        "Routing by tenant: one shard per tenant; a partition size spreads big ones. "
        "Split 4 -> 8: every document stays or moves to s + 4.",
        "Refresh is the freshness knob: 1 s means more segments and merges; 30 s means 30 s stale.",
    ], size=17, step=27, width=820)
    legend(c, [("blue", "time-series path"), ("teal", "immutable data"), ("amber", "downsampling, retention"),
               ("green", "search path"), ("purple", "API, coordinator"), ("red", "limits"), ("gray", "outside"),
               ("arrow", "request or write"), ("dash", "read"), ("arrow-amber", "drop what is too old")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _compression(c, d):
    zone(c, 20, 140, 890, 640, "1. Gorilla chunks: delta-of-delta timestamps, XOR values", "blue")
    c.text(40, 180, f"{d['samples_per_series']} samples (2 h at 10 s); raw = {d['raw_bytes_per_sample']} bytes "
                    "a sample. Bar: bytes per sample.", 15, color=QUIET)
    rows = [(k["series"], k["bytes_per_sample"], k["ratio"]) for k in d["kinds"]]
    rows.append(("mix of the five", d["mix"]["bytes_per_sample"], d["mix"]["ratio"]))
    scale = 40
    for i, (name, bps, ratio) in enumerate(rows):
        y = 212 + i * 34
        c.text(40, y + 2, name, 14, bold=name.startswith("mix"))
        kind = "green" if bps < 2 else "amber" if bps < 5 else "red"
        _bar(c, 330, y, bps, scale, kind, f"{bps:.2f} B ({ratio:.1f}x)")
    y = 212 + len(rows) * 34 + 10
    c.text(40, y, "timestamp jitter, slow counter:", 14, bold=True)
    for i, j in enumerate(d["jitter"]):
        yy = y + 28 + i * 30
        c.text(40, yy + 2, j["timestamps"].replace(" (2 ms tolerance)", ""), 14)
        kind = "green" if j["bytes_per_sample"] < 2 else "amber"
        _bar(c, 330, yy, j["bytes_per_sample"], scale, kind, f"{j['bytes_per_sample']:.2f} B", h=20)
    cl = d["chunk_length"]
    _lines(c, 40, y + 28 + 3 * 30 + 6, [
        "Samples per chunk: " + ", ".join(f"{r['samples_per_chunk']} -> {r['bytes_per_sample']:.2f} B" for r in cl)
        + ". dod 0 costs 1 bit; an unchanged value 1 bit.",
    ], size=14, step=20, width=830)
    chip(c, 40, 600, "dod: 0 | 10+14b | 110+17b | 1110+20b | 1111+64b", "blue", size=13, h=28, pad=8, mono=True)
    chip(c, 470, 600, "xor: 0 | 10 window | 11 new", "blue", size=13, h=28, pad=8, mono=True)


def _cardinality(c, d):
    zone(c, 910, 140, 1780, 640, f"2. Cardinality: {d['scrapes']} scrapes at {d['interval_s']} s; head memory",
         "red")
    cases = d["cases"]
    top = max(r["memory_bytes"]["total"] for r in cases)
    scale = 420 / top
    for i, r in enumerate(cases):
        y = 184 + i * 76
        c.text(930, y, r["case"], 14, bold=True)
        mb = r["memory_bytes"]["total"] / 1e6
        kind = "red" if r["series"] > 10_000 and not r["rejected_series_limit"] else "green" if mb < 1 else "amber"
        _bar(c, 930, y + 24, r["memory_bytes"]["total"], scale, kind,
             f"{mb:.1f} MB, {r['chunk_bytes_per_sample']:.1f} B a sample", h=20)
        refused = f", {r['rejected_series_limit']:,} samples refused" if r["rejected_series_limit"] else ""
        c.text(1760, y + 2, f"{r['series']:,} series, {r['bytes_per_series']} B each{refused}", 13, color=QUIET,
               anchor="r")
    base, user = cases[0], cases[2]
    empty = (base["memory_bytes"]["total"] - base["memory_bytes"]["chunks"]) / base["series"]
    _lines(c, 930, 494, [
        (f"Each series costs about {empty:.0f} bytes before its first sample (struct, label "
         f"references, postings). A user_id label makes {user['postings_lists']:,} postings lists and "
         f"{user['chunk_bytes_per_sample']:.1f} bytes a sample: short-lived series never reach the cheap part of "
         "a chunk.", QUIET, False),
        ("The limit refuses new series of one metric (429), keeps existing ones, and the query limit refuses a "
         "dashboard before it decodes anything.", QUIET, False),
    ], size=14, step=20, width=830)


def _nrt(c, d):
    zone(c, 20, 660, 890, 1110, "3. Near-real-time search inside one shard copy", "green")
    n = d["nrt"]
    gets = all(r["realtime_get"] for r in n["timeline"])
    c.text(40, 700, f"Indexed at {n['indexed_at_ms']} ms, refresh every {n['refresh_interval_ms']:,} ms; search "
                    f"hits below, real-time get {'finds it every time' if gets else 'misses'}:", 15, bold=True)
    x = 40
    for r in n["timeline"]:
        found = r["search_hits"] > 0
        b = chip(c, x, 730, f"{r['t_ms']} ms: {r['search_hits']} hit" + ("" if r["search_hits"] == 1 else "s"),
                 "green" if found else "red", size=13, h=28, pad=6)
        x = b.x1 + 8
    for x0, h in ((40, "refresh"), (170, "segments made"), (330, "merges"), (430, "write amp."),
                  (560, "segs/search"), (690, "lag mean, max")):
        c.text(x0, 784, h, 14, bold=True, color=PAL["green"][0])
    for i, s in enumerate(d["segments"]):
        y = 812 + i * 28
        c.text(40, y, f"{s['refresh_interval_ms'] / 1000:g} s", 14, bold=True)
        c.text(170, y, f"{s['segments_created']}", 14)
        c.text(330, y, f"{s['merges']}", 14)
        c.text(430, y, f"{s['write_amplification']}", 14)
        c.text(560, y, f"{s['segments_per_search_avg']}", 14)
        c.text(690, y, f"{s['freshness_lag_ms']['mean']:,} / {s['freshness_lag_ms']['max']:,} ms", 14)
    t = d["tombstones"]["rows"]
    cr = {r["durability"]: r for r in d["crash"]}
    _lines(c, 40, 880, [
        (f"Tombstones: after deleting {t[1]['deleted']} 'kafka' documents df stays {t[1]['df_kafka']} (live "
         f"{t[1]['live_matches']}) and a probe scores {t[1]['score_of_probe']}; after the merge df "
         f"{t[2]['df_kafka']}, score {t[2]['score_of_probe']}.", QUIET, False),
        (f"Crash: translog fsync per request lost {cr['request']['lost']} of {cr['request']['acknowledged']:,} "
         f"acknowledged writes; async (5 s) lost {cr['async']['lost']}.", PAL["red"][0], True),
        ("A real-time get reads the version map, so it sees a write at once; a search reads segments.", QUIET,
         False),
    ], size=14, step=20, width=830)


def _distributed(c, d):
    zone(c, 910, 660, 1780, 1110, "4. Scoring across shards: local IDF, DFS, per-shard k", "purple")
    sk = d["idf_skew"]
    c.text(930, 700, f"'{sk['query']}', {sk['docs']:,} documents routed by tenant. df(kafka) / docs per shard:",
           15, color=QUIET)
    top = max(r["df_kafka"] for r in sk["kafka_docs_per_shard"])
    for i, r in enumerate(sk["kafka_docs_per_shard"]):
        y = 732 + i * 30
        c.text(930, y + 1, f"shard {r['shard']}", 14, bold=True)
        share = r["df_kafka"] / r["docs"]
        kind = "red" if share > 0.5 else "green"
        _bar(c, 1020, y, r["df_kafka"], 300 / top, kind, f"{r['df_kafka']} / {r['docs']}", h=20)
    modes = {m["mode"]: m for m in sk["modes"]}
    q, dfs = modes["query_then_fetch"], modes["dfs_query_then_fetch"]
    y = 860
    c.text(930, y, f"query_then_fetch: {q['overlap_with_reference']}/10 of the one-shard top 10, "
                   f"{q['shard_requests']} shard requests", 15, bold=True, color=PAL["red"][0])
    c.text(930, y + 28, f"dfs_query_then_fetch: {dfs['overlap_with_reference']}/10, {dfs['shard_requests']} shard "
                        "requests (a statistics round first)", 15, bold=True, color=PAL["green"][0])
    rows = d["topk_merge"]["rows"]
    c.text(930, y + 70, f"Top {d['topk_merge']['k']} from {d['topk_merge']['shards']} shards, each shard returns:",
           15, color=QUIET)
    x = 930
    for r in rows:
        ok = r["correct_top10"]
        b = chip(c, x, y + 98, f"{r['per_shard_k']}: " + ("correct" if ok else f"{r['missing_from_top10']} missing"),
                 "green" if ok else "red", size=14, h=30, pad=8)
        x = b.x1 + 10
    c.text(930, y + 146, "Skewed shards (tenant routing) need DFS; uniform ones rarely do.", 14, color=QUIET)


def algorithms() -> Canvas:
    c = Canvas(1190, "Compression, cardinality, near-real-time search, distributed scoring",
               "Every number is a worked example from databases/time-series-and-search/tests/regression/golden/ "
               "(make golden).")
    _compression(c, golden(PATTERN, "compression.json"))
    _cardinality(c, golden(PATTERN, "cardinality.json"))
    _nrt(c, golden(PATTERN, "search_segments.json"))
    _distributed(c, golden(PATTERN, "distributed_search.json"))
    legend(c, [("green", "cheap, correct or fresh"), ("amber", "costly"), ("red", "wrong, lost or exploding"),
               ("blue", "encoding"), ("purple", "distributed")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _metrics_load(c, sim):
    mw = sim["metrics_workload"]
    zone(c, 20, 140, 1780, 470,
         f"1. Metrics load test (virtual clock): {mw['series']:,} series every {mw['interval_ms'] // 1000} s on "
         f"{mw['shards']} shards; at {mw['explosion_at_ms'] // 1000} s a user_id label adds "
         f"{mw['new_user_series']:,} series a scrape", "blue")
    cols = [(40, "phase"), (440, "points/s"), (560, "refused/s"), (690, "series"), (810, "B/point"),
            (920, "query p50 / p95 / p99"), (1170, "queries refused"), (1340, "head memory")]
    for x, h in cols:
        c.text(x, 186, h, 15, bold=True, color=PAL["blue"][0])
    top = max(r["head_memory_mb"] for r in sim["metrics"])
    for i, r in enumerate(sim["metrics"]):
        y = 222 + i * 50
        c.text(40, y, r["phase"], 15, bold=True)
        c.text(440, y, f"{r['ingest_points_per_s']:,}", 15)
        ref = r["refused_points_per_s"]
        c.text(560, y, f"{ref:,}", 15, bold=ref > 0, color=PAL["amber"][0] if ref else INK)
        c.text(690, y, f"{r['active_series']:,}", 15)
        c.text(810, y, f"{r['bytes_per_point']}", 15)
        q = r["query_ms"]
        c.text(920, y, f"{q['p50']:.1f} / {q['p95']:.1f} / {q['p99']:.1f} ms", 15)
        c.text(1170, y, f"{r['queries_refused']} of {r['queries']}", 15,
               color=PAL["red"][0] if r["queries_refused"] else INK)
        mb = r["head_memory_mb"]
        kind = "green" if i == 0 else "red" if r["refused_points_per_s"] == 0 else "amber"
        _bar(c, 1340, y - 2, mb, 300 / top, kind, f"{mb} MB")
    steady, boom, lim = sim["metrics"]
    _lines(c, 40, 380, [
        (f"Without a limit the explosion adds {boom['active_series'] - steady['active_series']:,} series and "
         f"{boom['head_memory_mb'] - steady['head_memory_mb']:.1f} MB of head in {mw['duration_ms'] // 2000} s, "
         f"and a dashboard over the metric hits the {mw['max_query_series']:,}-series query limit. With "
         f"{mw['per_metric_limit']:,} series per metric the store refuses {lim['refused_points_per_s']:,} points/s "
         "of the new series (429) and keeps the rest.", QUIET, False),
    ], size=15, step=22, width=1700)


def _search_load(c, sim):
    sw = sim["search_workload"]
    zone(c, 20, 490, 1780, 830,
         f"2. Search load test: {sw['preload_docs']:,} documents, then {sw['docs_per_s']:.0f} documents/s and "
         f"{sw['queries_per_s']:.0f} searches/s, 1 replica (latency modelled: slowest shard + merge)", "green")
    cols = [(40, "configuration"), (330, "fan-out"), (440, "refresh/s"), (560, "segments"),
            (680, "lag mean"), (800, "over 50 ms")]
    for x, h in cols:
        c.text(x, 536, h, 15, bold=True, color=PAL["green"][0])
    c.text(960, 536, "query latency, log scale (green p50, amber p95, red p99)", 15, bold=True,
           color=PAL["green"][0])
    lo, hi = math.log10(0.5), math.log10(100)

    def px(ms):
        return 960 + (math.log10(min(max(ms, 0.5), 100)) - lo) / (hi - lo) * 760

    for i, r in enumerate(sim["search"]):
        y = 572 + i * 48
        c.text(40, y, r["name"], 15, bold=True)
        c.text(330, y, f"{r['shard_requests_per_query']:g}", 15)
        c.text(440, y, f"{r['refreshes_per_s']}", 15)
        c.text(560, y, f"{r['segments_per_shard']}", 15)
        lag = r["freshness_lag_ms"]["mean"]
        c.text(680, y, f"{lag / 1000:.2f} s", 15, bold=lag > 5_000, color=PAL["red"][0] if lag > 5_000 else INK)
        c.text(800, y, f"{r['queries_over_50ms']} of {r['queries']}", 15)
        c.line([(960, y + 11), (1720, y + 11)], LIGHT, 2)
        q = r["query_ms"]
        for ms, k in zip((q["p50"], q["p95"], q["p99"]), ("green", "amber", "red")):
            c.circle(px(ms), y + 11, 7, PAL[k][0])
    yb = 572 + len(sim["search"]) * 48
    for ms, label in ((0.5, "0.5"), (1, "1 ms"), (10, "10"), (100, "100 ms")):
        c.text_c(px(ms), yb - 8, label, 13, color=QUIET)
    one, sixteen = sim["search"][0], sim["search"][2]
    c.text(40, yb + 14, f"Each search asks every shard: 16 shards meet a 60 ms GC pause on one shard "
                        f"{sixteen['queries_over_50ms']} times against {one['queries_over_50ms']} for one shard "
                        "(tail at scale). Refresh 30 s: fewer segments, 30 s stale.", 15, color=QUIET)


def _sharding(c, d):
    zone(c, 20, 850, 890, 1150, f"3. Sharding a TSDB: {d['series']:,} series on {d['shards']} shards", "amber")
    for x, h in ((40, "by"), (130, "appends per shard"), (520, "now max/mean"), (680, "shards for one metric")):
        c.text(x, 892, h, 14, bold=True, color=PAL["amber"][0])
    top = max(a for s in d["strategies"] for a in s["appends_per_shard"])
    for i, s in enumerate(d["strategies"]):
        y = 922 + i * 46
        c.text(40, y + 12, s["strategy"], 15, bold=True)
        now = s["writes_now_max_over_mean"]
        kind = "red" if now > 2 else "green"
        for j, a in enumerate(s["appends_per_shard"]):
            h = 38 * a / top
            c.rect(130 + j * 60, y + 40 - max(h, 1.5), 130 + j * 60 + 48, y + 40, 3, PAL[kind][1], PAL[kind][0], 1.4)
            if h < 22:
                c.text_c(130 + j * 60 + 24, y + 8, f"{a / 1000:.0f}k" if a else "0", 12, color=QUIET)
        c.text(520, y + 12, f"{now:g}", 15, bold=now > 2, color=PAL["red"][0] if now > 2 else INK)
        c.text(680, y + 12, f"{s['query_fanout']['one metric, last 1 h']}", 15)
    a = d["add_shard"]
    _lines(c, 40, 1070, [
        f"Bar height: appends over 6 h. By time: every current write lands on one shard. Adding a shard: jump hash moves "
        f"{a[0]['jump_hash']:.0%} of series ({a[0]['from']} -> {a[0]['to']}), hash mod n "
        f"{a[0]['hash_mod_n']:.0%}.",
    ], size=14, step=20, width=830)


def _failures(c, d):
    f = d["failures"]
    zone(c, 910, 850, 1780, 1150, f"4. Shard failures: timeout {f['shard_timeout_ms']:.0f} ms, retry the other copy",
         "red")
    for x, h in ((930, "case"), (1270, "hits"), (1370, "failed"), (1470, "retries"), (1570, "p50 / max ms")):
        c.text(x, 892, h, 14, bold=True, color=PAL["red"][0])
    for i, r in enumerate(f["rows"]):
        y = 924 + i * 36
        c.text(930, y, r["case"], 14, bold=True)
        c.text(1270, y, f"{r['hits_total']:,}", 14)
        c.text(1370, y, f"{r['shards_failed']}", 14, bold=r["shards_failed"] > 0,
               color=PAL["red"][0] if r["shards_failed"] else INK)
        c.text(1470, y, f"{r['retries']}", 14)
        c.text(1570, y, f"{r['took_ms_p50']} / {r['took_ms_max']}", 14)
    _lines(c, 930, 1074, [
        "Both copies down: partial results, reported in _shards.failed (or 503 with allow_partial=false). "
        "A slow copy costs the timeout once, then the other copy answers.",
    ], size=14, step=20, width=830)


def scaling() -> Canvas:
    sim = golden(PATTERN, "load_simulation.json")
    c = Canvas(1240, "Time-series and search at scale: cardinality, fan-out, freshness, failures",
               "databases/time-series-and-search/ (Python 3.12). Numbers from load_simulation.json, "
               "tsdb_sharding.json and distributed_search.json (virtual clock, deterministic).")
    _metrics_load(c, sim)
    _search_load(c, sim)
    _sharding(c, golden(PATTERN, "tsdb_sharding.json"))
    _failures(c, golden(PATTERN, "distributed_search.json"))
    legend(c, [("green", "healthy, balanced, fast"), ("amber", "limited or refused"),
               ("red", "exploding, hot or failed"), ("blue", "metrics load test")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

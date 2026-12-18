"""Diagrams of system-design/full-systems/photo-feed (Python 3.12).

architecture: the phone app, the CDN edges, the stateless API servers and their services
              (upload, post, graph, feed, engagement, stories, Snowflake ids), the media and
              fan-out queues and workers, object storage, the sharded metadata database and
              the feed cache, with the numbered path of one photo from upload to a feed.
algorithms:   (1) push, pull and hybrid fan-out costs and the threshold hysteresis; (2) the
              ranking score and the session cursor against offset paging; (3) a hot post's
              like counter split into 16 rows, aggregation and versioned intents; (4) the
              upload pipeline states with retries, a crash and a dead letter.
scaling:      (1) the virtual-clock load test (evening peak plus a celebrity post) for four
              strategies; (2) the capacity plan chain; (3) adding a node to logical shards
              against hash mod N, and the celebrity's shard; (4) what changes at 10x and 100x.

Every number drawn is read from full-systems/photo-feed/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "full-systems/photo-feed"

LIGHT = (203, 208, 216)


def _g(name):
    return golden(PATTERN, f"{name}.json")


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
    return y


def _num(c, x, y, n):
    """A numbered step marker on an arrow."""
    c.circle(x, y, 15, PAL["blue"][0])
    c.text_c(x, y, str(n), 17, bold=True, color=(255, 255, 255))


def _bar(c, x, y, w, h, kind):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 1.5)


def _ms(v):
    if v >= 100:
        return f"{v:,.0f} ms"
    if v >= 10:
        return f"{v:.1f} ms"
    return f"{v:.2f} ms"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    up = _g("upload_pipeline")
    sim = {r["name"]: r for r in _g("load_simulation")["runs"]}
    chosen = sim["hybrid fan-out, sharded counters"]
    v = up["variants"]
    c = Canvas(1080, "Photo feed: the whole system, from one upload to every follower's feed",
               "full-systems/photo-feed/ (Python 3.12, standard library). Photo bytes bypass the API servers; "
               "privacy is checked on every feed read.")

    client = box(c, 30, 170, 270, 320, "Phone app", ["upload, post, feed,", "like, comment,", "stories"], "gray",
                 title_size=20, line_size=16)
    cdn = box(c, 30, 560, 270, 700, "CDN edges", ["key = path, signed URL", "checked at the edge,", "purge on delete"],
              "teal", title_size=20, line_size=15)

    zone(c, 320, 140, 1010, 720, "API servers on :18146 (stateless)", "blue")
    upl = box(c, 345, 185, 660, 295, "Upload service", ["pre-signed PUT, 15 min,", "max size in the signature"],
              "blue", title_size=19, line_size=15)
    post = box(c, 680, 185, 990, 295, "Post service", ["Idempotency-Key; state", "processing, ready, failed"],
               "blue", title_size=19, line_size=15)
    box(c, 345, 320, 660, 430, "Graph service", ["follows, requests, blocks;", "outbox relay across shards"],
        "blue", title_size=19, line_size=15)
    box(c, 680, 320, 990, 430, "Feed service", ["cache + pull, privacy check,", "rank, session cursor"], "green",
        title_size=19, line_size=15)
    box(c, 345, 455, 660, 565, "Engagement", ["versioned like intents,", "sharded counters, comments"], "blue",
        title_size=19, line_size=15)
    box(c, 680, 455, 990, 565, "Stories", ["24 h TTL heap, expiry", "checked on read"], "blue", title_size=19,
        line_size=15)
    box(c, 345, 590, 990, 690, "Snowflake ids (users, posts, comments, uploads)",
        ["41 bits ms since 2024-01-01 | 13 bits logical shard | 9 bits sequence"], "purple", title_size=18,
        line_size=15)

    zone(c, 1040, 140, 1430, 720, "Async workers", "amber")
    mq = box(c, 1065, 185, 1405, 280, "Media queue", ["lease 30 s, 4 tries, jitter, DLQ"], "amber",
             title_size=19, line_size=15)
    mw = box(c, 1065, 305, 1405, 430, "Media workers", ["decode, strip metadata, dedupe", "by content hash, 3 variants"],
             "amber", title_size=19, line_size=15)
    fq = box(c, 1065, 455, 1405, 550, "Fan-out queue", ["one job per pushed post"], "amber", title_size=19,
             line_size=15)
    fw = box(c, 1065, 575, 1405, 690, "Fan-out workers", ["followers in pages of 1,000,", "checkpoint, warm feeds only"],
             "amber", title_size=19, line_size=15)

    zone(c, 1460, 140, 1770, 720, "Storage", "purple")
    obj = box(c, 1480, 185, 1750, 320, "Object storage", ["uploads/, originals/,", "media/<hash>/<variant>"], "purple",
              title_size=19, line_size=15)
    box(c, 1480, 345, 1750, 530, "Metadata DB", ["256 logical shards on", "4 nodes; users, posts,", "follows, likes, comments",
                                                 "by author or user id"], "purple", title_size=19, line_size=15)
    fc = box(c, 1480, 555, 1750, 690, "Feed cache", ["500 ids per viewer, by", "viewer id; cold = rebuild"], "green",
             title_size=19, line_size=15)

    # 1: API calls; 2: PUT bytes to storage over the top lane
    c.arrow([(client.x1, 220), (upl.x0, 220)])
    _num(c, 295, 220, 1)
    c.arrow([(150, client.y0), (150, 120), (obj.cx, 120), (obj.cx, obj.y0)], dash=True)
    _num(c, 900, 120, 2)
    c.arrow([(post.x1, 240), (mq.x0, 240)])
    _num(c, 1027, 240, 3)
    c.arrow([(mq.cx, mq.y1), (mq.cx, mw.y0)])
    c.arrow([(mw.x1, 360), (obj.x0, 290)])
    _num(c, 1442, 325, 4)
    c.arrow([(mw.cx, mw.y1), (mw.cx, fq.y0)])
    c.arrow([(fq.cx, fq.y1), (fq.cx, fw.y0)])
    c.arrow([(fw.x1, 632), (fc.x0, 632)])
    _num(c, 1442, 632, 5)
    c.arrow([(835, 720), (835, 745), (fc.cx, 745), (fc.cx, fc.y1)])
    _num(c, 1200, 745, 6)
    c.arrow([(150, client.y1), (150, cdn.y0)])
    _num(c, 150, 440, 7)
    c.arrow([(150, cdn.y1), (150, 780), (1785, 780), (1785, 250), (obj.x1, 250)], dash=True)
    _num(c, 1000, 780, 8)

    y = 815
    c.text(40, y, "One photo, step by step", 20, bold=True)
    left = [
        "(1) POST /uploads returns a URL signed over method, path, expiry and size; POST /posts (with an "
        "Idempotency-Key) creates the post as processing and enqueues one media job. The author sees it at once.",
        "(2) The phone PUTs the bytes straight to object storage; a changed size, signature or late use is refused.",
        f"(3, 4) A media worker strips GPS and camera data, dedupes by content hash and writes thumb "
        f"{v['thumb']['width']}x{v['thumb']['height']}, feed {v['feed']['width']}x{v['feed']['height']} and full "
        f"{v['full']['width']}x{v['full']['height']}; the post is ready (simulated p99 "
        f"{_ms(chosen['time_to_ready_ms']['p99'])}).",
    ]
    right = [
        "(5) Normal authors are pushed into the warm feeds of their followers; authors above the threshold "
        "are not fanned out at all (pull).",
        "(6) GET /feed merges the cached ids, the viewer's own posts and the timelines of followed celebrities, "
        "drops what the viewer may not see now, ranks once and pages with a session cursor.",
        f"(7, 8) Images come from the CDN with signed URLs; an edge miss reads object storage (simulated hit "
        f"ratio {chosen['cdn_hit_ratio']:.1%}). Deleting the last post of a photo purges every edge.",
    ]
    _lines(c, 40, y + 34, left, size=16, step=23, color=INK, width=840)
    _lines(c, 920, y + 34, right, size=16, step=23, color=INK, width=840)
    legend(c, [("gray", "client"), ("blue", "API services"), ("green", "feed path"), ("amber", "queues, workers"),
               ("purple", "storage"), ("teal", "edge"), ("arrow", "call"), ("dash", "bytes")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _fanout_panel(c, x0, y0, x1, y1):
    f = _g("fanout_strategies")
    zone(c, x0, y0, x1, y1, "1. Fan-out on write, on read, or both (1,200-follower star, threshold 1,000)",
         "green", size=18)
    cols = [("writes per normal post", "writes_per_normal_post"), ("writes for the star's post", "writes_for_star_post"),
            ("timelines read per feed read", "timelines_pulled_per_read")]
    colw = (x1 - x0 - 150) / 3
    y = y0 + 50
    for i, (label, _) in enumerate(cols):
        c.text(x0 + 140 + i * colw, y, label, 15, bold=True, color=QUIET)
    kinds = {"push": "amber", "pull": "red", "hybrid": "green"}
    for r, name in enumerate(("push", "pull", "hybrid")):
        ry = y + 36 + r * 48
        c.text(x0 + 24, ry + 4, name, 18, bold=True)
        for i, (_, key) in enumerate(cols):
            top = max(f[s][key] for s in ("push", "pull", "hybrid")) or 1
            val = f[name][key]
            bx = x0 + 140 + i * colw
            w = (colw - 100) * val / top
            _bar(c, bx, ry, w, 28, kinds[name] if val else "gray")
            c.text(bx + max(w, 3) + 8, ry + 4, f"{val:,g}", 16, color=INK)
    y = y + 36 + 3 * 48 + 6
    y = _lines(c, x0 + 24, y, [
        f"All three give the same feeds ({'checked' if f['same_feeds'] else 'NOT the same'}). Push pays "
        f"{f['push']['writes_for_star_post']:,} writes for one celebrity post; pull pays "
        f"{f['pull']['timelines_pulled_per_read']} timeline reads on every feed read; hybrid pushes normal authors "
        f"and pulls only the star ({f['hybrid']['timelines_pulled_per_read']} reads per feed read).",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)
    # hysteresis number line
    y += 14
    lx0, lx1, top = x0 + 60, x1 - 60, 1300
    sx = lambda n: lx0 + (lx1 - lx0) * n / top  # noqa: E731
    c.line([(lx0, y + 40), (lx1, y + 40)], LIGHT, 3)
    c.rect(sx(800), y + 30, sx(1000), y + 50, 4, PAL["amber"][1], PAL["amber"][0], 1.5)
    for n in (0, 800, 1000, 1300):
        c.text_c(sx(n), y + 66, f"{n:,}", 14, color=QUIET)
    c.text(lx0, y, "Hysteresis: become pull above 1,000 followers, back to push only below 800", 15, bold=True,
           color=QUIET)
    for m in f["hysteresis"]["modes"]:
        kind = "red" if m["delivery"] == "pull" else "green"
        c.circle(sx(m["followers"]), y + 40, 9, PAL[kind][0])
        c.text_c(sx(m["followers"]), y + 92, f"{m['followers']:,}: {m['delivery']}", 15, color=PAL[kind][0],
                 bold=True)


def _ranking_panel(c, x0, y0, x1, y1):
    r = _g("ranking_pagination")
    w = r["weights"]
    zone(c, x0, y0, x1, y1, "2. Ranking once per session, then a stable cursor", "blue", size=18)
    y = _lines(c, x0 + 24, y0 + 48, [
        (f"score = {w['recency']} x 0.5^(age / {w['half_life_h']} h) + {w['affinity']} x affinity + "
         f"{w['engagement']} x engagement", INK, True),
        "affinity: the viewer's likes and comments on the author (10 = full); engagement: log of likes and "
        "comments. Integers, so the order is deterministic.",
    ], size=15, step=22, width=x1 - x0 - 50)
    top = max(t["score"] for t in r["top5"])
    for i, t in enumerate(r["top5"]):
        ry = y + 10 + i * 38
        c.text(x0 + 24, ry + 3, f"{t['caption']} by {t['author']}", 15, color=INK)
        bw = (x1 - x0 - 560) * t["score"] / top
        _bar(c, x0 + 230, ry, bw, 26, "blue" if t["affinity"] else "gray")
        c.text(x0 + 238 + bw, ry + 3, f"{t['score']}  ({t['age_min']} min old, affinity {t['affinity']})", 15,
               color=QUIET)
    y = y + 10 + 5 * 38 + 10
    s, o = r["session_cursor"], r["offset_pagination"]
    chip(c, x0 + 24, y, f"session cursor: {s['pages']} pages, {s['returned']} posts, {s['distinct']} distinct, "
                        f"{s['missing']} missing", "green", size=15)
    chip(c, x0 + 24, y + 46, f"offset paging: {o['returned']} posts returned, {o['duplicates']} shown twice",
         "red", size=15)
    _lines(c, x0 + 24, y + 96, [
        f"{s['new_posts_pill']} posts arrived while paging; they wait for the \"new posts\" pill, not page 2. "
        f"A session expires after 15 min: {r['cursor_after_16_min']}.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def _likes_panel(c, x0, y0, x1, y1):
    lk = _g("likes_at_scale")
    hot = lk["hot_post"]
    zone(c, x0, y0, x1, y1, f"3. A hot post's like counter: {hot['likes']:,} likes", "amber", size=18)
    y = _lines(c, x0 + 24, y0 + 48, [
        f"One row per post until more than {hot['hot_threshold_per_s']} likes arrive in a second (like "
        f"{hot['split_at']['like_number']}, {hot['split_at']['after_ms']} ms in): then {hot['rows_after_split']} "
        f"rows, each like goes to the row of hash(post, user). The sum never changes.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)
    vals = hot["row_values"]
    top = max(vals)
    bw = (x1 - x0 - 100) / len(vals)
    base = y + 150
    for i, v in enumerate(vals):
        h = 120 * v / top
        bx = x0 + 50 + i * bw
        _bar(c, bx + 4, base - h, bw - 8, h, "amber")
        c.text_c(bx + bw / 2, base - h - 14, str(v), 13, color=QUIET)
    c.line([(x0 + 40, base), (x1 - 40, base)], LIGHT, 2)
    b, a = lk["before_aggregation"], lk["after_aggregation"]
    ro = lk["reordered_like_unlike"]
    _lines(c, x0 + 24, base + 14, [
        f"Before the 5 s aggregation: rows sum to {b['exact']:,}, readers see {b['cached']}, the user who just liked "
        f"sees {b['fan0_sees']} (their own pending like). After: {a['cached']:,}, shown as \"{a['display']}\".",
        (f"Unlike (seq 2) arriving before like (seq 1): last arrival wins leaves the post "
         f"{'liked' if ro['last_arrival_wins']['liked'] else 'unliked'} (wrong); versioned intents leave it "
         f"{'liked' if ro['versioned']['liked'] else 'unliked'}, as the user meant.", PAL["red"][0], False),
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def _pipeline_panel(c, x0, y0, x1, y1):
    up = _g("upload_pipeline")
    zone(c, x0, y0, x1, y1, "4. Upload pipeline: states, retries, crash and dead letter", "purple", size=18)
    y = y0 + 56
    steps = [("URL issued", "gray"), ("bytes PUT", "blue"), ("processing", "amber"), ("ready", "green")]
    x = x0 + 24
    boxes = []
    for s, k in steps:
        b = chip(c, x, y, s, k, size=16, h=38, bold=True)
        boxes.append(b)
        x = b.x1 + 46
    for a, b in zip(boxes, boxes[1:]):
        c.arrow([(a.x1 + 4, a.cy), (b.x0 - 4, b.cy)])
    failed = chip(c, boxes[2].x0, y + 120, "failed + dead letter", "red", size=16, h=38, bold=True)
    c.arrow([(boxes[2].cx, boxes[2].y1 + 4), (boxes[2].cx, failed.y0 - 4)], label="corrupt: no retry",
            at=(boxes[2].cx, y + 79), label_size=14)
    retry = chip(c, failed.x1 + 60, y + 120, "timeout: retry after jitter", "amber", size=16, h=38)
    c.arrow([(retry.cx, retry.y0 - 4), (boxes[2].x1 - 12, boxes[2].y1 + 4)])
    crash = chip(c, x0 + 24, y + 120, "crash: lease expires", "gray", size=16, h=38)
    c.arrow([(crash.cx, crash.y0 - 4), (boxes[2].x0 + 12, boxes[2].y1 + 4)])
    t = up["transient_failures"]
    w = up["worker_crash"]
    v = up["variants"]
    _lines(c, x0 + 24, y + 186, [
        f"Timeouts retry with full-jitter backoff: still processing at {t[1]['after_ms']} ms, ready at "
        f"{t[2]['after_ms']:,} ms. A worker that dies after two variants never acks; the lease expires and "
        f"another worker redoes it: {w['variant_writes']} writes, {w['variant_objects']} objects (same keys).",
        f"Variants: thumb {v['thumb']['bytes']:,} B, feed {v['feed']['bytes']:,} B, full {v['full']['bytes']:,} B "
        f"from a {up['original']['stored_bytes'] / 1e6:.2f} MB original; metadata left: "
        f"{'none' if not up['metadata_in_variant'] else 'some'}. A repost of the same bytes writes "
        f"{up['dedupe']['variants_written_for_duplicate']} variants.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def algorithms() -> Canvas:
    c = Canvas(1120, "Photo feed: the four algorithms that make it work",
               "Every number is from the lesson's golden files (tests/regression/golden/), "
               "produced by the same code that serves the API.")
    _fanout_panel(c, 20, 125, 895, 610)
    _ranking_panel(c, 905, 125, 1780, 610)
    _likes_panel(c, 20, 625, 895, 1040)
    _pipeline_panel(c, 905, 625, 1780, 1040)
    legend(c, [("green", "right answer or chosen"), ("red", "wrong or costly"), ("amber", "measured cost"),
               ("blue", "ranked post"), ("gray", "no work")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _sim_panel(c, x0, y0, x1, y1):
    d = _g("load_simulation")
    wl = d["workload"]
    zone(c, x0, y0, x1, y1, f"1. Virtual-clock load test: {wl['users']:,} users, {wl['duration_s']} s evening peak, "
                            f"{wl['storm']}", "amber", size=17)
    heads = ["configuration", "feed read p99", "read errors", "like p99", "like errors", "writes per post",
             "timelines per read", "busiest DB node in the storm"]
    xs = [x0 + 24, x0 + 430, x0 + 600, x0 + 750, x0 + 900, x0 + 1050, x0 + 1210, x0 + 1380]
    y = y0 + 48
    for x, h in zip(xs, heads):
        c.text(x, y, h, 15, bold=True, color=QUIET)
    for i, r in enumerate(d["runs"]):
        ry = y + 34 + i * 40
        chosen = r["name"] == "hybrid fan-out, sharded counters"
        if chosen:
            c.rect(x0 + 12, ry - 6, x1 - 12, ry + 30, 8, PAL["green"][1], PAL["green"][0], 1.5)
        cells = [
            (r["name"], INK),
            (_ms(r["read_ms"]["p99"]), PAL["red"][0] if r["read_ms"]["p99"] > wl["deadline_ms"] else INK),
            (f"{r['read_error_rate']:.1%}", PAL["red"][0] if r["read_error_rate"] else INK),
            (_ms(r["like_ms"]["p99"]), PAL["red"][0] if r["like_ms"]["p99"] > wl["deadline_ms"] else INK),
            (f"{r['like_error_rate']:.1%}", PAL["red"][0] if r["like_error_rate"] else INK),
            (f"{r['write_amplification']:g}", INK),
            (f"{r['timelines_pulled_per_read']:g}", PAL["red"][0] if r["timelines_pulled_per_read"] > 10 else INK),
            (f"{r['db_utilisation_storm_max']:.0%}", PAL["red"][0] if r["db_utilisation_storm_max"] >= 1 else INK),
        ]
        for x, (s, col) in zip(xs, cells):
            c.text(x, ry, s, 16, bold=chosen and x == xs[0], color=col)
    ch = next(r for r in d["runs"] if r["name"] == "hybrid fan-out, sharded counters")
    _lines(c, x0 + 24, y + 34 + 4 * 40 + 6, [
        f"Errors = requests over the {wl['deadline_ms']:,.0f} ms deadline. Pull melts the post shards when the "
        f"storm triples reads; push spends {next(r for r in d['runs'] if r['strategy'] == 'push')['celebrity_post_writes']:,} "
        f"writes on the celebrity post; one counter row queues every like for seconds. The chosen design "
        f"(green) keeps like p99 at {_ms(ch['like_ms']['p99'])} with {ch['storm_post_counter_rows']} counter rows, "
        f"CDN hit ratio {ch['cdn_hit_ratio']:.1%}, posts ready in {_ms(ch['time_to_ready_ms']['p99'])} (p99).",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def _capacity_panel(c, x0, y0, x1, y1):
    rows = _g("capacity_plan")["rows"]
    zone(c, x0, y0, x1, y1, "2. Capacity plan (50 M daily users, assumed)", "blue", size=18)
    y = y0 + 48
    for r in rows:
        c.text(x0 + 24, y, r["step"], 15, bold=True)
        c.text(x0 + 190, y, r["value"], 15, color=INK)
        y += 26


def _partition_panel(c, x0, y0, x1, y1):
    p = _g("partitioning")
    zone(c, x0, y0, x1, y1, f"3. Partitioning: {p['logical_shards']} logical shards on {p['nodes_before']} nodes",
         "purple", size=18)
    y = y0 + 52
    c.text(x0 + 24, y, "Rows that move when a 5th node is added", 15, bold=True, color=QUIET)
    full = x1 - x0 - 330
    for i, (label, frac, kind) in enumerate([("logical shards", p["add_node"]["moved_rows_fraction"], "green"),
                                             ("hash mod N", p["hash_mod_n_moved_fraction_4_to_5"], "red")]):
        ry = y + 32 + i * 40
        c.text(x0 + 24, ry + 3, label, 15, color=INK)
        _bar(c, x0 + 170, ry, full * frac, 26, kind)
        c.text(x0 + 178 + full * frac, ry + 3, f"{frac:.1%}", 15, color=INK)
    y += 32 + 2 * 40 + 8
    a = p["add_node"]
    rp = p["rows_per_logical"]
    _lines(c, x0 + 24, y, [
        f"{a['moved_shards']} shards copied, then the map version bumps; busiest node over the mean: "
        f"{a['max_over_mean_before']:.3f} before, {a['max_over_mean_after']:.3f} after.",
        f"Rows per logical shard: median {rp['median']:,}, max {rp['max']:,} (the celebrity's shard). A shard "
        f"heavier than a node's share cannot be fixed by moving it: split the celebrity's follower list and "
        f"counters instead.",
        f"Ids: {p['ids']['bits']}; monotonic after a clock step back, "
        f"{p['ids']['burst_ids']} ids in one ms borrow the next ms.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 50)


def _growth_panel(c, x0, y0, x1, y1):
    cap = _g("capacity_plan")
    n, t, h = cap["numbers"], cap["at_10x"], cap["at_100x"]
    zone(c, x0, y0, x1, y1, "4. What changes at 10x and 100x (same assumptions, more users)", "red", size=18)
    rows = [
        ("feed reads at peak", "feed_reads_peak_per_s", "{:,.0f}/s"),
        ("photo storage", "storage_tb_per_day", "{:,.1f} TB/day"),
        ("feed cache", "feed_cache_tb", "{:,.1f} TB"),
        ("feed cache nodes", "feed_cache_nodes", "{:,}"),
        ("CDN egress at peak", "cdn_egress_tbps_peak", "{:,.2f} Tbit/s"),
        ("feed servers", "feed_servers", "{:,}"),
        ("media worker boxes", "processing_boxes", "{:,}"),
        ("metadata DB nodes", "db_nodes", "{:,}"),
    ]
    xs = [x0 + 24, x0 + 260, x0 + 470, x0 + 690]
    y = y0 + 48
    for x, s in zip(xs, ["", "today", "10x", "100x"]):
        c.text(x, y, s, 15, bold=True, color=QUIET)
    for i, (label, key, fmt) in enumerate(rows):
        ry = y + 30 + i * 28
        c.text(xs[0], ry, label, 15, bold=True)
        for x, src in zip(xs[1:], (n, t, h)):
            c.text(x, ry, fmt.format(src[key]), 15, color=INK)
    _lines(c, x0 + 920, y, [
        ("At 10x", INK, True),
        "The feed cache and the CDN become the largest bills: keep only warm viewers cached, tier originals to "
        "cold storage after 30 days, split celebrity follower lists and counters into buckets, and add fan-out "
        "workers by queue age, not CPU.",
        ("At 100x", INK, True),
        "More people than are online, so read it as 100x the traffic: regional cells (each with its own feed "
        "cache, queues and database shards), ranking as its own service with features precomputed, and "
        "storage per region with cross-region copies of originals only.",
    ], size=15, step=22, color=INK, width=x1 - x0 - 950)


def scaling() -> Canvas:
    c = Canvas(1260, "Photo feed at scale: load test, capacity and growth",
               "Simulated with a virtual clock (deterministic, machine-independent); the capacity numbers are "
               "arithmetic on stated assumptions.")
    _sim_panel(c, 20, 125, 1780, 435)
    _capacity_panel(c, 20, 450, 895, 845)
    _partition_panel(c, 905, 450, 1780, 845)
    _growth_panel(c, 20, 860, 1780, 1180)
    legend(c, [("green", "chosen design"), ("red", "over the deadline or overloaded"), ("amber", "simulation"),
               ("blue", "plan"), ("purple", "partitioning")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

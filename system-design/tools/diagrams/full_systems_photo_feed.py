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

Every measured number drawn is read from full-systems/photo-feed/tests/regression/golden/; settings
(lease, tries, page sizes, thresholds, id bits) are written out here.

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
    c.rect(x - 13.5, y - 13.5, x + 13.5, y + 13.5, 13.5, PAL["blue"][0])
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
    c = Canvas(1290, "Photo feed: the whole system, from one upload to every follower's feed",
               "full-systems/photo-feed/ (Python 3.12, standard library). Photo bytes bypass the API servers; "
               "privacy is checked on every feed read.")

    client = box(c, 30, 165, 215, 365, "Phone app", ["upload, post,", "feed, like,", "comment,", "stories"], "gray",
                 title_size=20, line_size=17)
    cdn = box(c, 30, 520, 215, 668, "CDN edges", ["key = path, URL", "signature checked", "at the edge,", "purge on delete"],
              "teal", title_size=20, line_size=16)

    zone(c, 290, 140, 1756, 398, "API servers on :18146 (stateless)", "blue")
    services = [("Upload service", ["pre-signed PUT,", "15 min, max size", "in the signature"], "blue"),
                ("Post service", ["Idempotency-Key;", "state processing,", "ready, failed"], "blue"),
                ("Engagement", ["versioned like intents,", "sharded counters,", "comments"], "blue"),
                ("Stories", ["24 h TTL heap,", "expiry checked", "on read"], "blue"),
                ("Graph service", ["follows, requests,", "blocks; outbox relay", "across shards"], "blue"),
                ("Feed service", ["cache + pull, privacy", "check, rank,", "session cursor"], "green")]
    upl, post, eng, sto, gra, feed = [
        box(c, 306 + i * 243, 255, 525 + i * 243, 380, t, ls, k, title_size=19, line_size=16)
        for i, (t, ls, k) in enumerate(services)]

    ids = box(c, 306, 455, 580, 598, "Snowflake ids", ["41 bits ms since 2024-01-01,", "13 bits logical shard, 9 bits",
                                                       "sequence; for users, posts,", "uploads, comments, stories"],
              "purple", title_size=19, line_size=16)
    db = box(c, 636, 455, 1640, 598, "Metadata DB: 256 logical shards on 4 nodes",
             ["users, posts, follows, likes, comments, stories", "sharded by author or user id; the shard number is in "
                                                               "every id"],
             "purple", title_size=19, line_size=16)

    zone(c, 412, 632, 1469, 818, "Async workers", "amber")
    mq = box(c, 430, 675, 645, 802, "Media queue", ["lease 30 s, 4 tries,", "jitter, DLQ"], "amber",
             title_size=19, line_size=16)
    mw = box(c, 697, 675, 922, 802, "Media workers", ["decode, strip metadata,", "dedupe by content", "hash, 3 variants"],
             "amber", title_size=19, line_size=16)
    fq = box(c, 974, 675, 1174, 802, "Fan-out queue", ["one job per", "pushed post"], "amber", title_size=19,
             line_size=16)
    fw = box(c, 1226, 675, 1451, 802, "Fan-out workers", ["followers in pages of", "1,000, checkpoint,", "warm feeds only"],
             "amber", title_size=19, line_size=16)
    fc = box(c, 1540, 675, 1756, 802, "Feed cache", ["500 ids per viewer,", "by viewer id;", "cold = rebuild"], "green",
             title_size=19, line_size=16)
    obj = box(c, 306, 880, 1756, 975, "Object storage",
              ["uploads/ (deleted after processing), originals/<hash>, media/<hash>/<variant> (never changes, so the edges "
               "may keep it)"], "purple", title_size=19, line_size=16)

    # one request bus for the six services
    bus = 192
    c.line([(client.x1, bus), (feed.cx, bus)])
    for b in (upl, post, eng, sto, gra, feed):
        c.arrow([(b.cx, bus), (b.cx, b.y0)])
    _num(c, upl.cx, 216, 1)
    _num(c, post.cx, 216, 1)
    _num(c, feed.cx, 216, 6)

    c.arrow([(upl.cx, upl.y1), (upl.cx, ids.y0)])
    c.arrow([(563, post.y1), (563, ids.y0)])
    c.text(490, 416, "new id", 17, color=QUIET)
    c.arrow([(608, post.y1), (608, mq.y0)])
    _num(c, 608, 616, 3)
    for b in (post, eng, sto, gra):
        x = b.cx + (40 if b is post else 0)
        c.arrow([(x, b.y1), (x, db.y0)])
    c.arrow([(1580, feed.y1), (1580, db.y0)])
    c.text(1566, 416, "pull timelines", 17, color=QUIET, anchor="r")
    c.arrow([(1696, feed.y1), (1696, fc.y0)])
    _num(c, 1696, 530, 6)

    c.arrow([(mw.cx + 60, mw.y0), (mw.cx + 60, db.y1)])
    c.text(mw.cx + 74, 608, "status, media row", 16, color=QUIET)
    c.arrow([(fw.cx, db.y1), (fw.cx, fw.y0)])
    c.text(fw.cx + 14, 608, "follower list", 16, color=QUIET)
    c.arrow([(mq.x1, mq.cy), (mw.x0, mq.cy)])
    c.arrow([(mw.x1, mw.cy), (fq.x0, mw.cy)])
    c.arrow([(fq.x1, fq.cy), (fw.x0, fq.cy)])
    c.arrow([(fw.x1, fw.cy), (fc.x0, fw.cy)])
    _num(c, 1502, fw.cy, 5)

    c.arrow([(client.x1, 330), (252, 330), (252, 905), (obj.x0, 905)], dash=True)
    _num(c, 252, 740, 2)
    c.arrow([(mw.cx, mw.y1), (mw.cx, obj.y0)], dash=True, both=True)
    _num(c, mw.cx, 842, 4)
    c.arrow([(cdn.cx, client.y1), (cdn.cx, cdn.y0)], dash=True)
    _num(c, cdn.cx, 440, 7)
    c.arrow([(cdn.cx, cdn.y1), (cdn.cx, 950), (obj.x0, 950)], dash=True)
    _num(c, cdn.cx, 800, 8)

    y = 1005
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
               ("purple", "storage, ids"), ("teal", "edge"), ("arrow", "call"), ("dash", "photo bytes")])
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
    c = Canvas(1154, "Photo feed: the four algorithms that make it work",
               "Every measured number is from the lesson's golden files (tests/regression/golden/), "
               "produced by the same code that serves the API.")
    _fanout_panel(c, 20, 125, 895, 610)
    _ranking_panel(c, 905, 125, 1780, 610)
    _likes_panel(c, 20, 625, 895, 1040)
    _pipeline_panel(c, 905, 625, 1780, 1040)
    legend(c, [("green", "right answer or chosen"), ("red", "wrong or costly"), ("amber", "measured cost, worker busy"),
               ("blue", "post of a friend, bytes arrive"), ("gray", "zero, not started or crashed"),
               ("purple", "upload"), ("arrow", "next state")])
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
        f"writes on the posts of the three celebrities; one counter row queues every like for seconds. The chosen design "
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
        f"{a['moved_shards']} shards move. Busiest of the five nodes over the mean: {a['max_over_mean_before']:.3f} "
        f"while the new node is empty, {a['max_over_mean_after']:.3f} after the move.",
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
        "5 billion daily users is nearly everybody online, so read it as 100x the traffic: regional cells (each with its own feed "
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

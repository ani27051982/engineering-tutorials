"""Diagrams for system-design/news-feed (Python): fan-out, ranking and cursor pagination.

Every number in the algorithms image is read from the folder's golden files
(``news-feed/tests/regression/golden/*.json``), so ``make golden`` followed by
a re-render keeps the picture in step with the code.

Author: Animesh Kumar Dubey
"""

from render_diagrams import EDGE, PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "news-feed"


def architecture() -> Canvas:
    c = Canvas(1040, "News feed: push for most authors, pull for celebrities",
               "news-feed/ (Python). A post is stored once; regular authors are fanned out to followers' caches, "
               "celebrities are merged in at read time.")
    cl = box(c, 30, 200, 210, 320, "Client", ["app / browser"], "gray")
    api = box(c, 280, 190, 590, 330, "HTTP API", ["http_api.py", "/posts /follows /feed"], "blue")
    sv = box(c, 670, 190, 990, 330, "NewsFeedService", ["service.py, one lock"], "blue")
    ps = box(c, 1090, 190, 1400, 330, "PostStore", ["model.py: every post once,", "one timeline per author"],
             "green")
    box(c, 1480, 190, 1770, 330, "Workload replay", ["workload.py: same events,", "push vs pull vs hybrid"], "gray")
    fg = box(c, 280, 420, 590, 560, "FollowGraph", ["model.py: followers", "and following"], "gray")
    hy = box(c, 670, 420, 990, 560, "HybridFeed", ["hybrid.py: followers", ">= threshold?"], "amber")
    fc = box(c, 1090, 420, 1400, 560, "Feed caches", ["fan-out on write: post ID", "into each follower's cache"],
             "teal")
    ct = box(c, 1480, 420, 1770, 560, "Celebrity posts", ["not pushed; pulled", "from their timeline"], "purple")

    zone(c, 30, 630, 1780, 950, "Read path (GET /feed)", "blue")
    pg = box(c, 60, 680, 370, 800, "Cursor page", ["pagination.py", "after (as_of, score, id)"], "blue")
    rk = box(c, 410, 680, 710, 800, "FeedRanker", ["recency +", "60 x affinity"], "amber")
    mg = box(c, 750, 680, 1050, 800, "merge_newest", ["strategy.py: k-way", "merge, drop dup IDs"], "gray")
    cr = box(c, 1090, 680, 1400, 800, "1 cache read", ["pushed posts"], "teal")
    pl = box(c, 1480, 680, 1770, 800, "Pull timelines", ["one per followed", "celebrity"], "purple")
    af = box(c, 410, 850, 710, 930, "AffinityStore", ["likes: reader -> author"], "amber")

    c.arrow([(cl.x1, 260), (api.x0, 260)])
    c.arrow([(api.x1, 260), (sv.x0, 260)])
    c.arrow([(sv.x1, 230), (ps.x0, 230)], "1. store", at=(1040, 205))
    c.arrow([(830, sv.y1), (830, hy.y0)], "2. on_publish", at=(830, 375))
    c.arrow([(fg.x1, 490), (hy.x0, 490)], "count", at=(630, 465))
    c.arrow([(hy.x1, 470), (fc.x0, 470)], "push", at=(1040, 445))
    c.arrow([(hy.x1, 530), (1040, 530), (1040, 600), (1625, 600), (1625, ct.y1)], "celebrity: skip fan-out",
            at=(1440, 600), dash=True, color=PAL["purple"][0])
    c.arrow([(af.cx, af.y0), (af.cx, rk.y1)], dash=True)
    c.arrow([(fc.cx, fc.y1), (fc.cx, cr.y0)])
    c.arrow([(1700, ct.y1), (1700, pl.y0)])
    c.arrow([(cr.x0, 740), (mg.x1, 740)])
    c.arrow([(pl.cx, pl.y1), (pl.cx, 835), (900, 835), (900, mg.y1)], "celebrity timelines", at=(1250, 835),
            color=PAL["purple"][0])
    c.arrow([(mg.x0, 740), (rk.x1, 740)])
    c.arrow([(rk.x0, 740), (pg.x1, 740)])
    c.arrow([(340, pg.y0), (340, 600), (120, 600), (120, cl.y1)], "items + next_cursor", at=(170, 600))
    legend(c, [("blue", "request path"), ("green", "source of truth"), ("teal", "fan-out on write (push)"),
               ("purple", "fan-out on read (pull)"), ("amber", "decision / ranking"), ("gray", "graph, merge"),
               ("dash", "skipped / side input")])
    return c


def _hbar(c, x, y, length, kind, h=26):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(length, 3), y + h, 4, fill, stroke, 2)


def algorithms() -> Canvas:
    costs = golden(PATTERN, "fanout_costs.json")
    sweep = golden(PATTERN, "hybrid_threshold_sweep.json")
    ranking = golden(PATTERN, "ranking_example.json")
    pages = golden(PATTERN, "pagination_script.json")
    w, g, s = costs["workload"], costs["graph"], costs["strategies"]

    c = Canvas(1150, "News feed: where the work goes, how posts are ranked, how pages stay stable",
               "Every number is read from news-feed/tests/regression/golden/ (seeded workload, injected clock).")

    # 1. Work per strategy -------------------------------------------------------------
    zone(c, 20, 140, 880, 610, "1. Same feeds, different work (fanout_costs.json)", "teal")
    celeb = list(g["celebrity_followers"].values())
    c.text(40, 176, f"{w['users']} users, {w['posts']} posts, {w['reads']:,} feed reads; "
                    f"{len(celeb)} celebrities with {min(celeb)}-{max(celeb)} followers,", 17, color=QUIET)
    c.text(40, 200, f"everyone else about {g['mean_regular_followers_x100'] / 100:.0f}. "
                    f"Hybrid pulls authors with >= {costs['hybrid_threshold']} followers.", 17, color=QUIET)
    names = [("push", "Push"), ("pull", "Pull"), ("hybrid", "Hybrid")]
    for block, (metric, title, kind) in enumerate([("feed_writes", "Cache writes at publish time", "teal"),
                                                  ("timeline_reads", "Timelines fetched at read time", "purple")]):
        y0 = 248 + block * 170
        c.text(40, y0, title, 18, bold=True)
        top = max(s[n][metric] for n, _ in names)
        for i, (n, label) in enumerate(names):
            y = y0 + 34 + i * 38
            c.text(40, y + 2, label, 17, color=QUIET)
            v = s[n][metric]
            L = 520 * v / top
            _hbar(c, 140, y, L, kind)
            c.text(150 + max(L, 3), y + 2, f"{v:,}", 16, color=QUIET)
    same = len({s[n]["feeds_digest"] for n, _ in names}) == 1
    c.text(40, 578, "All three showed identical feeds (same digest of every read)." if same
           else "WARNING: the strategies showed different feeds.", 17, bold=True,
           color=PAL["green"][0] if same else PAL["red"][0])

    # 2. Threshold sweep ---------------------------------------------------------------
    zone(c, 900, 140, 1780, 610, "2. Hybrid celebrity threshold (hybrid_threshold_sweep.json)", "amber")
    c.text(920, 176, "Authors with at least this many followers are pulled instead of pushed.", 17, color=QUIET)
    base_y, top_y = 500, 250
    c.line([(930, base_y), (1760, base_y)], EDGE, 2)
    maxw = max(r["feed_writes"] for r in sweep)
    maxt = max(r["timeline_reads"] for r in sweep)
    gw = 820 / len(sweep)
    for i, r in enumerate(sweep):
        gx = 940 + i * gw + (gw - 132) / 2
        for j, (metric, kind, top) in enumerate([("feed_writes", "teal", maxw), ("timeline_reads", "purple", maxt)]):
            x = gx + j * 70
            v = r[metric]
            y = base_y - (base_y - top_y) * v / top
            c.rect(x, min(y, base_y - 3), x + 58, base_y, 4, PAL[kind][1], PAL[kind][0], 2.5)
            c.text_c(x + 29, min(y, base_y - 3) - 14 - j * 0, f"{v:,}", 15, bold=True)
        note = {0: " (pull all)", len(sweep) - 1: " (push all)"}.get(i, "")
        c.text_c(gx + 64, base_y + 20, f">= {r['threshold']:,}", 16, bold=True)
        if note:
            c.text_c(gx + 64, base_y + 44, note.strip(), 15, color=QUIET)
    c.text(920, 572, "Teal: cache writes (scale to push). Purple: timelines read (scale to pull).", 16, color=QUIET)

    # 3. Ranking ---------------------------------------------------------------------------
    p = ranking["parameters"]
    zone(c, 20, 640, 880, 1070, "3. Ranking one reader's candidates (ranking_example.json)", "purple")
    c.text(40, 676, f"score = max(0, {p['horizon_minutes']} - age in minutes) + {p['affinity_weight']} x "
                    f"affinity (capped at {p['max_affinity']})", 17, color=QUIET)
    scale = 440 / max(r["score"] for r in ranking["ranked"])
    for i, r in enumerate(ranking["ranked"]):
        y = 716 + i * 52
        c.text(40, y + 2, f"{r['author']}", 17, bold=True)
        c.text(40, y + 26, f"{r['age_minutes']:,} min old, affinity {r['affinity']}", 15, color=QUIET)
        x = 300
        rec = r["recency"] * scale
        bonus = r["affinity"] * p["affinity_weight"] * scale
        if rec:
            _hbar(c, x, y + 6, rec, "blue")
        if bonus:
            _hbar(c, x + rec, y + 6, bonus, "purple")
        c.text(x + rec + bonus + 12, y + 8, f"{r['score']:,}", 16, bold=True)
    c.text(40, 1032, "Blue: recency. Purple: affinity bonus. Ties break by newer post ID.", 16, color=QUIET)

    # 4. Pagination ------------------------------------------------------------------------
    zone(c, 900, 640, 1780, 1070, "4. Paging by 3 while 2 posts arrive (pagination_script.json)", "blue")
    cur = pages["first_cursor"]
    c.text(920, 676, "new1 and new2 are posted right after page 1 is served.", 17, color=QUIET)
    dup = set(pages["offset_duplicates"])
    rows = [("Cursor", pages["cursor_pages"], 730), ("Offset", pages["offset_pages"], 860)]
    for label, page_list, y in rows:
        c.text(920, y - 30, label, 18, bold=True)
        x = 920
        for pi, page in enumerate(page_list):
            c.text(x, y - 2 + 46, f"page {pi + 1}", 15, color=QUIET)
            for t in page:
                kind = "red" if (label == "Offset" and t in dup and pi > 0) else "green"
                x = chip(c, x, y, t, kind, size=17, h=36).x1 + 8
            x += 30
    missing = ", ".join(pages["offset_not_shown"])
    c.text(920, 960, f"Offset repeats {', '.join(sorted(dup))} and never shows {missing}.", 17, bold=True,
           color=PAL["red"][0])
    for k, line in enumerate(wrap(f"Page 1's cursor holds as_of = t0, score {cur['score']:,}, post_id "
                                  f"{cur['post_id']}: later pages score recency at t0 and skip anything newer.",
                                  16, 840)):
        c.text(920, 996 + k * line_height(16), line, 16, color=QUIET)
    legend(c, [("teal", "cache writes (push)"), ("purple", "timeline reads (pull) / affinity"),
               ("blue", "recency"), ("green", "shown once"), ("red", "repeated or lost")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

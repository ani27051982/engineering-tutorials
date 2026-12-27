"""Diagrams for system-design/news-feed (Python): fan-out, ranking and cursor pagination.

Every number in the algorithms image is read from the folder's golden files
(``news-feed/tests/regression/golden/*.json``), so ``make golden`` followed by
a re-render keeps the picture in step with the code.

Author: Animesh Kumar Dubey
"""

from render_diagrams import EDGE, PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "news-feed"


def architecture() -> Canvas:
    c = Canvas(1160, "News feed: push for most authors, pull for celebrities",
               "news-feed/ (Python). A post is stored once; regular authors are fanned out to followers' caches, "
               "celebrities are merged in at read time.")
    purple = PAL["purple"][0]
    cl = box(c, 30, 180, 210, 320, "Client", ["app / browser"], "gray")
    api = box(c, 280, 180, 590, 320, "HTTP API", ["http_api.py", "/posts /follows /feed"], "blue")
    sv = box(c, 670, 180, 990, 320, "NewsFeedService", ["service.py, one lock"], "blue")
    ps = box(c, 1090, 180, 1770, 320, "PostStore", ["model.py: every post once, one timeline per author"], "green")
    fg = box(c, 280, 430, 590, 532, "FollowGraph", ["model.py: followers", "and following"], "gray")
    wl = box(c, 280, 552, 590, 654, "Workload replay", ["workload.py: same events,", "push vs pull vs hybrid"], "gray")
    hy = box(c, 670, 430, 990, 654, "HybridFeed", ["hybrid.py: followers", ">= threshold?", "no: push the post ID",
                                                   "yes: pull at read time"], "amber")
    fc = box(c, 1090, 470, 1400, 614, "Feed caches", ["fan-out on write: post ID", "into each follower's cache"],
             "teal")
    ct = box(c, 1480, 470, 1770, 614, "Celebrity posts", ["not pushed; pulled", "from their timeline"], "purple")

    zone(c, 30, 712, 1780, 1034, "Read path (GET /feed)", "blue")
    pg = box(c, 60, 762, 370, 882, "Cursor page", ["pagination.py", "after (as_of, score, id)"], "blue")
    rk = box(c, 430, 762, 690, 882, "FeedRanker", ["recency +", "60 x affinity"], "amber")
    mg = box(c, 750, 762, 1030, 882, "merge_newest", ["strategy.py: k-way", "merge, drop dup IDs"], "gray")
    cr = box(c, 1090, 762, 1400, 882, "1 cache read", ["pushed posts"], "teal")
    pl = box(c, 1480, 762, 1770, 882, "Pull timelines", ["one per followed", "celebrity"], "purple")
    af = box(c, 410, 934, 710, 1014, "AffinityStore", ["likes: reader -> author"], "amber")

    c.arrow([(cl.x1, 250), (api.x0, 250)])
    c.arrow([(api.x1, 250), (sv.x0, 250)])
    c.arrow([(sv.x1, 250), (ps.x0, 250)])
    c.text_c(1040, 228, "1. store", 18, color=QUIET)
    c.arrow([(870, sv.y1), (870, hy.y0)], "2. on_publish", at=(870, 370))
    c.arrow([(710, sv.y1), (710, 370), (fg.cx, 370), (fg.cx, fg.y0)], "follow, unfollow", at=(572, 370))
    c.arrow([(fg.x1, 481), (hy.x0, 481)], dash=True)
    c.text_c(630, 459, "count", 18, color=QUIET)
    c.arrow([(wl.x1, 603), (hy.x0, 603)])
    c.text_c(630, 581, "replay", 18, color=QUIET)
    c.arrow([(hy.x1, 542), (fc.x0, 542)])
    c.text_c(1040, 520, "push", 18, color=QUIET)
    c.arrow([(hy.x1, 460), (1040, 460), (1040, 395), (1550, 395), (1550, ct.y0)], "celebrity: skip fan-out",
            at=(1290, 395), dash=True, color=purple)
    c.arrow([(1690, ps.y1), (1690, ct.y0)], "timelines", at=(1690, 370), color=purple)
    c.arrow([(hy.cx, hy.y1), (hy.cx, mg.y0)])
    c.text(hy.cx + 12, 674, "read()", 18, color=QUIET)
    c.arrow([(fc.cx, fc.y1), (fc.cx, cr.y0)])
    c.arrow([(ct.cx, ct.y1), (ct.cx, pl.y0)], color=purple)
    c.arrow([(af.cx, af.y0), (af.cx, rk.y1)], dash=True)
    c.arrow([(cr.x0, 822), (mg.x1, 822)])
    c.arrow([(pl.cx, pl.y1), (pl.cx, 960), (mg.cx, 960), (mg.cx, mg.y1)], "celebrity timelines", at=(1258, 960),
            color=purple)
    c.arrow([(mg.x0, 822), (rk.x1, 822)])
    c.arrow([(rk.x0, 822), (pg.x1, 822)])
    c.arrow([(335, pg.y0), (335, 684), (cl.cx, 684), (cl.cx, cl.y1)], "items + next_cursor", at=(cl.cx, 502))
    legend(c, [("blue", "request path"), ("green", "source of truth"), ("teal", "fan-out on write (push)"),
               ("purple", "fan-out on read (pull)"), ("amber", "decision / ranking"), ("gray", "client, graph, merge, replay"),
               ("arrow", "call or data"), ("dash", "side input"), ("arrow-purple", "pulled posts"),
               ("dash-purple", "not pushed")])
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

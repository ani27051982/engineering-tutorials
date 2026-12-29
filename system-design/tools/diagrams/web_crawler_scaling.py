"""Third diagram of system-design/web-crawler (Go): running it at scale.

Adds ``docs/scaling.png`` (and ``.svg``) to the web-crawler lesson, next to
the architecture and algorithms images drawn by ``web-crawler.py``. Every
number is read from web-crawler/tests/regression/golden/*.json: the
virtual-clock load test (1, 4 and 16 nodes, and URL-hash partitioning), the
distributed frontier through a join, a crash and a cut-off node, the Bloom
filter's false positives against its memory, and recrawl scheduling.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from render_diagrams import PAL, QUIET, Canvas, golden, legend, line_height, wrap, zone

PATTERN = "web-crawler"

CONFIG_KIND = ["gray", "blue", "green", "red"]  # 1 node, 4 nodes, 16 nodes, 16 nodes by URL
AXIS = (156, 163, 175)


def _para(c: Canvas, x, y, s, size=17, width=830, step=24):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=QUIET)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=16):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _sim_panel(c: Canvas) -> None:
    data = golden(PATTERN, "load_test_simulation.json")
    rows, wl = data["results"], data["workload"]
    zone(c, 20, 140, 890, 700, "1. Load test: more nodes, same politeness (load_test_simulation.json)", "blue")
    _para(c, 40, 176, f"{wl['pages']:,} pages on {wl['hosts']:,} hosts (busiest {wl['busiest_host_pages']:,}, "
                      f"median {wl['median_host_pages']}), crawl delay {wl['min_delay_ms'] // 1000} s or more, "
                      f"{wl['duration_s'] // 60} min on a virtual clock, {wl['slots_per_node']} fetch slots per node; "
                      f"a node joins at {wl['join_at_s']} s and one crashes at {wl['crash_at_s']} s.", 17, 830)
    c.text(40, 256, "average pages/s (peak)", 18, bold=True)
    c.text(470, 256, "requests sooner than the crawl delay", 18, bold=True)
    top = max(r["pages_per_s"] for r in rows)
    worst = max(r["politeness_violations"] for r in rows) or 1
    for i, r in enumerate(rows):
        yy = 284 + i * 88
        reach = (f"20,000 new pages in {r['seconds_to_20k_new_pages']:.0f} s"
                 if r["seconds_to_20k_new_pages"] else "never reaches 20,000 new pages")
        if i == 0:
            reach += (f"; {r['busy_slots']:g} of {wl['slots_per_node']} slots busy "
                      f"with {wl['back_queues_per_node']} back queues")
        c.text(40, yy, f"{r['name']}: {reach}", 17, bold=True)
        kind = CONFIG_KIND[i]
        _bar(c, 40, yy + 28, 260 * r["pages_per_s"] / top, 28, kind,
             f"{r['pages_per_s']:.0f} ({r['peak_pages_per_s']:.0f})")
        bad = r["politeness_violations"] > 0
        _bar(c, 470, yy + 28, 150 * r["politeness_violations"] / worst, 28, "red" if bad else "green",
             f"{r['politeness_violations']:,}, busiest host {r['host_max_qps']:g}/s", 15)
        c.text(40, yy + 62, f"committed twice {r['duplicate_fetches']}, lost URLs {r['lost_urls']}, "
                            f"p99 {r['p99_ms'] / 1000:.1f} s, conditional GET saved {r['saved_pct']:.0f}% of bytes",
               15, color=QUIET)
    _para(c, 40, 644, "One node is limited by its back queues (hosts at once), not its slots; past 4 nodes the big "
                      "hosts are the limit. Hashing URLs is faster only because it breaks the crawl delay.", 16, 830)


def _timeline_panel(c: Canvas) -> None:
    data = golden(PATTERN, "load_test_simulation.json")
    rows, wl = data["results"], data["workload"]
    zone(c, 910, 140, 1780, 700, "2. Pages per second over the run (10 s buckets)", "green")
    _para(c, 930, 176, "Small hosts finish in the first minute; then the crawl is the long tail of big hosts at "
                       "one request per delay. Revisits come due in a wave at the first recrawl interval.", 17, 830)
    x0, x1, y0, y1 = 1000, 1750, 270, 600  # plot area: y0 is the top
    top = 800
    dur = wl["duration_s"]
    sx = lambda s: x0 + (x1 - x0) * s / dur  # noqa: E731
    sy = lambda q: y1 - (y1 - y0) * q / top  # noqa: E731
    c.line([(x0, y1), (x1, y1)], AXIS, 2)
    c.line([(x0, y0), (x0, y1)], AXIS, 2)
    for q in (0, 200, 400, 600, 800):
        c.text(x0 - 10, sy(q) - line_height(15) / 2, f"{q}", 15, color=QUIET, anchor="r")
    for s in range(0, dur + 1, 100):
        c.line([(sx(s), y1), (sx(s), y1 + 6)], AXIS, 2)
        c.text_c(sx(s), y1 + 20, f"{s} s", 15, color=QUIET)
    for at, label in ((wl["join_at_s"], "join"), (wl["recrawl_initial_s"], "revisits due"),
                      (wl["crash_at_s"], "crash")):
        c.line([(sx(at), y0), (sx(at), y1)], AXIS, 1.5, dash=True)
        c.text(sx(at) + 6, y0 - 26, label, 15, bold=True, color=QUIET)
    for i, r in enumerate(rows):
        pts = [(sx(10 * k + 5), sy(q)) for k, q in enumerate(r["pages_per_s_by_10s"])]
        c.line(pts, PAL[CONFIG_KIND[i]][0], 2.5)
    four, sixteen = rows[1], rows[2]
    _para(c, 930, 640, f"Through the crash: {four['requeued']} and {sixteen['requeued']} in-flight URLs re-queued "
                       f"(4 and 16 nodes), {four['hosts_recovered']} and {sixteen['hosts_recovered']} hosts rebuilt "
                       "from their durable records, nothing lost or committed twice.", 16, 830)


def _frontier_panel(c: Canvas) -> None:
    d = golden(PATTERN, "distributed_frontier.json")
    ring, jc = d["ring"], d["join_and_crash"]["result"]
    zone(c, 20, 720, 890, 1290, "3. Distributed frontier (distributed_frontier.json)", "purple")
    _para(c, 40, 756, f"Hosts are assigned by rendezvous hashing: of {ring['hosts']:,} hosts, a fifth node joining "
                      f"moves {ring['moved_on_join']:,} (all to it) and a node dying moves {ring['moved_on_death']:,} "
                      "(only its own).", 17, 830)
    c.text(40, 830, "Crawl of 24 hosts through a join and a crash", 18, bold=True)
    st = jc["stats"]
    lines = [
        (f"{jc['pages']} pages, {jc['requests']} requests: committed twice {jc['committed_twice']}, "
         f"never committed {jc['never_committed']}, lost {jc['lost']}", "green"),
        (f"hosts handed to the new node {st['hosts_moved']}, rebuilt after the crash {st['hosts_recovered']}, "
         f"in-flight URLs re-queued {st['requeued']}", "purple"),
        (f"closest two requests to one host {jc['min_gap_ms']:,} ms (crawl delay 1,000 ms)", "green"),
    ]
    for i, (s, kind) in enumerate(lines):
        c.text(40, 864 + i * 28, s, 16, color=PAL[kind][0])
    c.text(40, 966, "A node cut off mid-fetch, its hosts moved", 18, bold=True)
    for i, z in enumerate(d["cut_off_node"]):
        if z["fencing"]:
            s, kind = (f"fencing on: {z['fenced']} late results rejected, committed twice "
                       f"{z['committed_twice']}"), "green"
        else:
            s, kind = f"fencing off: the late results committed, {z['committed_twice']} pages twice", "red"
        c.text(40, 1000 + i * 28, s, 16, color=PAL[kind][0])
    c.text(40, 1074, "One big host, 4 nodes, crawl delay 2 s", 18, bold=True)
    for i, p in enumerate(d["partitioning"]):
        bad = p["min_gap_ms"] < p["crawl_delay_ms"]
        s = (f"by {p['partition']}: closest requests {p['min_gap_ms']:,} ms, "
             f"{p['busiest_host_requests_in_10s']} requests in its busiest 10 s, "
             f"links sent to another node {p['stats']['links_remote']}")
        c.text(40, 1108 + i * 28, s, 16, color=PAL["red" if bad else "green"][0])
    _para(c, 40, 1180, "Per-host state (queue, seen URLs, next allowed time) lives on one node, so politeness needs "
                       "no coordination. A node declared dead gets no more leases, and every result carries its "
                       "owner and incarnation, so a late one is rejected.", 16, 830)


def _seen_recrawl_panel(c: Canvas) -> None:
    b = golden(PATTERN, "bloom_filter.json")
    r = golden(PATTERN, "recrawl.json")
    zone(c, 910, 720, 1780, 1290, "4. Seen test memory, and when to come back", "amber")
    _para(c, 930, 756, f"Bloom filter over {b['urls']:,} URLs: false positives measured on {b['queries']:,} new "
                       "URLs (the formula in brackets). Each one costs an exact-store read, or a lost URL without "
                       "the store.", 17, 830)
    rows = b["rows"]
    top = max(x["measured_fp_pct"] for x in rows)
    for i, x in enumerate(rows):
        yy = 838 + i * 32
        c.text(930, yy + 2, f"{x['bits_per_url']} bits ({x['bytes'] // 1000} KB)", 16)
        _bar(c, 1110, yy, 300 * x["measured_fp_pct"] / top, 24, "amber",
             f"{x['measured_fp_pct']:.2f}% ({x['expected_fp_pct']:.2f}%), k {x['k']}", 15)
    c.text(930, 1040, f"Recrawl {r['days']} days, {r['budget_per_day']:,} fetches a day for 1,000 pages, all used", 18,
           bold=True)
    pols = r["policies"]
    best = max(p["fresh_pct"] for p in pols)
    for i, p in enumerate(pols):
        yy = 1074 + i * 36
        c.text(930, yy + 2, p["name"], 16)
        kind = "green" if p["fresh_pct"] == best else "gray"
        _bar(c, 1300, yy, 3 * (p["fresh_pct"] - 60), 26, kind,
             f"{p['fresh_pct']:.1f}% fresh, {p['saved_pct']:.0f}% bytes saved", 15)
    steady = {s["name"]: s["fresh_pct"] for s in r["steady_state"]}
    _para(c, 930, 1188, "Bars start at 60% fresh. With the same number of fetches the square root wins. In the long "
                        f"run, with known rates: strictly proportional {steady['strictly proportional to change rate']}%, "
                        f"uniform {steady['uniform']}%, square root {steady['square root of change rate']}%, "
                        f"optimum {steady['optimum']}%. Conditional GET turns unchanged pages into 300-byte 304 "
                        "answers.", 16, 830)


def scaling() -> Canvas:
    c = Canvas(1380, "Web crawler at scale: a host-partitioned frontier, politeness and freshness",
               "Numbers read from web-crawler/tests/regression/golden/: the virtual-clock load test, the "
               "distributed frontier, the Bloom filter and recrawl.")
    _sim_panel(c)
    _timeline_panel(c)
    _frontier_panel(c)
    _seen_recrawl_panel(c)
    legend(c, [("gray", "1 node"), ("blue", "4 nodes"), ("green", "16 nodes / safe"),
               ("red", "16 nodes, URL hash / broken"), ("purple", "rebalance"), ("amber", "seen test, recrawl")])
    return c


DIAGRAMS = {"scaling": scaling}

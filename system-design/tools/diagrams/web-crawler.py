"""Diagrams for system-design/web-crawler (Go).

architecture: the coordinator, its filters and the frontier, the worker pool
and the web, and where robots.txt and duplicate detection sit.

algorithms: the per-host politeness schedule, URL normalisation examples and
two SimHash fingerprints. Every number is read from the folder's golden files
(frontier_politeness.json, normalize.json, simhash.json, crawl_site.json).

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, WHITE, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "web-crawler"


def architecture() -> Canvas:
    c = Canvas(960, "Web crawler: frontier, filters and a worker pool",
               "web-crawler/ (Go). One coordinator owns every data structure; workers only fetch and parse. "
               "Time comes from an injected Clock.")
    seeds = box(c, 30, 200, 230, 310, "Seeds", ["Config.Seeds"], "gray")
    zone(c, 280, 150, 1250, 860, "Coordinator  (crawler.go, Crawl)", "purple")
    norm = box(c, 320, 200, 640, 310, "Normalize", ["normalize.go: lower-case host,", "drop #fragment, sort query"],
               "blue")
    filt = box(c, 700, 200, 1210, 330, "Filters, cheapest first",
               ["scope -> depth <= MaxDepth -> seen set", "-> robots.txt Allow / Disallow"], "amber")
    seen = box(c, 320, 380, 640, 490, "Seen set", ["dedup.go: each URL once"], "blue")
    robots = box(c, 700, 380, 1210, 500, "robots.txt cache, per host",
                 ["robots.go: fetched once per host,", "5xx -> disallow all, Crawl-delay"], "red")
    front = box(c, 320, 560, 1210, 700, "URL frontier  (frontier.go)",
                ["one FIFO queue per host + next-allowed time on the Clock",
                 "Pop: an idle host past its delay; delay counts from when the fetch ends"], "green")
    box(c, 320, 745, 720, 840, "Limits", ["MaxPages, MaxDepth (crawler traps)"], "gray")
    dup = box(c, 760, 745, 1210, 840, "Content de-duplication",
              ["exact: content hash; near: SimHash <= 3 bits"], "purple")

    zone(c, 1310, 150, 1770, 640, "Worker pool  (Workers goroutines)", "teal")
    work = [box(c, 1350, 200 + i * 130, 1730, 300 + i * 130, f"Worker {i + 1}",
                ["Fetcher.Fetch -> ParseHTML"], "teal") for i in range(3)]
    web = box(c, 1310, 700, 1770, 840, "The web", ["a.test (Crawl-delay 2 s)", "b.test, c.test ..."], "gray")

    c.arrow([(seeds.x1, 255), (norm.x0, 255)])
    c.arrow([(norm.x1, 255), (filt.x0, 255)])
    c.arrow([(800, filt.y1), (800, 355), (480, 355), (480, seen.y0)], "new URL?", at=(640, 355))
    c.arrow([(1100, filt.y1), (1100, robots.y0)], "allowed?", at=(1100, 355))
    c.arrow([(480, seen.y1), (480, front.y0)], "push", at=(480, 527))
    c.arrow([(front.x1, 610), (1290, 610), (1290, 250), (work[0].x0, 250)])
    c.text(1350, 572, "a batch: at most one URL per ready", 17, color=QUIET)
    c.text(1350, 596, "host, results handled in order", 17, color=QUIET)
    c.arrow([(1290, 380), (work[1].x0, 380)])
    c.arrow([(1290, 510), (work[2].x0, 510)])
    c.arrow([(1690, work[2].y1), (1690, web.y0)], "GET", at=(1690, 672), both=True)
    c.arrow([(1712, work[0].y0), (1712, 126), (955, 126), (955, filt.y0)], "normalised links, at depth + 1",
            at=(1250, 126), dash=True)
    c.arrow([(work[2].x0, 530), (1270, 530), (1270, 792), (dup.x1, 792)], "page text", at=(1270, 722),
            dash=True)
    c.arrow([(robots.x0, 450), (660, 450), (660, 290), (filt.x0, 290)], dash=True)
    legend(c, [("blue", "URL handling"), ("amber", "filters"), ("green", "frontier"), ("red", "robots.txt"),
               ("teal", "workers"), ("purple", "duplicates"), ("arrow", "URL flow"), ("dash", "results")])
    return c


def algorithms() -> Canvas:
    c = Canvas(1060, "Web crawler: politeness, normalisation and near duplicates",
               "Read from tests/regression/golden: frontier_politeness.json, normalize.json, simhash.json and "
               "crawl_site.json.")

    # 1. Politeness timeline -----------------------------------------------------
    fp = golden(PATTERN, "frontier_politeness.json")
    zone(c, 20, 140, 1780, 470, "1. Frontier: one request at a time per host, crawl delay between them", "green")
    hosts = fp["hosts"]
    end = fp["elapsed_ms"]
    x0, x1 = 330, 1700
    X = lambda ms: x0 + (x1 - x0) * ms / end  # noqa: E731
    kinds = ["blue", "amber", "purple"]
    for i, h in enumerate(hosts):
        y = 212 + i * 58
        c.text(50, y - 12, h["host"], 19, bold=True)
        c.text(160, y - 10, f"delay {h['delay_ms'] / 1000:g} s", 17, color=QUIET)
        c.line([(x0, y), (x1, y)], (209, 213, 219), 2)
        stroke, fill = PAL[kinds[i]]
        for s in fp["schedule"]:
            if s["host"] == h["host"]:
                cx = X(s["at_ms"])
                c.circle(cx, y, 13, fill, stroke, 2.5)
                c.text_c(cx, y, s["url"].rsplit("/", 1)[1].lstrip("p"), 14, bold=True, check=False)
    for ms in range(0, end + 1, 1000):
        c.line([(X(ms), 425), (X(ms), 433)], QUIET, 2)
        c.text_c(X(ms), 446, f"{ms / 1000:g} s", 16, color=QUIET)
    c.text(50, 380, "fetch number on the circle; time on the injected clock", 17, color=QUIET)
    c.text(50, 404, f"{len(fp['schedule'])} fetches in {end / 1000:g} s, hosts in parallel", 17, color=QUIET)

    # 2. Normalisation ------------------------------------------------------------
    norm = golden(PATTERN, "normalize.json")
    zone(c, 20, 500, 1000, 960, "2. Normalisation: one spelling per page", "blue")
    wanted = ["HTTP://Site.TEST:80/blog/", "http://site.test/about#team", "http://site.test/a/./b/../c/",
              "http://site.test/search?q=go&page=2&lang=en", "http://site.test/?utm_source=mail&utm_medium=email&id=7"]
    rows = [n for n in norm if n["input"] in wanted and "base" not in n]
    y = 550
    for r in rows:
        c.text(50, y, r["input"], 16, mono=True)
        c.text(50, y + 26, "-> " + r["output"], 16, mono=True, color=PAL["green"][0])
        y += 66
    site = golden(PATTERN, "crawl_site.json")["stats"]
    c.text(50, y + 2, f"crawl_site.json: {site['seen_again']} links pointed at an already-seen URL;", 17,
           color=QUIET)
    c.text(50, y + 26, f"{site['distinct_urls_seen']} distinct URLs, {site['fetched']} pages fetched.", 17,
           color=QUIET)

    # 3. SimHash -------------------------------------------------------------------
    sh = golden(PATTERN, "simhash.json")
    zone(c, 1020, 500, 1780, 960, "3. SimHash near-duplicate check", "purple")
    docs = {d["name"]: d for d in sh["documents"]}
    pair = next(p for p in sh["pairs"] if p["a"] == "/blog/post-1" and p["b"] == "/blog/post-1-print")
    far = next(p for p in sh["pairs"] if p["a"] == "/blog/post-1" and p["b"] == "/blog/post-2")
    a_bits = format(int(docs[pair["a"]]["simhash"], 16), "064b")
    b_bits = format(int(docs[pair["b"]]["simhash"], 16), "064b")
    cell = 11
    gx = 1050
    for row, (name, bits) in enumerate([(pair["a"], a_bits), (pair["b"], b_bits)]):
        y = 560 + row * 92
        c.text(gx, y, f"{name}  ({docs[name]['words']} words)", 17, bold=True)
        for i, bit in enumerate(bits):
            differs = a_bits[i] != b_bits[i]
            kind = "red" if differs else ("purple" if bit == "1" else "gray")
            stroke, fill = PAL[kind]
            cx = gx + i * cell
            c.rect(cx, y + 32, cx + cell - 2, y + 62, 2, stroke if bit == "1" else fill, stroke, 1)
    c.text(gx, 750, f"Hamming distance {pair['distance']} <= {sh['threshold_bits']} bits: near duplicate", 18,
           bold=True, color=PAL["red"][0])
    y = 786
    for line in wrap(f"The printer-friendly page adds a few words, so its content hash differs but its "
                     f"SimHash moves only {pair['distance']} of 64 bits. A different post ({far['b']}) is "
                     f"{far['distance']} bits away. An exact copy has distance 0 and the same content hash.",
                     17, 700):
        c.text(gx, y, line, 17, color=QUIET)
        y += 25
    c.text(gx, y + 8, "Index: 4 bands of 16 bits; a match within 3 bits shares a band.", 17, color=QUIET)
    c.text(gx, y + 48, f"content hash {docs[pair['a']]['content_hash']}  vs  {docs[pair['b']]['content_hash']}", 16,
           mono=True)
    legend(c, [("blue", "host a / URL in"), ("amber", "host b"), ("purple", "host c / 1 bit"),
               ("green", "normalised URL"), ("red", "differing bit"), ("gray", "0 bit")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

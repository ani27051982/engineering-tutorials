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
    c = Canvas(1052, "Web crawler: frontier, filters and a worker pool",
               "web-crawler/ (Go). One coordinator owns every data structure; workers only fetch and parse. "
               "Time comes from an injected Clock.")
    red, teal = PAL["red"][0], PAL["teal"][0]
    seeds = box(c, 30, 185, 210, 295, "Seeds", ["Config.Seeds"], "gray")
    zone(c, 270, 150, 1230, 932, "Coordinator  (crawler.go, Crawl)", "blue")
    norm = box(c, 345, 200, 660, 310, "Normalize", ["normalize.go: lower-case host,", "drop #fragment, sort query"],
               "blue")
    filt = box(c, 740, 200, 1200, 310, "Filters, cheapest first",
               ["scope -> depth <= MaxDepth -> seen set", "-> robots.txt Allow / Disallow"], "amber")
    seen = box(c, 345, 390, 660, 500, "Seen set", ["normalize.go: each URL once"], "blue")
    robots = box(c, 740, 390, 1200, 500, "robots.txt cache, per host",
                 ["robots.go: fetched once per host,", "5xx -> disallow all, Crawl-delay"], "red")
    front = box(c, 345, 580, 1200, 700, "URL frontier  (frontier.go)",
                ["one FIFO queue per host + next-allowed time on the Clock",
                 "Pop: an idle host past its delay; delay counts from when the fetch ends"], "green")
    lim = box(c, 345, 765, 660, 872, "Limits", ["MaxPages; MaxDepth in the", "filters (crawler traps)"], "gray")
    dup = box(c, 740, 765, 1200, 872, "Content de-duplication",
              ["exact: content hash; near: SimHash <= 3 bits"], "purple")

    web = box(c, 1340, 150, 1770, 290, "The web", ["a.test (Crawl-delay 2 s)", "b.test, c.test ..."], "gray")
    zone(c, 1340, 370, 1770, 872, "Worker pool  (Workers goroutines)", "teal")
    work = [box(c, 1380, 420 + i * 115, 1730, 510 + i * 115, f"Worker {i + 1}",
                ["Fetcher.Fetch -> ParseHTML"], "teal") for i in range(3)]
    c.text(1380, 758, "a batch: at most one URL per", 17, color=QUIET)
    c.text(1380, 782, "ready host, results handled in order", 17, color=QUIET)

    c.arrow([(seeds.x1, 240), (norm.x0, 240)])
    c.arrow([(norm.x1, 255), (filt.x0, 255)])
    c.arrow([(900, filt.y1), (900, 350), (502, 350), (502, seen.y0)], "in scope, depth ok", at=(700, 350))
    c.arrow([(seen.x1, 445), (robots.x0, 445)])
    c.text_c(700, 427, "new", 17, color=QUIET)
    c.arrow([(810, robots.y1), (810, front.y0)])
    c.text(822, 528, "allowed: push", 17, color=QUIET)
    c.arrow([(1070, robots.y1), (1070, front.y0)], color=red)
    c.text(1082, 528, "Crawl-delay", 17, color=red)
    c.arrow([(robots.x1, 445), (1260, 445), (1260, 220), (web.x0, 220)], color=red, both=True)
    c.text(1272, 325, "GET /robots.txt", 17, color=red)

    for b in work:
        c.arrow([(front.x1, 640), (1300, 640), (1300, b.cy), (b.x0, b.cy)])
    c.arrow([(1555, 370), (1555, web.y1)], color=teal, both=True)
    c.text(1567, 320, "GET pages", 17, color=teal)
    c.arrow([(1340, 818), (dup.x1, 818)], color=teal)
    c.text_c(1285, 796, "pages", 17, color=teal)
    c.arrow([(970, dup.y1), (970, 902), (305, 902), (305, 280), (norm.x0, 280)], "links at depth + 1, redirect targets",
            at=(640, 902))
    c.arrow([(lim.cx, lim.y0), (lim.cx, front.y1)], dash=True)
    c.text(lim.cx + 12, 722, "MaxPages", 17, color=QUIET)
    legend(c, [("blue", "coordinator, URL handling"), ("amber", "filters"), ("green", "frontier"), ("red", "robots.txt"),
               ("teal", "workers"), ("purple", "duplicates"), ("gray", "outside, config"), ("arrow", "URL flow"),
               ("arrow-red", "robots.txt rules"), ("arrow-teal", "fetched pages"), ("dash", "limits")])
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

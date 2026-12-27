"""Diagrams of system-design/caching-layers/cdn-edge-cache (Node.js): architecture, algorithms, scaling.

Every number drawn is read from
caching-layers/cdn-edge-cache/tests/regression/golden/*.json, so the images
show what the lesson code produced: tier hit ratios and origin load, the
freshness timeline of one article (fresh, stale-while-revalidate,
stale-if-error), request collapsing in a flash crowd, cache key
normalisation, purge propagation and its stale reads, consistent hashing
inside a PoP, hot keys, the virtual-clock load test and the capacity plan.

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "caching-layers/cdn-edge-cache"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=15, color=QUIET, step=21):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _results():
    return {r["config"]: r for r in _g("load_test")["results"]}


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    res = _results()
    best, none, shield = res["shield + collapsing"], res["no shield"], res["shield"]
    purge = res["edit top 20 at 15 s, purge by tag"]["purge"]
    ttl = {p["path"]: p for p in _g("http_semantics")["policies"]}
    c = Canvas(1290, "CDN edge cache: edge PoPs, regional shields, one origin",
               "caching-layers/cdn-edge-cache/ (Node.js 22, standard library). Numbers: the 30 s simulation "
               "(load_test.json), 3 regions, 12 PoPs, 4 cache servers per PoP.")

    regions = [("North America", "45%", "8 to 14", "iad ord dfw sjc", "shield-na", 12),
               ("Europe", "35%", "9 to 12", "fra ams lhr cdg", "shield-eu", 85),
               ("Asia Pacific", "20%", "12 to 18", "nrt sin syd hkg", "shield-ap", 160)]
    top, bottom = 185, 730
    zone(c, 20, top, 280, bottom, "Clients", "gray")
    zone(c, 330, top, 980, bottom, "Edge tier: 12 PoPs, 4 cache servers each", "blue")
    zone(c, 1050, top, 1390, bottom, "Regional shields", "teal")
    zone(c, 1460, top, 1780, bottom, "Origin", "amber")
    origin = box(c, 1480, 235, 1760, 710, "Origin (news site)",
                 ["48 workers, queue 400", "", "Cache-Control per path:",
                  f"article {ttl['/articles/7']['edgeTtlSec']} s, manifest {ttl['/live/manifest.m3u8']['edgeTtlSec']} s,",
                  f"image {ttl['/images/7.jpg']['edgeTtlSec'] // 86400} day, /api/me never", "", "ETag per version",
                  "Surrogate-Key tags", "", "/private/ needs", "the X-CDN-Auth header"], "amber",
                 title_size=20, line_size=17)
    for i, (name, share, client_ms, ids, sh, rtt) in enumerate(regions):
        y0 = 235 + i * 165
        cl = box(c, 40, y0, 260, y0 + 145, name, [f"{share} of requests", f"{client_ms} ms to a PoP"], "gray",
                 title_size=20, line_size=17)
        pop = box(c, 350, y0, 960, y0 + 145, f"PoPs {ids}",
                  ["load balancer: consistent-hash ring, 160 vnodes per server,",
                   "a dead server leaves the ring, hot-key spreading is optional;",
                   "each server: byte LRU 256 MB, collapsing, stale rules"], "blue", title_size=20, line_size=17)
        s = box(c, 1070, y0, 1370, y0 + 145, sh, ["4 GB cache, collapsing", f"{rtt} ms to the origin"], "teal",
                title_size=20, line_size=17)
        c.arrow([(cl.x1, cl.cy), (pop.x0, cl.cy)])
        c.arrow([(pop.x1, pop.cy), (s.x0, s.cy)])
        c.text_c(1015, pop.cy - 17, "miss", 17, color=QUIET)
        c.arrow([(s.x1, s.cy), (origin.x0, s.cy)])
        c.text_c(1425, s.cy - 17, "miss", 17, color=QUIET)
    c.arrow([(655, top), (655, 146), (1620, 146), (1620, top)], "shield unreachable: straight to the origin",
            at=(1138, 146), dash=True)

    detail, red, green = PAL["purple"][0], PAL["red"][0], PAL["green"][0]
    y0, y1 = 810, 1020
    box(c, 20, y0, 280, y1, "Each request", ["Zipf articles, images,", "app bundle, live manifest;",
                                            "85% ask for gzip,", "10% carry utm_ noise"], "purple",
        title_size=19, line_size=17)
    box(c, 330, y0, 610, y1, "Per request at the edge", ["1 edge function: geo", "redirect, A/B, signed URL",
                                                         "2 normalise the cache key", "3 look up the Vary variant",
                                                         "4 hit, stale, or one fill"], "purple",
        title_size=19, line_size=17)
    box(c, 646, y0, 932, y1, "Cache-Control honoured", ["s-maxage over max-age,", "private, no-store pass,",
                                                        "stale-while-revalidate,", "stale-if-error,",
                                                        "must-revalidate,", "ETag and 304"], "purple",
        title_size=19, line_size=17)
    bus = box(c, 1070, y0, 1340, y1, "Purge bus", ["control plane", "POST /_cdn/purge", "by URL or Surrogate-Key,", "lost messages sent again;",
                                                   f"all 12 PoPs in {(purge['completedAtMs'] - purge['issuedAtMs']) / 1000:g} s"],
              "red", title_size=19, line_size=17)
    box(c, 1520, y0, 1780, 1170, "Results, 30 s run",
        ["origin requests:", f"{none['originReqPerSec']:g}/s without shields", f"{shield['originReqPerSec']:g}/s with shields",
         f"{best['originReqPerSec']:g}/s with collapsing", f"edge hit {best['edgeHitPct']}%",
         f"shield hit {best['shieldHitPct']}%", f"bytes saved {best['bytesSavedPct']}%",
         f"p50 {best['p50Ms']:g} ms", f"p99 {best['p99Ms']:g} ms"], "purple", title_size=19, line_size=17)
    for x in (150, 470, 789, 1650):
        c.arrow([(x, y0), (x, bottom)], dash=True, color=detail)
    c.arrow([(1205, y0), (1205, bottom)], color=red)
    c.text(1217, 760, "1 shields", 17, color=red)
    c.arrow([(bus.x0, 915), (957, 915), (957, bottom)], color=red)
    c.text(969, 760, "2 then edges", 17, color=red)

    obs = box(c, 20, 1080, 1500, 1170, "Observability",
              ["GET /metrics: hit, miss and stale counters per tier, origin requests.  "
               "Logs: one JSON line per request at the edge and the shield, with the request id."],
              "green", title_size=19, line_size=17)
    for x in (628, 1365, 1480):
        c.arrow([(x, bottom), (x, obs.y0)], dash=True, color=green)
    legend(c, [("blue", "edge PoP"), ("teal", "shield"), ("amber", "origin"), ("gray", "clients"),
               ("red", "purge"), ("green", "metrics and logs"), ("purple", "detail or results"),
               ("arrow", "request (misses go deeper)"), ("dash", "fallback request"),
               ("arrow-red", "purge message, in order"), ("dash-green", "metrics and logs"),
               ("dash-purple", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
CACHE_KIND = {"hit": "green", "stale": "amber", "miss": "blue", "revalidated": "teal", "error": "red",
              "collapsed": "green", "pass": "gray"}


def _life_panel(c: Canvas) -> None:
    h = _g("http_semantics")
    pol = next(p for p in h["policies"] if p["path"] == "/articles/7")
    zone(c, 20, 130, 890, 640, "1. One article through time (http_semantics.json)", "green")
    c.text(40, 172, pol["cacheControl"], 14, mono=True, color=QUIET)
    x0, scale, y = 40, 26, 205
    ttl, swr = pol["edgeTtlSec"], pol["swrSec"]
    for a, b, kind, label in [(0, ttl, "green", f"fresh {ttl} s (s-maxage)"),
                              (ttl, ttl + swr, "amber", f"+{swr} s s-w-r"),
                              (ttl + swr, 32, "red", f"stale-if-error to {ttl + pol['sieSec']} s")]:
        stroke, fill = PAL[kind]
        c.rect(x0 + a * scale, y, x0 + b * scale, y + 30, 5, fill, stroke, 2)
        c.text(x0 + a * scale + 8, y + 5, label, 14)
    for t in range(0, 31, 5):
        c.text(x0 + t * scale, y + 36, f"{t} s", 13, color=QUIET, anchor="m" if t else "l")
    y += 72
    for r in h["life"]:
        chip(c, 40, y, f"{r['atSec']} s", "gray", size=13, h=26, pad=7)
        chip(c, 110, y, r["cache"], CACHE_KIND[r["cache"]], size=13, h=26, pad=7)
        note = r["note"]
        if len(wrap(note, 13, 640)) > 1:
            note = wrap(note, 13, 625)[0] + " ..."
        c.text(225, y + 4, note, 13, color=QUIET)
        y += 33
    _para(c, 40, y + 4, "Version 1 was still served at 20 s after the edit: TTL caching is a bounded stale read.",
          830, 14, step=20)


def _crowd_panel(c: Canvas) -> None:
    t = _g("tiers")
    ec = _g("edge_compute")
    zone(c, 910, 130, 1780, 640, "2. Flash crowd: 600 requests for one new story (tiers.json)", "blue")
    top = max(r["originRequests"] for r in t["burst"])
    y = 175
    for r in t["burst"]:
        kind = "red" if r["originRequests"] > 100 else "green"
        c.text(930, y + 4, r["config"], 14, bold=True)
        _bar(c, 1250, y, 300 * r["originRequests"] / top, 24, kind,
             f"{r['originRequests']} at origin, p99 {r['p99Ms']:g} ms", 13)
        y += 36
    y += 8
    c.text(930, y, "Age stacks across tiers: X-Cache, X-Served-By, Age", 15, bold=True)
    y += 30
    for a in t["ages"]:
        chip(c, 930, y, f"{a['atSec']} s {a['pop']}", "gray", size=13, h=26, pad=7)
        c.text(1040, y + 4, f"{a['xCache']} by {a['servedBy']}, Age {a['age']}", 13, color=QUIET)
        y += 32
    y += 8
    ab, sig = ec["ab"], ec["signedUrls"]
    c.text(930, y, "Edge functions (edge_compute.json)", 15, bold=True)
    y += 28
    poisoned = next(p for p in ec["poison"] if p["poisoned"])
    for line in [f"A/B: {ab['users']} users, {ab['variantBPct']}% in B, {ab['stickyUsers']} sticky, "
                 f"{ab['originRequests']} origin requests for {ab['users'] * ab['visitsEach']} visits",
                 f"signed URLs: {sum(1 for x in sig['cases'] if x['status'] == 200)} valid links share one copy, "
                 f"{sum(1 for x in sig['cases'] if x['status'] == 403)} bad ones get 403 before the cache",
                 f"forwarding every header: one request with X-Forwarded-Host poisons the copy ({poisoned['victimCache']})"]:
        y = _para(c, 930, y, line, 830, 13, step=19)


def _keys_panel(c: Canvas) -> None:
    k = _g("cache_keys")
    zone(c, 20, 670, 890, 1045, "3. Cache keys and the byte LRU (cache_keys.json)", "purple")
    ex = k["examples"]
    y = 712
    for e in (ex[2], ex[4], ex[10]):
        c.text(40, y, e["target"], 13, mono=True)
        c.text(40, y + 20, "-> " + e["key"], 13, mono=True, color=PAL["purple"][0])
        y += 48
    y += 4
    c.text(40, y, f"{k['requests']} requests, same 60 pages:", 15, bold=True)
    y += 30
    for r in k["hitRatio"]:
        kind = "green" if r["hitPct"] > 90 else "red"
        c.text(40, y + 4, r["key"], 14)
        _bar(c, 220, y, 4 * r["hitPct"], 24, kind, f"{r['hitPct']}% hit, {r['distinctKeys']} keys", 13)
        y += 34
    lru = k["lru"]
    y += 6
    _para(c, 40, y, f"LRU bounded by bytes ({lru['maxBytes'] // 1000} KB): {lru['afterThumbs']['objects']} thumbnails fit; "
                    f"one hero image evicts {lru['afterHero']['evictions']} of them; an object over "
                    f"{lru['maxObjectBytes'] // 1000} KB is refused ({lru['afterVideo']['refused']}) instead of "
                    "flushing the cache. A count limit of "
                    f"{lru['entryCountLimit']['entries']} entries could hold "
                    f"{lru['entryCountLimit']['bytesIfAllAreHeroImages'] // 1_000_000} MB.", 830, 14, step=20)


def _purge_panel(c: Canvas) -> None:
    inv = _g("invalidation")
    zone(c, 910, 670, 1780, 1045, "4. Purge propagation and stale reads (invalidation.json)", "amber")
    y = 712
    for r in inv["strategies"]:
        kind = "green" if r["staleReads"] < 150 else ("amber" if r["staleReads"] < 300 else "red")
        c.text(930, y + 4, r["strategy"], 13, bold=True)
        _bar(c, 1290, y, 0.5 * r["staleReads"], 21, kind, f"{r['staleReads']} of {r['reads']} stale", 13)
        y += 27
    y += 6
    c.text(930, y, "When each PoP got the purge (shields first, ms after the edit):", 14, bold=True)
    y += 30
    x0, scale = 940, 0.42
    c.line([(x0, y + 14), (x0 + 1800 * scale, y + 14)], PAL["gray"][0], 2)
    for t in (0, 500, 1000, 1500):
        c.text(x0 + t * scale, y + 86, f"{t}", 12, color=QUIET, anchor="m")
    rows = {"na": 0, "eu": 1, "ap": 2}
    for r in inv["timeline"]:
        x = x0 + r["purgedAtMs"] * scale
        yy = y + 22 + rows[r["region"]] * 20
        c.circle(x, y + 14, 5, PAL["amber"][0])
        if r["purgedAtMs"] > 1000:  # the one slow PoP per region gets a label
            c.text(x - 4, yy, r["pop"], 12, color=QUIET)
    first = min(r["purgedAtMs"] for r in inv["timeline"])
    last = max(inv["timeline"], key=lambda r: r["purgedAtMs"])
    c.text(x0 + first * scale, y + 30, f"first {first} ms", 12, color=QUIET)
    y += 112
    d = {x["mode"]: x for x in inv["deploys"]}
    sp = {x["mode"]: x for x in inv["softPurge"]}
    _para(c, 930, y, f"Slowest PoP {last['pop']} at {last['purgedAtMs']} ms. Deploys: versioned assets broke "
                     f"{d['versioned']['broken']} pages, in place + purge broke {d['in place + purge']['broken']}. "
                     f"Unchanged article: a soft purge refetched {sp['soft']['originBytes']} bytes (304s), "
                     f"a hard one {sp['hard']['originBytes']:,}.", 830, 14, step=20)


def algorithms() -> Canvas:
    c = Canvas(1125, "How the edge decides: freshness, collapsing, keys, purges",
               "Each panel is a worked example from the lesson's golden files.")
    _life_panel(c)
    _crowd_panel(c)
    _keys_panel(c)
    _purge_panel(c)
    legend(c, [("green", "hit, fresh, good"), ("amber", "stale, bounded"), ("blue", "miss"),
               ("teal", "revalidated (304)"), ("red", "error or waste"), ("gray", "time, baseline")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _hashing_panel(c: Canvas) -> None:
    h = _g("scaling")["hashing"]
    zone(c, 20, 130, 590, 520, "1. Hash ring inside a PoP (scaling.json)", "blue")
    c.text(40, 172, f"{h['keys']:,} keys on 4 servers, 160 vnodes each:", 15, bold=True)
    y = 205
    top = max(h["perServer"].values())
    for name in sorted(h["perServer"]):
        n = h["perServer"][name]
        c.text(40, y + 3, name, 14)
        _bar(c, 110, y, 300 * n / top, 22, "blue", f"{n:,} keys", 13)
        y += 30
    y += 10
    c.text(40, y, "A fifth server is added: keys that move", 15, bold=True)
    y += 30
    a = h["addServer"]
    _bar(c, 40, y, 4 * a["ringMovedPct"], 22, "green", f"hash ring {a['ringMovedPct']}% (ideal {a['idealPct']}%)", 13)
    _bar(c, 40, y + 30, 4 * a["moduloMovedPct"], 22, "red", f"hash mod N {a['moduloMovedPct']}%", 13)
    y += 72
    _para(c, 40, y, f"A server crashes: {h['serverCrash']['movedPct']}% of keys move, and only its own keys. "
                    "Every other server keeps its warm cache.", 530, 14, step=20)


def _routing_panel(c: Canvas) -> None:
    sc = _g("scaling")
    zone(c, 610, 130, 1190, 520, "2. Routing, hot keys, a crash", "green")
    y = 172
    c.text(630, y, "How the PoP picks a server (same 20,000 requests):", 15, bold=True)
    y += 32
    rows = sc["routing"] + sc["hot"]
    for r in rows:
        name = r.get("routing") or r.get("config")
        c.text(630, y, name, 14, bold=True)
        y += 24
        _bar(c, 630, y, 3 * r["hitPct"], 20, "green" if r["hitPct"] > 70 else "red", f"{r['hitPct']}% hit", 13)
        c.text(990, y + 2, f"busiest {r['busiestServerPct']}%", 13, color=QUIET)
        y += 32
    cr = sc["crash"]
    rnd, hsh = sc["routing"]
    _para(c, 630, y + 4, f"Random routing keeps {rnd['copiesPerObject']:g} copies of each object, so the hit ratio "
                         f"falls from {hsh['hitPct']}% to {rnd['hitPct']}%. Crash at request 10,000: "
                         f"{cr['failovers']} failover, {cr['hitPctAfterCrash']}% hit after it.", 540, 14, step=20)


def _outage_panel(c: Canvas) -> None:
    res = _results()
    sie, nosie = res["origin down 10-22 s, stale-if-error"], res["origin down 10-22 s, no stale-if-error"]
    zone(c, 1210, 130, 1780, 520, "3. Origin down from 10 s to 22 s", "red")
    y = 175
    c.text(1230, y, "Errors seen by clients (whole 30 s run):", 15, bold=True)
    y += 30
    _bar(c, 1230, y, 15 * nosie["errorPct"], 24, "red", f"{nosie['errorPct']}% without stale-if-error", 13)
    _bar(c, 1230, y + 34, 15 * sie["errorPct"], 24, "amber", f"{sie['errorPct']}% with stale-if-error", 13)
    y += 84
    c.text(1230, y, "Origin requests for the breaking story:", 15, bold=True)
    y += 30
    _bar(c, 1230, y, 2 * nosie["breakingStoryOriginRequests"], 24, "red",
         f"{nosie['breakingStoryOriginRequests']} without", 13)
    _bar(c, 1230, y + 34, 2 * sie["breakingStoryOriginRequests"], 24, "green",
         f"{sie['breakingStoryOriginRequests']} with (plus 1 s error backoff)", 13)
    y += 84
    _para(c, 1230, y, f"{sie['staleIfError']:,} answers were stale copies served because the origin failed. "
                      "Errors that remain are objects no tier had a usable copy of: the long tail, and the "
                      "live manifest, which does not allow stale-if-error.", 530, 14, step=20)


def _load_panel(c: Canvas) -> None:
    lt = _g("load_test")
    w = lt["workload"]
    zone(c, 20, 550, 1190, 1020, "4. Load test on a virtual clock (load_test.json)", "purple")
    c.text(40, 590, f"{lt['results'][0]['requests']:,} requests in {w['durationSec']} s, Zipf, 3 regions, 12 PoPs; "
                    "same seed, same numbers on every machine", 14, color=QUIET)
    heads = [(40, "config"), (430, "edge hit %"), (530, "shield hit %"), (640, "origin req/s"),
             (750, "p99 ms"), (840, "errors %"), (930, "bytes saved %"), (1060, "stale after edit")]
    y = 628
    for x, h in heads:
        c.text(x, y, h, 13, bold=True)
    for r in lt["results"]:
        y += 48
        kind = "red" if r["errorPct"] > 12 or r["config"] == "no shield" else (
            "amber" if r["errorPct"] > 0 or (r["staleAfterEdit"] or 0) > 1000 else "green")
        chip(c, 40, y - 5, r["config"], kind, size=13, h=28, pad=7)
        vals = [f"{r['edgeHitPct']:g}", "-" if r["shieldHitPct"] is None else f"{r['shieldHitPct']:g}",
                f"{r['originReqPerSec']:g}", f"{r['p99Ms']:g}", f"{r['errorPct']:g}", f"{r['bytesSavedPct']:g}",
                "-" if r["staleAfterEdit"] is None else f"{r['staleAfterEdit']:,}"]
        for (x, _), v in zip(heads[1:], vals):
            c.text(x, y, v, 14)


def _capacity_panel(c: Canvas) -> None:
    cap = _g("capacity")
    a = cap["assumptions"]
    zone(c, 1210, 550, 1780, 1020, "5. Capacity (capacity.json)", "teal")
    y = _para(c, 1230, 590, f"{a['dailyUsers'] // 1_000_000}M daily users x {a['requestsPerUserPerDay']} requests, "
                            f"peak x{a['peakFactor']}, {a['avgResponseBytes'] // 1000} KB average; "
                            f"warm hit {round(a['warm']['edgeHit'] * 100)}% edge, "
                            f"{round(a['warm']['shieldHit'] * 100)}% shield.", 530, 14, step=20)
    y += 10
    for row in cap["at"]:
        c.text(1230, y, f"{row['multiplier']}x: {row['peakReqPerSec']:,} req/s, {row['peakEgressGbps']:,g} Gbit/s",
               15, bold=True)
        c.text(1230, y + 26, f"{row['pops']} PoPs x {row['serversPerPop']} = {row['edgeServers']:,} edge servers",
               14, color=QUIET)
        c.text(1230, y + 48, f"origin {row['originReqPerSec']['warm']:,} req/s warm, "
                             f"{row['originReqPerSec']['cold']:,} cold", 14, color=QUIET)
        y += 90


def scaling() -> Canvas:
    c = Canvas(1100, "Running the CDN at scale",
               "Consistent hashing inside each PoP, hot keys, stale-if-error during an outage, the virtual-clock "
               "load test and the capacity plan.")
    _hashing_panel(c)
    _routing_panel(c)
    _outage_panel(c)
    _load_panel(c)
    _capacity_panel(c)
    legend(c, [("green", "good outcome"), ("amber", "degraded, bounded"), ("red", "errors or baseline cost"),
               ("blue", "server share"), ("purple", "simulation"), ("teal", "capacity")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

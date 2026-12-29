"""Diagrams of system-design/patterns/api-gateway (Go): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
patterns/api-gateway/tests/regression/golden/*.json, so the images show what
the lesson code produced (route lookups, hot reload, key rotation, token
bucket, retries, the circuit breaker, caching, aggregation and the
virtual-clock load tests).

Author: Animesh Kumar Dubey
"""

from render_diagrams import PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone

PATTERN = "patterns/api-gateway"


def _g(name):
    return golden(PATTERN, name + ".json")


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 5, fill, stroke, 2)
    c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _status_kind(status):
    if status < 300:
        return "green"
    if status in (429, 503):
        return "amber"
    return "red"


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1165, "API gateway: one edge in front of many services",
               "patterns/api-gateway/ (Go, standard library). Stateless instances behind an L4 load balancer; "
               "every request runs the same middleware chain.")
    zone(c, 250, 130, 1345, 1024, "Gateway instance (gateway.go), one of N, no shared state on the request path", "blue")
    zone(c, 268, 412, 1327, 1006, "Middleware chain, in this order", "gray")
    zone(c, 1395, 412, 1780, 1006, "Behind the gateway", "gray")
    cl = box(c, 20, 230, 210, 350, "Clients", ["web, mobile,", "partners"], "gray")
    lb = box(c, 20, 454, 210, 594, "L4 balancer", ["TCP only, no TLS", "or HTTP parsing;", "N gateways"],
             "gray", title_size=20, line_size=16)
    w, gap, x0 = 216, 53, 286
    xs = [x0 + i * (w + gap) for i in range(4)]

    def row(y0, y1, items, cols):
        return [box(c, x, y0, x + w, y1, t, ls, k, title_size=19, line_size=16) for x, (t, ls, k) in zip(cols, items)]

    metrics, router, keys, admin = row(204, 326, [
        ("GET /metrics", ["per route: count,", "code, latency,", "overhead"], "gray"),
        ("Router", ["route table snapshot,", "swapped atomically", "(hot reload, no lock)"], "blue"),
        ("KeyRing", ["active key signs,", "old keys verify", "until the grace ends"], "purple"),
        ("Admin API", ["PUT /admin/routes", "POST /admin/keys/", "rotate"], "gray")], xs)
    b1 = row(462, 586, [
        ("1. Request id", ["X-Request-Id: keep", "a safe one or", "make one"], "blue"),
        ("2. Route match", ["refuse unsafe paths;", "host, then longest", "prefix (routes.go)"], "blue"),
        ("3. Auth", ["HMAC token", "checked locally", "(auth.go)"], "purple"),
        ("4. Rate limit", ["token bucket", "per client", "(ratelimit.go)"], "amber")], xs)
    # Row 2 runs right to left so the chain reads as one snake.
    b2 = row(650, 774, [
        ("5. Body limit", ["413 above the", "route's max bytes"], "blue"),
        ("6. Cache", ["GET only, TTL from", "the route and", "Cache-Control"], "green"),
        ("7. Timeout, retry", ["route budget, per", "try timeout, only", "idempotent calls"], "red"),
        ("8. Breaker", ["and a bulkhead,", "per upstream", "(breaker.go)"], "red")], xs[::-1])
    fw = box(c, xs[0], 868, xs[3] + w, 978, "Forward (upstream.go, aggregate.go)",
             ["httputil.ReverseProxy over a pooled http.Transport (keep-alive connections),",
              "or the aggregator: fan out to users + orders with one deadline, return partial results"],
             "teal", title_size=20, line_size=17)
    ss = box(c, 1460, 462, 1760, 586, "Rate-limit store", ["instances swap counts", "every 100 ms (synced mode)"],
             "amber", title_size=19, line_size=16)
    ups = [box(c, 1460, y0, 1760, y0 + 88, name, note, "teal", title_size=19, line_size=16)
           for y0, name, note in [(640, "users", ["GET/PUT /users/{id}, /v2/users"]),
                                  (748, "orders", ["GET/POST /orders", "(Idempotency-Key)"]),
                                  (856, "catalog", ["GET /items/{id}, public"])]]
    c.text(1413, 956, "Fake services in-process;", 16, color=QUIET)
    c.text(1413, 978, "tests bind port 0.", 16, color=QUIET)

    c.arrow([(cl.cx, cl.y1), (cl.cx, lb.y0)])
    c.text(cl.cx + 12, 390, "HTTP", 18, color=QUIET)
    c.arrow([(lb.x1, 524), (b1[0].x0, 524)])
    for a, b in zip(b1, b1[1:]):
        c.arrow([(a.x1, 524), (b.x0, 524)])
    c.arrow([(b1[3].cx, b1[3].y1), (b2[0].cx, b2[0].y0)])
    for a, b in zip(b2, b2[1:]):
        c.arrow([(a.x0, 712), (b.x1, 712)])
    c.arrow([(b2[3].cx, b2[3].y1), (b2[3].cx, fw.y0)])
    for u in ups:
        c.arrow([(fw.x1, 923), (1430, 923), (1430, u.cy), (u.x0, u.cy)])
    c.arrow([(b1[3].x1, 524), (ss.x0, 524)], both=True, dash=True, color=PAL["amber"][0])

    blue, purple = PAL["blue"][0], PAL["purple"][0]
    c.arrow([(b1[1].cx, b1[1].y0), (router.cx, router.y1)], color=blue)
    c.text(router.cx + 12, 352, "reads one", 17, color=blue)
    c.text(router.cx + 12, 373, "snapshot", 17, color=blue)
    c.arrow([(b1[2].cx, b1[2].y0), (keys.cx, keys.y1)], color=blue)
    c.text(keys.cx + 12, 362, "Verify(token)", 17, color=blue)
    c.arrow([(metrics.cx, 412), (metrics.cx, metrics.y1)], dash=True)
    c.text(metrics.cx + 12, 352, "every step", 17, color=QUIET)
    c.text(metrics.cx + 12, 373, "counts", 17, color=QUIET)
    c.arrow([(admin.x0, 265), (keys.x1, 265)], color=purple)
    c.arrow([(admin.cx, admin.y0), (admin.cx, 178), (router.cx, 178), (router.cx, router.y0)], color=purple)
    c.text(xs[1] + w + 30, 790, "A step can also answer at the edge: a cache hit, or", 17, color=PAL["red"][0])
    c.text(xs[1] + w + 30, 812, "400, 401, 404, 405, 408, 413, 429, 499, 500, 502, 503, 504", 17, color=PAL["red"][0])
    legend(c, [("blue", "routing, body limit"), ("purple", "auth"), ("amber", "rate limit"), ("green", "cache"),
               ("red", "failure handling"), ("teal", "forward, services"), ("gray", "client, admin, metrics"),
               ("arrow", "request"), ("arrow-blue", "read per request"), ("arrow-purple", "admin change"),
               ("dash-amber", "count sync"), ("dash", "metrics")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _routing_panel(c: Canvas) -> None:
    r = _g("routing_and_reload")
    zone(c, 20, 140, 890, 640, "1. Route lookup and hot reload (routing_and_reload.json)", "blue")
    y = 180
    for x, h in [(40, "request"), (400, "route"), (590, "upstream path"), (800, "code")]:
        c.text(x, y, h, 16, bold=True)
    for row in r["lookups"]:
        y += 36
        req = row["request"]
        if row.get("host"):
            req = row["host"].split(".")[0] + ": " + req
        c.text(40, y + 4, req, 15, mono=True)
        c.text(400, y + 4, row["route"], 15)
        c.text(590, y + 4, row.get("upstream_path", "-"), 15, mono=True)
        chip(c, 800, y, str(row["status"]), _status_kind(row["status"]), size=14, h=28, pad=8)
    hr = r["hot_reload"]
    y += 50
    y = _para(c, 40, y, "Exact host routes first, then wildcard hosts (*.partners.example.com), then any host; inside "
                        "each, the longest path prefix on a segment boundary wins.", 830, 15, step=21)
    _para(c, 40, y + 6, f"Hot reload: {hr['versions_applied']} route table versions swapped in while "
                        f"{hr['requests_during_reload']} requests ran: {hr['answered_200']} answered 200, "
                        f"{hr['errors']} errors. A bad config is rejected and the version stays "
                        f"{hr['version_after_bad_config']}.", 830, 15, step=21)


def _auth_panel(c: Canvas) -> None:
    a = _g("auth_and_key_rotation")
    zone(c, 910, 140, 1780, 640, "2. HMAC tokens and key rotation (auth_and_key_rotation.json)", "purple")
    c.text(930, 180, "Token: " + a["token_format"], 15, color=QUIET)
    y = 214
    for x, h in [(930, "time"), (1010, "what the client sent"), (1580, "result")]:
        c.text(x, y, h, 16, bold=True)
    for s in a["steps"]:
        y += 36
        c.text(930, y + 4, s["at"], 15)
        c.text(1010, y + 4, s["note"], 14)
        label = f"{s['status']} {s.get('reason', s.get('cache', ''))}".strip()
        chip(c, 1580, y, label, _status_kind(s["status"]), size=14, h=28, pad=8)
    y += 52
    _para(c, 930, y, f"Rotation in three steps: add k2 verify-only on every instance, then make it active, then retire "
                     f"k1 after the grace period. Keys now: {', '.join(a['keys_now'])}. An instance that skipped step "
                     f"one answers \"{a['lagging_instance_error']}\".", 830, 15, step=21)


def _limit_panel(c: Canvas) -> None:
    r = _g("rate_limiting")
    zone(c, 20, 660, 890, 1170, f"3. Token bucket per client (rate_limiting.json)", "amber")
    b = r["bucket"]
    c.text(40, 700, f"Bucket: {b['burst']} tokens, refills {b['rate_per_s']} per second. alice sends 7 at once:", 16,
           color=QUIET)
    x, y = 40, 736
    for s in r["steps"][:7]:
        rem = s.get("headers", {}).get("X-RateLimit-Remaining", "")
        ch = chip(c, x, y, f"{s['status']} left {rem}", _status_kind(s["status"]), size=14, h=30, pad=7)
        x = ch.x1 + 8
    y += 46
    bob = r["steps"][7]
    c.text(40, y, f"bob at the same moment: {bob['status']} ({bob['note']}).", 15)
    y += 28
    later = [s for s in r["steps"] if s["at"] == "+0.4s"]
    codes = ", ".join(str(s["status"]) for s in later)
    c.text(40, y, f"alice after 0.4 s: {codes} (0.4 s x 5/s = 2 tokens refilled).", 15)
    d = r["distributed"]
    y += 44
    c.text(40, y, "Four instances share one limit of 100/s, burst 100:", 16, bold=True)
    y += 26
    c.text(40, y, d["setup"] + ".", 14, color=QUIET)
    y += 30
    rows = [("local buckets", d["local"], "red"), ("synced every 100 ms", d["synced_100ms"], "amber"),
            ("central counter", d["central"], "green")]
    mx = d["local"]["allowed"]
    for name, row, kind in rows:
        c.text(40, y + 3, name, 15)
        calls = f", {row['store_calls']} store calls" if "store_calls" in row else ", no store"
        _bar(c, 230, y, 330 * row["allowed"] / mx, 24, kind, f"{row['allowed']} allowed ({row['accuracy']}x){calls}")
        y += 34
    c.text(40, y + 6, f"Exact answer: {d['exact_allowed']}. Local buckets let N times the limit through.", 15,
           color=QUIET)


def _resilience_panel(c: Canvas) -> None:
    r = _g("resilience")
    zone(c, 910, 660, 1780, 1170, "4. Retries, timeouts, circuit breaker (resilience.json)", "red")
    g, p, pk, t = r["get_retried"], r["post_not_retried"], r["post_with_key_retried"], r["timeout"]
    backoff = " and ".join(f"{ms:.0f} ms" for ms in g["backoff_ms"])
    rows = [(f"GET, users fails twice: {g['upstream_calls']} calls, backoff {backoff}", g["step"]["status"]),
            (f"POST, no key: {p['upstream_calls']} call, never retried", p["step"]["status"]),
            (f"POST + Idempotency-Key: {pk['upstream_calls']} calls, {pk['orders_created']} order created",
             pk["step"]["status"]),
            (f"catalog hangs: {t['catalog_calls']} tries of 100 ms in a 350 ms budget", t["step"]["status"])]
    y = 700
    for text, status in rows:
        chip(c, 930, y, str(status), _status_kind(status), size=14, h=28, pad=8)
        c.text(990, y + 4, text, 15)
        y += 36
    y += 14
    c.text(930, y, "Breaker on users (3 failures open it, open for 5 s, 2 probes):", 16, bold=True)
    kinds = {"closed": "green", "open": "red", "half-open": "amber"}
    for s in r["breaker"]["timeline"]:
        y += 36
        c.text(930, y + 4, s["at"], 15)
        chip(c, 1000, y, s["breaker_after"], kinds[s["breaker_after"]], size=14, h=28, pad=8)
        c.text(1120, y + 4, f"{s['status']}, {s['upstream_calls']} call(s): {s['note']}", 15)
    y += 46
    c.text(930, y, f"Meanwhile the orders breaker stays {r['breaker']['orders_breaker_meanwhile']}: "
                   "each upstream fails on its own.", 15, color=QUIET)


def _cache_panel(c: Canvas) -> None:
    r = _g("cache_and_aggregation")
    zone(c, 20, 1190, 890, 1640, "5. GET cache and read-your-writes (cache_and_aggregation.json)", "green")
    y = 1232
    for s in r["cache"] + r["read_your_writes"]:
        c.text(40, y + 4, s["at"], 15)
        label = s.get("cache") or str(s["status"])
        kind = {"HIT": "green", "MISS": "blue"}.get(label, "purple")
        chip(c, 110, y, label, kind, size=14, h=28, pad=8)
        req = s["request"].replace("GET /api/v1/", "GET ").replace("PUT /api/v1/", "PUT ").replace(" via instance", " via")
        body = s.get("body")
        ver = f" -> v{body['version']}" if body else ""
        c.text(200, y + 4, f"{req}{ver}", 15, mono=True)
        c.text(480, y + 4, s["note"], 14, color=QUIET)
        y += 34
    m = r["cache_metric_catalog"]
    c.text(40, y + 12, f"catalog metric: {m['hit']} hit, {m['miss']} miss; catalog called {r['catalog_calls']} times. "
                       "A write drops only the local copy.", 15, color=QUIET)


def _aggregate_panel(c: Canvas) -> None:
    r = _g("cache_and_aggregation")
    zone(c, 910, 1190, 1780, 1640, "6. Aggregation: users + orders, one deadline (cache_and_aggregation.json)", "teal")
    y = 1232
    _para(c, 930, y, "GET /api/v1/profile/7 calls users (required) and orders (optional) in parallel with a 150 ms "
                     "route deadline in this example.", 830, 15, step=21)
    y += 60
    for s in r["aggregation"]:
        body = s["body"]
        chip(c, 930, y, str(s["status"]), _status_kind(s["status"]), size=14, h=28, pad=8)
        c.text(990, y + 4, s["note"], 15)
        y += 36
        xx = 990
        for part in ("user", "orders"):
            got = part in body.get("parts", {})
            label = f"{part}: " + ("ok" if got else body.get("errors", {}).get(part, "missing"))
            ch = chip(c, xx, y, label, "green" if got else "red", size=14, h=28, pad=8)
            xx = ch.x1 + 10
        c.text(xx + 6, y + 4, f"partial: {str(body['partial']).lower()}", 15, color=QUIET)
        y += 52


def algorithms() -> Canvas:
    c = Canvas(1740, "API gateway: routing, auth, limits, resilience, cache, aggregation",
               "Every number is read from patterns/api-gateway/tests/regression/golden/ (manual clock, fake services, "
               "seeded jitter, no randomness).")
    _routing_panel(c)
    _auth_panel(c)
    _limit_panel(c)
    _resilience_panel(c)
    _cache_panel(c)
    _aggregate_panel(c)
    legend(c, [("green", "success / hit / closed"), ("blue", "miss"), ("amber", "429 / 503 / half-open"),
               ("red", "error / open"), ("purple", "write")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _fleet_panel(c: Canvas) -> None:
    d = _g("load_test_simulation")
    rows, wl = d["instances"], d["workload"]
    zone(c, 20, 140, 1780, 640, "1. One instance or four (load_test_simulation.json, instances)", "blue")
    _para(c, 40, 176, f"{wl['normal_rps']} req/s from {wl['clients']} clients plus one abusive client at "
                      f"{wl['abuser_rps']} req/s, {wl['duration_s']} s of virtual time. Each instance: "
                      f"{wl['cores_per_instance']} cores, {wl['gateway_cpu_ms']} ms of gateway CPU per request. "
                      f"Mix: {wl['route_mix']}.", 1700, 15, step=21)
    heads = [(40, "configuration"), (360, "gateway overhead p50 / p95 / p99 (ms)"),
             (1050, "goodput, errors, cache hits, lost in crash")]
    for x, h in heads:
        c.text(x, 250, h, 16, bold=True)
    mx = max(r["overhead_p99_ms"] for r in rows)
    y = 286
    for r in rows:
        c.text(40, y + 18, r["name"], 15)
        for i, (key, kind) in enumerate([("overhead_p50_ms", "green"), ("overhead_p95_ms", "amber"),
                                         ("overhead_p99_ms", "red")]):
            _bar(c, 360, y + i * 20, 520 * r[key] / mx, 16, kind, f"{r[key]:.2f}", 13)
        c.text(1050, y + 18, f"{r['goodput_rps']:.0f} req/s, {r['error_pct']:.2f}% errors, "
                             f"{r['cache_hit_pct']:.1f}% hits, {r['lost_to_instance_crash']} lost", 15, mono=True)
        y += 66
    y += 8
    one, four, nopool = rows[0], rows[1], rows[2]
    _para(c, 40, y + 2, f"Four instances cut p99 overhead from {one['overhead_p99_ms']:.2f} ms to "
                        f"{four['overhead_p99_ms']:.2f} ms (less queueing for CPU). Without a connection pool each "
                        f"request pays a {wl['handshake_ms']} ms handshake: p50 {nopool['overhead_p50_ms']:.2f} ms. A "
                        "crash drops the requests in flight and those sent before the balancer notices "
                        f"({wl['detect_after_s']} s).", 1700, 15, step=21)


def _limits_panel(c: Canvas) -> None:
    rows = _g("load_test_simulation")["rate_limits"]
    zone(c, 20, 660, 890, 1200, "2. Rate-limit accuracy across instances (rate_limits)", "amber")
    _para(c, 40, 696, "Abusive client allowed per second against a limit of 100/s (the dashed line). Normal clients "
                      "limited by mistake: 0 in every row.", 830, 15, step=21)
    mx = max(r["abuser_allowed_rps"] for r in rows)
    scale = 560 / mx
    y = 770
    kinds = ["green", "red", "amber", "blue"]
    for r, kind in zip(rows, kinds):
        c.text(40, y, r["name"], 16, bold=True)
        calls = f"{r['limiter_store_calls']} store calls" if r["limiter_store_calls"] else "no store"
        _bar(c, 40, y + 26, scale * r["abuser_allowed_rps"], 26, kind,
             f"{r['abuser_allowed_rps']:.1f}/s ({r['rate_limit_accuracy']:.2f}x), {calls}", 14)
        lx = 40 + scale * r["limit_rps"]
        c.line([(lx, y + 20), (lx, y + 58)], PAL["gray"][0], 2, dash=True)
        y += 86
    central = rows[3]
    _para(c, 40, y, f"A central counter is exact but adds a store round trip to every request: overhead p99 "
                    f"{central['overhead_p99_ms']:.2f} ms versus {rows[2]['overhead_p99_ms']:.2f} ms synced.", 830,
          15, step=21)


def _isolation_panel(c: Canvas) -> None:
    rows = _g("load_test_simulation")["isolation"]
    zone(c, 910, 660, 1780, 1200, "3. One slow upstream (isolation)", "red")
    _para(c, 930, 696, "orders slows to 800 ms from 5 s to 20 s. Do users and catalog (the healthy routes) "
                       "stay healthy?", 830, 15, step=21)
    mx = max(r["healthy_routes_error_pct"] for r in rows) or 1
    gmx = max(r["goodput_rps"] for r in rows)
    y = 770
    kinds = ["red", "amber", "green"]
    for r, kind in zip(rows, kinds):
        c.text(930, y, r["name"], 16, bold=True)
        _bar(c, 930, y + 26, 300 * r["healthy_routes_error_pct"] / mx, 24, kind,
             f"healthy routes: {r['healthy_routes_error_pct']:.2f}% errors", 14)
        _bar(c, 930, y + 56, 300 * r["goodput_rps"] / gmx, 24, "blue",
             f"goodput {r['goodput_rps']:.0f} req/s, orders tries/call {r['orders_tries_per_call']:.2f}", 14)
        y += 110
    _para(c, 930, y - 6, "No timeouts: slow calls fill every slot and the healthy routes are shed. Timeouts free the "
                         "slots, but retries add load. A breaker and a bulkhead per upstream fail orders fast, so the "
                         "healthy routes see 0% errors.", 830, 15, step=21)


def scaling() -> Canvas:
    c = Canvas(1300, "API gateway at scale: instances, shared limits, isolation",
               "Virtual-clock simulation (internal/sim) of N stateless instances behind an L4 balancer; "
               "numbers from golden/load_test_simulation.json.")
    _fleet_panel(c)
    _limits_panel(c)
    _isolation_panel(c)
    legend(c, [("green", "p50 / good"), ("amber", "p95 / synced"), ("red", "p99 / bad"), ("blue", "goodput / central"),
               ("gray", "limit")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

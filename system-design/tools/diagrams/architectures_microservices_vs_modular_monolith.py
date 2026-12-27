"""Diagrams of system-design/architectures/microservices-vs-modular-monolith (Java 21).

architecture: one shop API (port 18121, ?mode=) served two ways: a modular monolith (five modules
              with public APIs, in-process calls, one database with a schema per module, a
              boundary checker) and microservices (a gateway, a registry, five services each with
              its own database, retries, timeouts and trace headers); one checkout compared.
algorithms:   one checkout step by step: the monolith's single local transaction against the
              saga (durable log, reserve, charge, commit, compensations); the latency breakdown,
              commits per database and what each failure does.
scaling:      the virtual-clock Black Friday spike with a slow payment provider: cores over time,
              checkout success and bad reads per second, the result table, and the capacity plan
              at 1x, 10x and 100x.

Every number drawn is read from architectures/microservices-vs-modular-monolith/tests/regression/golden/.

Author: Animesh Kumar Dubey
"""

from render_diagrams import INK, PAL, QUIET, Canvas, box, chip, golden, legend, wrap, zone

PATTERN = "architectures/microservices-vs-modular-monolith"

MODULES = ["catalog", "cart", "inventory", "payments", "orders"]
VIOLATIONS = "violations in this lesson's code"
SERIES = {"monolith": "blue", "monolith + bulkhead": "green", "microservices": "purple"}


def _lines(c, x, y, texts, size=16, step=24, color=QUIET, width=800, gap=0):
    """Wrapped lines; ``texts`` holds strings or (string, color, bold). Returns the next y."""
    for t in texts:
        s, col, bold = (t, color, False) if isinstance(t, str) else t
        for part in wrap(s, size, width, bold):
            c.text(x, y, part, size, bold=bold, color=col)
            y += step
        y += gap
    return y


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    one = golden(PATTERN, "one_checkout.json")
    dep = golden(PATTERN, "deployment_and_ownership.json")
    cost = {r["architecture"]: r for r in dep["operational_cost_at_baseline"]}
    blue, purple, teal, amber = (PAL[k][0] for k in ("blue", "purple", "teal", "amber"))
    c = Canvas(1534, "One shop, two architectures: modular monolith and microservices",
               "architectures/microservices-vs-modular-monolith/ (Java 21). The same order domain and the same "
               "HTTP API; only the deployment and the checkout protocol differ.")
    cl = box(c, 20, 140, 330, 250, "Client", ["GET /products, POST /checkout", "POST /cart/{user}/items"],
             "gray", title_size=20, line_size=17)
    api = box(c, 430, 140, 1780, 250, "Shop HTTP API, port 18121",
              ["?mode=monolith | microservices (or --mode= at startup)",
               "X-Request-Id, JSON logs, GET /metrics (Prometheus)"], "blue", title_size=20, line_size=17)
    c.arrow([(cl.x1, 195), (api.x0, 195)])
    psp = box(c, 800, 700, 1000, 880, "Payment provider",
              ["outside; called", "only by payments:", "charge, void, refund", "by idempotency key"],
              "gray", title_size=17, line_size=16)

    # -- modular monolith -------------------------------------------------------------
    zone(c, 20, 310, 750, 1140, "Modular monolith: one deployable, N identical replicas", "blue")
    c.arrow([(690, api.y1), (690, 360)])
    c.text(704, 270, "in process", 17, color=QUIET)
    c.rect(35, 360, 735, 850, 14, None, blue, 2.0)
    c.text(50, 372, "one JVM process: modules call each other through public interfaces", 16, bold=True,
           color=blue)
    _lines(c, 50, 408, [
        ("orders calls cart, catalog, inventory, payments; cart calls catalog. No cycles.", INK, False),
        (f"Boundary checker (a unit test): {dep['module_boundary_check']['module files checked']} module files, "
         f"{dep['module_boundary_check'][VIOLATIONS]} "
         "violations; it rejects internal imports, undeclared dependencies and raw DB handles.", QUIET, False),
    ], size=16, step=24, width=670, gap=4)
    orders = box(c, 50, 540, 720, 650, "orders",
                 ["public API, hides internal/", "checkout is one local ACID transaction"], "teal",
                 title_size=19, line_size=16)
    mods = {}
    for x, mname in zip([50, 256, 420, 580], ["cart", "catalog", "inventory", "payments"]):
        mods[mname] = box(c, x, 740, x + 140, 830, mname, ["public API", "hides internal/"], "blue",
                          title_size=18, line_size=16)
        c.arrow([(x + 70, orders.y1), (x + 70, 740)], color=teal)
    c.arrow([(mods["cart"].x1, 785), (mods["catalog"].x0, 785)])
    c.arrow([(mods["payments"].x1, 785), (psp.x0, 785)])
    db = box(c, 35, 915, 735, 1015, "shop-db: one database, one schema per module",
             ["catalog | cart | inventory | payments | orders", "each schema writable by its owner only, no cross-schema joins"],
             "green", title_size=18, line_size=16)
    c.arrow([(385, 850), (385, db.y0)])
    c.text(399, 872, "own schema only", 17, color=QUIET)
    m = cost["monolith"]
    _lines(c, 35, 1034, [
        (f"Baseline: {m['deployables']} deployable, {m['app processes at minimum size']} processes, "
         f"{m['app cores']} app cores,", INK, True),
        (f"{m['databases']} database, {m['database connections']} DB connections.", INK, True),
        (f"One checkout: {one['monolith']['network_hops']} network hops, "
         f"{one['monolith']['transactions_committed']} commits, "
         f"{one['monolith']['unloaded_latency_ms']['total']:g} ms unloaded "
         f"({one['monolith']['unloaded_latency_ms']['total_without_provider']:g} ms without the provider).",
         QUIET, False),
    ], size=16, step=24, width=705, gap=2)

    # -- microservices --------------------------------------------------------------------
    zone(c, 1050, 310, 1780, 1140, "Microservices: a database per service", "purple")
    c.arrow([(1490, api.y1), (1490, 360)])
    c.text(1504, 270, "in process (one server)", 17, color=QUIET)
    gw = box(c, 1065, 360, 1520, 490, "Gateway (edge)",
             ["routes, deadlines, X-Request-Id, traceparent", "RpcClient: round robin, timeout per call,",
              "retry only 'unavailable' with jittered backoff"],
             "purple", title_size=19, line_size=16)
    reg = box(c, 1590, 360, 1765, 430, "Service registry", ["heartbeats, TTL"], "amber", title_size=16,
              line_size=16)
    c.arrow([(gw.x1, 395), (reg.x0, 395)], color=amber)
    c.text_c(1555, 377, "lookup", 17, color=QUIET)
    c.rect(1065, 520, 1765, 960, 14, None, purple, 2.0)
    c.text(1500, 556, "five services, each", 16, bold=True, color=purple)
    c.text(1500, 580, "on a free port", 16, color=QUIET)
    c.text(1500, 604, "(port 0, 127.0.0.1)", 16, color=QUIET)
    c.arrow([(1750, 520), (1750, reg.y1)], color=amber)
    so = box(c, 1080, 560, 1250, 650, "orders", ["runs the", "checkout saga"], "teal", title_size=19, line_size=16)
    odb = box(c, 1310, 560, 1450, 650, "orders-db", ["orders and", "saga log"], "green", title_size=17,
              line_size=16)
    c.arrow([(so.x1, 605), (odb.x0, 605)])
    svc = {}
    for x, mname in zip([1076, 1232, 1400, 1610], ["payments", "inventory", "catalog", "cart"]):
        svc[mname] = box(c, x, 740, x + 144, 830, mname, [], "purple", title_size=18)
        d = box(c, x, 880, x + 144, 930, f"{mname}-db", [], "green", title_size=16)
        c.arrow([(x + 72, 830), (x + 72, d.y0)])
    c.arrow([(1160, gw.y1), (1160, so.y0)])
    c.arrow([(1480, gw.y1), (1480, 740)])
    c.arrow([(1480, gw.y1), (1480, 680), (1345, 680), (1345, 740)])
    c.arrow([(gw.x1, 470), (1720, 470), (1720, 740)])
    c.arrow([(1150, so.y1), (1150, 740)], color=teal)
    for x in (1290, 1430, 1650):
        c.arrow([(1150, so.y1), (1150, 706), (x, 706), (x, 740)], color=teal)
    c.arrow([(svc["cart"].x0, 785), (svc["catalog"].x1, 785)])
    c.arrow([(svc["payments"].x0, 785), (psp.x1, 785)])
    s = cost["microservices"]
    _lines(c, 1065, 974, [
        ("orders writes a durable saga log in orders-db before every step.", INK, False),
        (f"Baseline: {s['deployables']} deployables, {s['app processes at minimum size']} processes, "
         f"{s['app cores']} app cores,", INK, True),
        (f"{s['databases']} databases, {s['database connections']} DB connections.", INK, True),
        (f"One checkout: {one['microservices']['network_hops']} network hops, "
         f"{sum(one['microservices']['transactions_committed'].values())} commits in "
         f"{sum(v > 0 for v in one['microservices']['transactions_committed'].values())} of the "
         f"{one['microservices']['databases']} databases, {one['microservices']['unloaded_latency_ms']['total']:g} ms "
         f"unloaded ({one['microservices']['unloaded_latency_ms']['total_without_provider']:g} ms without the "
         "provider).", QUIET, False),
    ], size=16, step=24, width=705, gap=2)

    # -- what a change costs ----------------------------------------------------------------
    zone(c, 20, 1210, 1780, 1416, "What a change costs (deployment_and_ownership.json)", "gray")
    c.arrow([(600, 1210), (600, 1140)], dash=True)
    c.arrow([(1290, 1210), (1290, 1140)], dash=True)
    c.text(40, 1248, "change", 16, bold=True, color=QUIET)
    c.text(500, 1248, "monolith redeploys", 16, bold=True, color=blue)
    c.text(1200, 1248, "microservices redeploy", 16, bold=True, color=purple)
    for i, r in enumerate(dep["what_a_change_redeploys"][:3]):
        y = 1276 + i * 27
        c.text(40, y, r["change"], 16, bold=True)
        c.text(500, y, r["monolith redeploys"], 16, color=INK)
        c.text(1200, y, r["microservices redeploys"], 16, color=INK)
    c.text(40, 1360, dep["ownership"]["monolith"], 16, color=QUIET)
    c.text(40, 1384, dep["ownership"]["microservices"], 16, color=QUIET)
    legend(c, [("blue", "shop API, monolith"), ("purple", "microservice"), ("teal", "orders (owns checkout)"),
               ("green", "database"), ("amber", "registry"), ("gray", "outside"), ("arrow", "call, read, write"),
               ("arrow-teal", "call by orders"), ("arrow-amber", "register, heartbeat, lookup"), ("dash", "detail of")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _steps(c, x, y, steps, kinds, w):
    """A vertical chain of chips joined by arrows; returns the next y."""
    prev = None
    for i, (s, k) in enumerate(zip(steps, kinds)):
        b = chip(c, x, y, f"{i + 1}. {s}", k, size=15, h=32, pad=10)
        if b.x1 > x + w:
            c.problems.append(f"step too wide: {s!r}")
        if prev is not None:
            c.arrow([(x + 24, prev.y1), (x + 24, b.y0)], sw=2.0)
        prev = b
        y += 52
    return y


def algorithms() -> Canvas:
    one = golden(PATTERN, "one_checkout.json")
    fm = golden(PATTERN, "failure_modes.json")
    cons = golden(PATTERN, "consistency.json")
    c = Canvas(1300, "One checkout: a local transaction against a saga",
               "Steps, latency and commits of the same checkout in both modes (one_checkout.json, "
               "failure_modes.json); cart: " + ", ".join(one["cart"]) + ".")

    zone(c, 20, 140, 700, 620, "Modular monolith: prepare, pay, then ONE commit", "blue")
    ms = one["monolith"]["result"]["steps"]
    y = _steps(c, 40, 190, ms, ["blue", "blue", "amber", "green"], 650)
    _lines(c, 40, y + 4, [
        ("Payment runs outside the transaction (never hold row locks over a network call).", INK, False),
        ("Step 4 reserves and sells stock, writes the order CONFIRMED and clears the cart in one commit: "
         "all or nothing.", QUIET, False),
        ("If the provider declines or fails: nothing to undo but the payment (void).", QUIET, False),
        ("If the process dies after step 3 or a refund fails: a job compares payments with orders and "
         "refunds what has no order.", QUIET, False),
    ], size=15, step=22, width=640, gap=4)

    zone(c, 720, 140, 1780, 620, "Microservices: a saga with a durable log and compensations", "purple")
    ss = one["microservices"]["result"]["steps"]
    kinds = ["blue", "blue", "teal", "purple", "amber", "purple", "purple", "teal"]
    _steps(c, 740, 190, ss, kinds, 600)
    comp = [("payment fails", "release stock, cancel order"),
            ("reply lost after charge", "refund, release, cancel"),
            ("selling the stock fails", "202 PENDING, recovery finishes forward"),
            ("crash mid-saga", "recovery reads the log")]
    c.text(1360, 190, "If a step fails, undo or finish forward:", 15, bold=True, color=PAL["red"][0])
    yy = 224
    for what, undo in comp:
        c.text(1360, yy, what, 15, bold=True)
        c.text(1380, yy + 22, undo, 15, color=PAL["red"][0])
        yy += 56
    _lines(c, 1360, yy + 6, [
        ("Idempotency key = order id, so a retry never charges twice.", INK, False),
        ("Each compensation is tried on its own; a failed one stays in the log for recovery.", QUIET, False),
    ], size=14, step=20, width=400, gap=4)

    # latency bars
    zone(c, 20, 650, 900, 1000, "Unloaded latency of one checkout (ms)", "gray")
    parts = [("cpu_and_serialisation", "CPU + serialisation", "blue"), ("database", "database", "green"),
             ("network", "network", "purple"), ("payment_provider", "payment provider", "gray")]
    scale = 3.6
    for i, (arch, kind) in enumerate((("monolith", "blue"), ("microservices", "purple"))):
        y = 700 + i * 70
        lat = one[arch]["unloaded_latency_ms"]
        c.text(40, y + 6, arch, 15, bold=True)
        x = 190
        for key, _, k in parts:
            w = lat[key] * scale
            if w > 0:
                c.rect(x, y, x + w, y + 32, 4, PAL[k][1], PAL[k][0], 1.6)
            x += w
        c.text(x + 10, y + 6, f"{lat['total']:g} ms ({lat['total_without_provider']:g} without the provider)",
               15, bold=True, color=PAL[kind][0])
    lx = 40
    for key, label, k in parts:
        c.rect(lx, 860, lx + 26, 880, 4, PAL[k][1], PAL[k][0], 1.6)
        lx = c.text(lx + 34, 860, label, 14, color=QUIET)[2] + 24
    _lines(c, 40, 900, [
        (f"Network hops: monolith {one['monolith']['network_hops']}, microservices "
         f"{one['microservices']['network_hops']}. The provider dominates both; without it the saga is "
         f"{one['microservices']['unloaded_latency_ms']['total_without_provider'] / one['monolith']['unloaded_latency_ms']['total_without_provider']:.1f}x "
         "slower.", INK, False),
    ], size=15, step=22, width=840)

    # commits per database
    zone(c, 920, 650, 1780, 1000, "Commits per database for one checkout", "gray")
    tx = one["microservices"]["transactions_committed"]
    c.text(940, 694, "monolith: shop-db", 15, bold=True)
    n = one["monolith"]["transactions_committed"]
    c.rect(1180, 690, 1180 + 40 * n, 716, 4, PAL["green"][1], PAL["green"][0], 1.6)
    c.text(1190 + 40 * n, 694, str(n), 15, bold=True, color=PAL["green"][0])
    y = 734
    for name, v in sorted(tx.items(), key=lambda kv: -kv[1]):
        c.text(940, y + 2, f"microservices: {name}", 15)
        if v:
            c.rect(1180, y, 1180 + 40 * v, y + 24, 4, PAL["purple"][1], PAL["purple"][0], 1.6)
        c.text(1190 + 40 * v, y + 2, str(v), 15, bold=True, color=PAL["purple"][0])
        y += 34
    c.text(940, y + 8, "orders-db: order + saga log writes before and after every step.", 14, color=QUIET)

    # failures and consistency
    zone(c, 20, 1030, 1780, 1220, "What a failure does (failure_modes.json) and what readers can see "
                                  "(consistency.json)", "red")
    rows = [
        ("monolith process down", "every route fails (503)", "red"),
        ("monolith: provider down", "products and cart ok; checkout fails, nothing sold", "amber"),
        ("micro: payments down", "products and cart ok; saga compensates, stock back to "
                                 f"{fm['microservices: payments service down']['stock of sku-001 afterwards']}",
         "amber"),
        ("micro: catalog down", "products, cart and checkout fail (everyone depends on catalog)", "red"),
        ("micro: reply lost after charge", "refunded, released, cancelled; provider keeps "
                                           f"{fm['microservices: the payment reply is lost after the charge']['money kept by the provider (cents)']} cents",
         "green"),
    ]
    for i, (what, res, k) in enumerate(rows):
        y = 1070 + i * 28
        c.text(40, y, what, 15, bold=True)
        c.text(330, y, res, 15, color=PAL[k][0])
    _lines(c, 1050, 1070, [
        ("Saga: readers see the in-between state (a reserved unit held by an order that is later "
         "declined), so another buyer can get OUT_OF_STOCK. The monolith commits once and never shows it.",
         INK, False),
        ("A crash after RESERVED: the durable log lets recovery release the stock; without it the units "
         "stay held.", QUIET, False),
    ], size=15, step=22, width=700, gap=6)
    assert cons  # read so the figure fails loudly if the golden file goes missing
    legend(c, [("blue", "read, monolith"), ("purple", "remote step"), ("teal", "saga log (orders-db)"),
               ("amber", "payment"), ("green", "commit, fixed"), ("red", "failure, compensation"),
               ("gray", "provider"), ("arrow", "next step")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
def _chart(c, x0, y0, x1, y1, title, series, ymax, unit, shade=None, ticks=4):
    """Line chart of (label, kind, [(x, y)]) over 0..30 s; ``shade`` = (t0, t1, label)."""
    c.text(x0, y0 - 30, title, 16, bold=True)
    left, right = x0 + 50, x1 - 10
    X = lambda t: left + (right - left) * t / 30.0  # noqa: E731
    Y = lambda v: y1 - (y1 - y0) * min(v, ymax) / ymax  # noqa: E731
    if shade:
        c.rect(X(shade[0]), y0, X(shade[1]), y1, 0, PAL["red"][1])
        c.text((X(shade[0]) + X(shade[1])) / 2, y0 + 4, shade[2], 13, anchor="m", color=PAL["red"][0])
    for i in range(ticks + 1):
        v = ymax * i / ticks
        c.line([(left, Y(v)), (right, Y(v))], (229, 231, 235), 1.0)
        c.text(left - 8, Y(v) - 9, f"{v:g}{unit}", 13, anchor="r", color=QUIET)
    for t in (0, 10, 20, 30):
        c.text(X(t), y1 + 6, f"{t}s", 13, anchor="m", color=QUIET)
    c.line([(left, y1), (right, y1)], QUIET, 1.5)
    for _, kind, pts in series:
        c.line([(X(t), Y(v)) for t, v in pts], PAL[kind][0], 3.0)


def scaling() -> Canvas:
    lt = golden(PATTERN, "load_test.json")
    sc = golden(PATTERN, "scaling.json")
    w = lt["workload"]
    c = Canvas(1370, "Black Friday on a virtual clock: one slow dependency, three deployments",
               f"load_test.json: {w['base_rps']:,} to {w['peak_rps']:,} req/s (ramp {w['ramp_s'][0]} to "
               f"{w['ramp_s'][1]} s), {w['mix_pct'][0]}% reads, {w['mix_pct'][1]}% cart, {w['mix_pct'][2]}% "
               f"checkout, {w['skus']} SKUs (Zipf), seed {w['seed']}; scaling.json for the plans.")
    slow = w["slow_payment_provider_s"]
    tl = lt["timelines"]
    scen = "spike + slow payment provider"
    zone(c, 20, 140, 1780, 520, f"1. Per second, payment provider slow from {slow[0]} to {slow[1]} s", "blue")
    cw = 560
    charts = [
        ("app cores (60% CPU target; the monoliths overlap)", 1, 40, ""),
        ("checkouts that succeed (%)", 3, 100, "%"),
        ("reads that fail or miss the 200 ms SLO (%)", 2, 30, "%"),
    ]
    for i, (title, idx, ymax, unit) in enumerate(charts):
        x0 = 40 + i * (cw + 20)
        series = [(a, k, [(p[0], p[idx]) for p in tl[f"{a} | {scen}"]]) for a, k in SERIES.items()]
        _chart(c, x0, 210, x0 + cw, 450, title, series, ymax, unit, (slow[0], slow[1], "slow"))
    lx = 60
    for a, k in SERIES.items():
        c.line([(lx, 492), (lx + 36, 492)], PAL[k][0], 4)
        lx = c.text(lx + 46, 483, a, 15, color=INK)[2] + 40
    c.text(lx, 483, "The bulkhead (48 checkout permits per replica) keeps slow checkouts from starving reads.",
           15, color=QUIET)

    zone(c, 20, 550, 1780, 900, "2. Results: checkout latency, success, read health, blast radius, cost "
                                "(30 s each)", "purple")
    cols = [(40, "architecture"), (290, "scenario"), (560, "checkout p50 / p95 / p99 ms"), (880, "success"),
            (990, "read p99"), (1100, "read errors"), (1230, "blast radius"), (1370, "peak cores"),
            (1500, "core-s"), (1610, "processes")]
    for x, h in cols:
        c.text(x, 592, h, 15, bold=True, color=PAL["purple"][0])
    for i, r in enumerate(lt["results"]):
        y = 626 + i * 34
        k = SERIES[r["architecture"]]
        c.text(40, y, r["architecture"], 15, bold=True, color=PAL[k][0])
        c.text(290, y, r["scenario"], 15)
        c.text(560, y, f"{r['checkout_p50_ms']:g} / {r['checkout_p95_ms']:g} / {r['checkout_p99_ms']:g}", 15)
        c.text(880, y, f"{r['success_rate_pct']:g}%", 15, bold=True,
               color=PAL["green" if r["success_rate_pct"] >= 99.9 else "amber"][0])
        c.text(990, y, f"{r['read_p99_ms']:g} ms", 15)
        c.text(1100, y, f"{r['read_failed']:,}", 15, bold=True,
               color=PAL["red" if r["read_failed"] else "green"][0])
        c.text(1230, y, f"{r['blast_radius_pct']:g}%", 15, bold=True,
               color=PAL["red" if r["blast_radius_pct"] else "green"][0])
        c.text(1370, y, str(r["peak_app_cores"]), 15)
        c.text(1500, y, f"{r['core_seconds']:g}", 15)
        c.text(1610, y, str(r["peak_processes"]), 15)
    _lines(c, 40, 840, [
        ("Blast radius = the share of reads hurt while only payments was slow. Instances in the spike run: "
         + "; ".join(f"{r['architecture']}: {r['instances']}" for r in lt["results"] if r["scenario"] == "spike")
         + ".", QUIET, False),
    ], size=14, step=20, width=1720)

    zone(c, 20, 930, 1780, 1290, "3. Capacity plan (60% CPU target): the monolith replicates everything, "
                                 "microservices scale the hot service", "green")
    hdr = [(40, "load"), (200, "architecture"), (400, "app cores"), (530, "DB cores (shards)"),
           (730, "processes"), (860, "hot row"), (980, "instances per unit")]
    for x, h in hdr:
        c.text(x, 972, h, 15, bold=True, color=PAL["green"][0])
    for i, p in enumerate(sc["plans"]):
        y = 1006 + i * 34
        k = "blue" if p["architecture"] == "monolith" else "purple"
        mult = {6000: "1x", 60000: "10x", 600000: "100x"}.get(p["rps"], "")
        c.text(40, y, f"{mult} {p['rps']:,}/s", 15, bold=True)
        c.text(200, y, p["architecture"], 15, bold=True, color=PAL[k][0])
        c.text(400, y, f"{p['app_cores']:,}", 15)
        shards = sum(d["shards"] for d in p["databases"])
        c.text(530, y, f"{p['db_cores']:,} ({shards})", 15)
        c.text(730, y, f"{p['processes']:,}", 15)
        c.text(860, y, f"{p['hot_row_utilization']:g}", 15, bold=True,
               color=PAL["green" if p["hot_row_ok"] else "red"][0])
        units = ", ".join(f"{u['unit']} {u['instances']}" for u in p["units"])
        c.text(980, y, units, 15, color=INK)
    _lines(c, 40, 1218, [
        (f"Hot key: the top SKU takes {sc['hottest_sku_share_of_checkouts']:.0%} of checkouts. Its stock row "
         "is a lock both designs share; above 0.7 utilisation it queues, so at 10x split the row into stock "
         "buckets or reserve asynchronously, whatever the architecture.", INK, False),
        ("Shared database: one shop-db shards as a whole. Database per service: only catalog-db and orders-db "
         "need shards at 10x; the others stay single nodes.", QUIET, False),
    ], size=15, step=22, width=1700, gap=6)
    legend(c, [("blue", "monolith"), ("green", "monolith + bulkhead, ok"), ("purple", "microservices"),
               ("red", "slow window, hurt"), ("amber", "degraded")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

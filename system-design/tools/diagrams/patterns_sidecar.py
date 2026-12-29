"""Diagrams of system-design/patterns/sidecar (Rust): architecture, algorithms, scaling.

Every number drawn in the algorithms and scaling images is read from
patterns/sidecar/tests/regression/golden/*.json, so the images show what the
lesson code produced (the identity checks, the config protocol, the outbound
request path, the lifecycle orderings, the cost model and the 1,000-sidecar
virtual-clock load test).

Author: Animesh Kumar Dubey
"""

from render_diagrams import (EDGE, PAL, QUIET, Canvas, box, chip, golden, legend, line_height, wrap, zone)

PATTERN = "patterns/sidecar"

GRID = (226, 230, 236)
SHADE = (254, 243, 199)


def _g(name):
    return golden(PATTERN, name + ".json")


def _find(rows, key, name):
    return next(r for r in rows if r[key] == name)


def _para(c: Canvas, x, y, s, width, size=16, color=QUIET, step=22):
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def _bar(c: Canvas, x, y, w, h, kind, label=None, size=14):
    stroke, fill = PAL[kind]
    c.rect(x, y, x + max(w, 3), y + h, 4, fill, stroke, 1.8)
    if label:
        c.text(x + max(w, 3) + 8, y + (h - line_height(size)) / 2, label, size, color=QUIET)


def _chart(c: Canvas, x0, y0, x1, y1, xmax, ymin, ymax, xticks, yticks, xfmt, yfmt, shade=None, shade_label=None):
    """Axes, grid and labels; returns a function mapping data to pixels."""
    def px(x, y):
        return (x0 + (x1 - x0) * x / xmax, y1 - (y1 - y0) * (y - ymin) / (ymax - ymin))

    if shade:
        a, b = px(shade[0], ymin)[0], px(shade[1], ymin)[0]
        c.rect(a, y0, b, y1, 0, SHADE)
        if shade_label:
            c.text((a + b) / 2, y0 + 8, shade_label, 14, color=PAL["amber"][0], anchor="m")
    for v in yticks:
        _, y = px(0, v)
        c.line([(x0, y), (x1, y)], GRID, 1.2)
        c.text(x0 - 8, y - line_height(13) / 2, yfmt(v), 13, color=QUIET, anchor="r")
    for v in xticks:
        x, _ = px(v, ymin)
        c.text(x, y1 + 10, xfmt(v), 13, color=QUIET, anchor="m")
    c.line([(x0, y0), (x0, y1), (x1, y1)], EDGE, 1.8)
    return px


# ---------------------------------------------------------------------------
# architecture
# ---------------------------------------------------------------------------
def architecture() -> Canvas:
    c = Canvas(1112, "Sidecar: a proxy in every pod, configured by a control plane",
               "patterns/sidecar/ (Rust, standard library). The apps know nothing about keys, endpoints, retries "
               "or metrics; their sidecars do it for them.")
    purple, red = PAL["purple"][0], PAL["red"][0]
    cp = box(c, 420, 130, 1220, 235, "Control plane (controlplane.rs, config.rs)",
             ["versioned snapshots; incremental (delta) or full push", "scoped: each sidecar gets only what it calls"],
             "purple", title_size=20, line_size=17)
    zone(c, 300, 310, 1060, 950, "Pod orders-0", "gray")
    zone(c, 320, 352, 1040, 750, "Sidecar (proxy.rs), port 18109 in make run", "blue")
    zone(c, 1130, 310, 1780, 950, "Pods inventory-0..2", "gray")
    zone(c, 1185, 352, 1455, 885, "Their sidecars", "blue")
    fe = box(c, 20, 565, 215, 685, "Caller", ["frontend identity", "traceparent"], "gray", title_size=20, line_size=17)
    adm = box(c, 345, 397, 1015, 477, "Admin: /ready  /metrics  /admin/config  /admin/logs",
              ["config replies: ACK 200, NACK 400, stale 409"], "teal", title_size=18, line_size=17)
    inb = box(c, 345, 550, 660, 725, "Inbound", ["1. verify identity (identity.rs)", "2. authz: path + caller",
                                                 "3. strip x-mesh-peer from", "the caller, set the real one"],
              "teal", title_size=20, line_size=17)
    outb = box(c, 700, 550, 1015, 725, "Outbound (outbound.rs)", ["route, round robin, sign", "per-try timeout, retries",
                                                                  "retry budget 20%", "outlier ejection"],
               "teal", title_size=20, line_size=17)
    app = box(c, 345, 825, 1015, 925, "orders app (app.rs)", ["GET /orders/{id}: calls inventory at",
                                                             "its own sidecar /outbound/inventory/..."],
              "green", title_size=20, line_size=17)
    rb = []
    for i, (note, kind) in enumerate([("healthy", "green"), ("failing: 503", "red"), ("healthy", "green")]):
        y0 = 402 + i * 163
        s = box(c, 1205, y0, 1435, y0 + 130, f"inventory-{i} sidecar", ["verify, authz,", "set x-mesh-peer"], "blue",
                title_size=18, line_size=17)
        a = box(c, 1525, y0, 1755, y0 + 130, f"inventory-{i} app", [note], kind, title_size=18, line_size=17)
        c.arrow([(s.x1, s.cy), (a.x0, a.cy)])
        rb.append(s)

    c.arrow([(fe.x1, fe.cy), (inb.x0, fe.cy)])
    c.text_c(258, fe.cy - 20, "token", 18, color=QUIET)
    c.arrow([(inb.cx, inb.y1), (inb.cx, app.y0)])
    c.text(inb.cx + 12, 776, "x-mesh-peer", 18, color=QUIET)
    c.arrow([(outb.cx, app.y0), (outb.cx, outb.y1)])
    c.text(outb.cx + 12, 776, "/outbound/...", 18, color=QUIET)
    c.arrow([(outb.x1, 585), (1095, 585), (1095, rb[0].cy), (rb[0].x0, rb[0].cy)])
    c.arrow([(outb.x1, rb[1].cy), (rb[1].x0, rb[1].cy)], dash=True, color=red)
    c.arrow([(outb.x1, 675), (1095, 675), (1095, rb[2].cy), (rb[2].x0, rb[2].cy)])
    c.text(1148, 902, "inventory-1 is ejected for 10 s: no calls. Every request carries", 17, color=QUIET)
    c.text(1148, 924, "a fresh signed token and the traceparent.", 17, color=QUIET)
    c.arrow([(inb.cx, inb.y0), (inb.cx, adm.y1)], dash=True)
    c.text(inb.cx + 12, 503, "in and out: counts, logs", 18, color=QUIET)
    c.arrow([(outb.cx, adm.y1), (outb.cx, outb.y0)], dash=True, color=purple)
    c.text(outb.cx + 12, 503, "new routes", 18, color=purple)
    c.arrow([(960, cp.y1), (960, adm.y0)], dash=True, color=purple)
    c.text(948, 262, "POST /admin/config, the reply is ACK or NACK", 18, color=purple, anchor="r")
    c.arrow([(cp.x1, cp.cy), (1400, cp.cy), (1400, 352)], dash=True, color=purple)
    _para(c, 30, 970, "If the control plane is down, every sidecar keeps routing with its last good config. A bad "
                      "config is NACKed and never replaces it. /outbound/ and /admin/ are answered only on loopback: "
                      "to the pod's own app and, in this one-machine demo, the control plane. The cost of two "
                      "proxies per hop is in docs/scaling.png.", 1740, 16, step=24)
    legend(c, [("blue", "sidecar"), ("teal", "its three parts"), ("green", "app"), ("purple", "control plane"),
               ("red", "failing app"), ("gray", "caller, pod"), ("arrow", "request"), ("dash-purple", "config"),
               ("dash-red", "ejected, no calls"), ("dash", "what it records")])
    return c


# ---------------------------------------------------------------------------
# algorithms
# ---------------------------------------------------------------------------
def _identity_panel(c: Canvas) -> None:
    g = _g("identity")
    zone(c, 20, 140, 890, 720, "1. Identity header, the mTLS stand-in (identity.json)", "teal")
    tok = g["token"]
    body, sig = tok.rsplit(";sig=", 1)
    c.text(40, 180, body, 13, mono=True)
    c.text(40, 202, "sig=" + sig[:40] + "...", 13, mono=True, color=QUIET)
    y = _para(c, 40, 232, "HMAC-SHA-256 over the fields with the mesh key. Checked in order: format, key known, key "
                          "not retired, signature, then issue and expiry times (2 s skew).", 830, 15, step=21)
    y += 6
    for ch in g["checks"]:
        ok = ch["result"].startswith("ok")
        res = ch["result"].replace("spiffe://mesh.local/ns/shop/sa/", "")
        res = res.replace(" (401 before the app sees it)", "")
        c.text(40, y + 4, ch["case"].replace(" (expired at 61 s, 2 s skew allowed)", " (within the 2 s skew)"), 14)
        chip(c, 560, y, res, "green" if ok else "red", size=13, h=24, pad=8)
        y += 30
    y += 8
    c.text(40, y, "Rotating the mesh key while two sidecars talk (120 requests, push 400 ms late):", 15, bold=True)
    y += 30
    for r in g["rotation"]:
        kind = "red" if r["refused"] else "green"
        _bar(c, 40, y, 120 + 12 * r["refused"], 22, kind, f"{r['plan']}: {r['refused']} refused", 14)
        y += 30
        steps = "; ".join(s.replace("inventory", "inv") for s in r["steps"][:6])
        y = _para(c, 56, y, steps, 820, 13, step=18) + 6


def _config_panel(c: Canvas) -> None:
    g = _g("config")
    zone(c, 910, 140, 1780, 720, "2. Config pushes: ACK, NACK, stale (config.json)", "purple")
    y = 180
    for s in g["client"]:
        res = s["result"]
        kind = "green" if res.startswith("ACK") else ("amber" if res.startswith("stale") else "red")
        short = res.split(":")[0]
        c.text(930, y + 4, s["push"].replace(" (the control plane's answer to that NACK)", " (answer to the NACK)")
               .replace(" (built on a base this sidecar no longer has)", " (wrong base)")
               .replace(" with a route to a cluster that does not exist", ": route to a missing cluster")
               .replace(" (a late, reordered push)", " (late replay)")
               .replace(" (endpoint .3 replaced by .4)", ""), 14)
        c.text(1500, y + 4, f"{s['bytes']} B", 14, color=QUIET, anchor="r")
        chip(c, 1520, y, short, kind, size=13, h=24, pad=8)
        y += 32
    y += 4
    y = _para(c, 930, y, f"The sidecar runs exactly one version at a time and only moves forward: acks {g['acks']}, "
                         f"nacks {g['nacks']}, stale {g['stale']}. A NACK keeps the last good config; a wrong-base "
                         "delta is answered with a full snapshot.", 830, 15, step=21)
    y += 10
    c.text(930, y, "One endpoint change, three sidecars (one scoped to pricing):", 15, bold=True)
    y += 30
    for f in g["fan_out"]:
        kind = "amber" if f["mode"] == "full" else "green"
        later = sum(p["bytes"] for p in f["pushes"] if p["version"] == 2)
        _bar(c, 930, y, later / 4, 22, kind, f"{f['mode']}: {later} B for the change "
                                              f"({f['bytes_total']} B with the first sync)", 14)
        y += 32
    _para(c, 930, y + 4, "The scoped sidecar gets nothing: the change is outside what it calls.", 830, 15, step=21)


def _routing_panel(c: Canvas) -> None:
    g = _g("routing")
    zone(c, 20, 740, 1100, 1320, "3. One outbound request at a time (routing.json, scripted clock)", "blue")
    y = 778
    for x, h in [(40, "t ms"), (110, "request"), (470, "tries"), (900, "status"), (980, "flag"), (1040, "ms")]:
        c.text(x, y, h, 14, bold=True)
    for r in g["requests"]:
        y += 27
        name = r["request"].replace(" (not idempotent; every endpoint hangs)", " (hangs)")
        name = name.replace(" (.2 healthy again, ejection over)", " (.2 back)").replace(" (from a traced client)", " (traced)")
        c.text(40, y, str(r["t_ms"]), 13)
        c.text(110, y, name, 13)
        x = 470
        for t in r["tries"]:
            ep, out = t.split(" ", 1)
            kind = "green" if out == "ok" else "red"
            b = chip(c, x, y - 3, ep.replace("10.0.1.", ".").replace(":8080", "") + " " + out, kind, size=12, h=22, pad=6)
            x = b.x1 + 6
        c.text(900, y, str(r["status"]), 13)
        c.text(980, y, r["flag"], 13, bold=r["flag"] != "-")
        c.text(1040, y, str(r["duration_ms"]), 13)
    b = g["burst_summary"]
    more = b["burst_tries"] - 3 * b["burst_flags"]["URX"] - b["burst_flags"]["UO"]
    y += 40
    y = _para(c, 40, y, f"Then {b['burst_requests']} requests while every endpoint answers 503: the first "
                        f"{b['burst_flags']['URX']} use all retries (flag URX), the next {b['burst_flags']['UO']} are "
                        f"stopped by the retry budget (flag UO), {more} of them after one retry. "
                        f"{b['burst_tries']} tries in all instead of {3 * b['burst_requests']}.", 1040, 15, step=21)
    _para(c, 40, y + 4, "Three consecutive failures eject .2 for 10 s; a POST that timed out is not retried (the "
                        "server may have done it); the first request continues the caller's trace id.", 1040, 15, step=21)


def _lifecycle_panel(c: Canvas) -> None:
    g = _g("lifecycle")
    zone(c, 1120, 740, 1780, 1320, "4. Start and stop order (lifecycle.json)", "amber")
    y = 778
    c.text(1140, y, "Startup: sidecar config arrives at 1.5 s", 15, bold=True)
    xmax = 12000
    x0, x1 = 1140, 1750
    y += 34
    for s in g["startup"]:
        w = (x1 - x0) * s["serving_at_ms"] / xmax
        kind = "red" if s["app_restarts"] else "green"
        _bar(c, x0, y, w * 0.72, 20, kind)
        c.text(x0, y + 26, f"{s['order']}: serving at {s['serving_at_ms'] / 1000:.1f} s, "
                           f"{s['failed_calls']} failed calls, {s['app_restarts']} app restart"
                           f"{'' if s['app_restarts'] == 1 else 's'}", 14, color=QUIET)
        y += 60
    y += 6
    c.text(1140, y, "Shutdown: one 7 s request in the app at SIGTERM", 15, bold=True)
    y += 32
    for s in g["shutdown"]:
        kind = "green" if s["failed"] == 0 else ("amber" if s["failed"] < 3 else "red")
        chip(c, 1140, y, s["policy"].replace(" (max 30 s)", ""), kind, size=14, h=28, pad=10)
        y += 34
        c.text(1160, y, f"failed {s['failed']}, refused at connect {s['refused_at_connect']}, "
                        f"completed {s['completed']}, sidecar exits {s['sidecar_exit_ms'] / 1000:.1f} s", 13,
               color=QUIET)
        y += 32
    _para(c, 1140, y + 4, "Hold the app until /ready; let the sidecar exit only after the app.", 620, 15, step=21)


def algorithms() -> Canvas:
    c = Canvas(1420, "Sidecar: identity, config protocol, request path, lifecycle",
               "Every number is read from patterns/sidecar/tests/regression/golden/ (scripted clocks and seeds, the "
               "lesson's real code).")
    _identity_panel(c)
    _config_panel(c)
    _routing_panel(c)
    _lifecycle_panel(c)
    legend(c, [("green", "accepted / ok"), ("red", "refused / failed"), ("amber", "stale / partial"),
               ("teal", "identity"), ("purple", "config"), ("blue", "requests")])
    return c


# ---------------------------------------------------------------------------
# scaling
# ---------------------------------------------------------------------------
TRAFFIC_KIND = {"no retries, no outlier detection": "red", "retries (2, budget 20%)": "amber",
                "outlier detection": "blue", "retries + outlier detection": "green"}


def _rollout_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    m = lt["mesh"]
    zone(c, 20, 140, 890, 640, "1. Config rollout to 1,000 sidecars (loadtest.json)", "purple")
    _para(c, 40, 176, f"{m['pods']:,} sidecars, {m['services']} services; a rolling deploy replaces the busiest "
                      f"service's endpoints, {m['changes']} changes {m['change_every_ms']} ms apart. Time from a change "
                      "to an affected sidecar running it:", 830, 15, step=21)
    y = 262
    scale = 0.3
    for r in lt["rollout"]:
        kind = "red" if r["full_pushes"] and r["config_kb"] > 10 else ("amber" if r["full_pushes"] else "green")
        c.text(40, y, r["name"], 15, bold=True)
        y += 24
        _bar(c, 40, y, scale * r["converge_p50_ms"], 16, kind, f"p50 {r['converge_p50_ms']:.0f} ms", 13)
        _bar(c, 40, y + 19, scale * r["converge_p99_ms"], 16, kind,
             f"p99 {r['converge_p99_ms']:.0f} ms; {r['deploy_mb']:.2f} MB sent; {r['affected']} affected", 13)
        y += 52
    _para(c, 40, y + 6, "A full push resends the whole 51.6 KB config to every sidecar for each change and queues "
                        "on the control plane's link; a delta is about 500 B. Scoped config cuts what each holds "
                        "(2.6 KB) and who gets the change.", 830, 15, step=21)


def _traffic_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    w = lt["traffic_workload"]
    zone(c, 910, 140, 1780, 640, "2. One endpoint of 10 stops answering at 5 s (loadtest.json)", "blue")
    _para(c, 930, 176, f"{w['pods']:,} client sidecars x {w['rate_per_pod']:.0f} req/s; each sidecar detects the bad "
                       "endpoint on its own. Success per second:", 830, 15, step=21)
    px = _chart(c, 990, 240, 1750, 450, w["duration_ms"] / 1000, 88, 100, [0, 5, 10, 15, 20, 25, 30],
                [88, 92, 96, 100], lambda v: f"{v:.0f} s", lambda v: f"{v:.0f}%")
    # Green first and thick, amber dashed on top: both stay at 100%.
    order = sorted(lt["traffic"], key=lambda r: {"green": 0, "amber": 2}.get(TRAFFIC_KIND.get(r["name"]), 1))
    for r in order:
        kind = TRAFFIC_KIND.get(r["name"])
        if not kind:
            continue
        pts = [px(i + 0.5, max(88, v)) for i, v in enumerate(r["success_by_second"])]
        c.line(pts, PAL[kind][0], 6 if kind == "green" else 3, dash=kind == "amber")
    y = 486
    for r in lt["traffic"]:
        kind = TRAFFIC_KIND.get(r["name"], "gray")
        c.line([(930, y + 9), (956, y + 9)], PAL[kind][0], 4)
        c.text(964, y, r["name"].replace("+ endpoint removed, ", "+ removed, "), 13)
        c.text(1420, y, f"{r['success_pct']:.2f}%", 13, anchor="r")
        c.text(1560, y, f"p95 {r['p95_ms']:.1f} ms", 13, anchor="r")
        c.text(1750, y, f"{r['tries_per_request']:.3f} tries", 13, anchor="r")
        y += 22


def _storm_panel(c: Canvas) -> None:
    lt = _g("loadtest")
    sw = lt["storm_workload"]
    zone(c, 20, 660, 890, 1170, "3. Retry storm: 3 of 10 endpoints fail (loadtest.json)", "red")
    start = lt["traffic_workload"]["bad_from_ms"] // 1000
    _para(c, 40, 696, f"Each endpoint serves at most {sw['capacity_per_s']:,} tries/s (50% headroom); above that it "
                      f"times out everything for the next 100 ms. Average success in the {sw['duration_ms'] // 1000 - start} s "
                      "after the fault:", 830, 15, step=21)
    y = 760
    for r in lt["storm"]:
        after = r["success_by_second"][start:]
        after = sum(after) / len(after)
        kind = "green" if after > 60 else ("amber" if after > 20 else "red")
        c.text(40, y, r["name"], 15, bold=True)
        y += 24
        _bar(c, 40, y, 5 * after, 18, kind,
             f"{after:.0f}% succeed ({r['success_pct']:.1f}% of the whole run)", 13)
        _bar(c, 40, y + 21, 120 * r["tries_per_request"], 14, "gray", f"{r['tries_per_request']:.2f} tries per request (whole run)", 13)
        y += 52
    _para(c, 40, y + 4, "Unbounded retries multiply load until healthy endpoints tip over too; a budget limits that. Ejection "
                        "makes it worse here: 10,000 req/s on 7 endpoints is 1,429/s each, too close to 1,500.", 830, 15, step=21)


def _cost_panel(c: Canvas) -> None:
    t = _g("topology")
    zone(c, 910, 660, 1780, 1170, "4. What the proxies cost (topology.json)", "amber")
    c.text(930, 700, "Added latency, 1 and 3 hops (p50 / p99):", 15, bold=True)
    y = 732
    for o in t["latency_overhead"]:
        kind = {"per-pod sidecar (L7)": "red", "node proxy (L4 only)": "green"}.get(o["mode"], "amber")
        c.text(930, y, f"{o['mode']}, {o['hops']} hop{'s' if o['hops'] > 1 else ''}", 14)
        _bar(c, 1250, y, 60 * o["p50_ms"], 16, kind)
        _bar(c, 1250 + 60 * o["p50_ms"] + 4, y, 60 * (o["p99_ms"] - o["p50_ms"]), 16, "gray",
             f"{o['p50_ms']:.2f} / {o['p99_ms']:.2f} ms", 12)
        y += 26
    y += 14
    c.text(930, y, f"{t['fleet']['pods']:,} pods on {t['fleet']['nodes']} nodes:", 15, bold=True)
    y += 28
    for x, h in [(930, "topology"), (1430, "MB/pod"), (1560, "push KB"), (1750, "blast radius")]:
        c.text(x, y, h, 13, bold=True, anchor="l" if x == 930 else "r")
    for r in t["topologies"]:
        y += 22
        c.text(930, y, r["name"], 13)
        c.text(1430, y, f"{r['mb_per_pod']:.1f}", 13, anchor="r")
        c.text(1560, y, f"{r['push_kb']:.1f}", 13, anchor="r")
        c.text(1750, y, f"{r['blast_radius_pods']} pod{'s' if r['blast_radius_pods'] > 1 else ''}", 13, anchor="r")
    cpr = t["control_plane_4_to_5_replicas"]
    _para(c, 930, y + 34, f"Control plane 4 -> 5 replicas: rendezvous hashing moves {cpr['moved_rendezvous']} of "
                          f"{cpr['sidecars']} sidecar streams, hash mod n would move {cpr['moved_hash_mod_n']}.",
          830, 14, step=20)


def scaling() -> Canvas:
    c = Canvas(1250, "Sidecar at scale: 1,000 sidecars, a config rollout, one bad endpoint",
               "Virtual clock, seed 42. Numbers from patterns/sidecar/tests/regression/golden/ (make load-test prints "
               "the same tables).")
    _rollout_panel(c)
    _traffic_panel(c)
    _storm_panel(c)
    _cost_panel(c)
    legend(c, [("green", "best"), ("amber", "middle"), ("red", "worst / collapse"), ("blue", "outlier detection only"),
               ("purple", "control plane"), ("gray", "load")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms, "scaling": scaling}

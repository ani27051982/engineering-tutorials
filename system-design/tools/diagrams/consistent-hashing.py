"""Diagrams for system-design/consistent-hashing (Go).

The ring in the second image is computed here with the same rules as
ring.go (Hash32 = FNV-1a 32 + murmur3 finaliser, points "<node>#<i>" sorted
by (hash, node), clockwise lookup with wrap-around, replicas = next distinct
physical nodes). Every measured number (load spread, keys moved, bounded
load) is read from the folder's golden files.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from render_diagrams import (INK, PAL, QUIET, WHITE, Canvas, arc, box, chip, go_hash_key, golden, legend,
                             ring_label, ring_point, wrap, zone)

PATTERN = "consistent-hashing"

NODE_COLORS = {"a": "blue", "b": "amber", "c": "purple", "d": "teal", "e": "green"}
SPACE = 2**32


def paragraph(c: Canvas, x, y, s, width, size=17, color=QUIET, step=24):
    """Wrapped grey text; returns the y below it."""
    for line in wrap(s, size, width):
        c.text(x, y, line, size, color=color)
        y += step
    return y


def ring_points(nodes, vnodes):
    """ring.go Add: one point per "<node>#<i>", sorted by (hash, node)."""
    return sorted((go_hash_key(f"{n}#{i}"), n, i) for n in nodes for i in range(vnodes))


def walk(points, key, replicas):
    """ring.go Replicas: first ``replicas`` distinct nodes clockwise from Hash32(key).

    Returns the visited points (in order, until the last replica) and the replicas.
    """
    h = go_hash_key(key)
    start = next((i for i, p in enumerate(points) if p[0] >= h), 0)
    visited, out = [], []
    for k in range(len(points)):
        p = points[(start + k) % len(points)]
        visited.append(p)
        if p[1] not in out:
            out.append(p[1])
        if len(out) == replicas:
            break
    return h, visited, out


def architecture() -> Canvas:
    c = Canvas(1012, "Consistent hashing: a ring of virtual nodes behind a router",
               "consistent-hashing/ (Go). Router (router.go) answers 'which node owns this key?' from a Ring "
               "(ring.go); three other schemes share its Locator interface.")
    teal = PAL["teal"][0]
    sh = box(c, 30, 200, 260, 280, "Other language", ["asks over HTTP"], "gray", title_size=21, line_size=17)
    op = box(c, 30, 300, 260, 380, "Operator", ["POST, DELETE /nodes"], "gray", title_size=21, line_size=17)
    svc = box(c, 30, 430, 260, 510, "Service", ["embeds a Ring"], "gray", title_size=21, line_size=17)
    own = box(c, 30, 580, 260, 690, "Its own Ring", ["same members,", "same answers"], "amber",
              title_size=21, line_size=17)

    zone(c, 340, 160, 1040, 600, "Router process  (cmd/router, router.go)", "blue")
    rt = box(c, 370, 206, 740, 356, "Router (HTTP)",
             ["GET /route/{key}?replicas=N", "GET /nodes   POST /nodes", "DELETE /nodes/{name}"], "blue")
    ring = box(c, 370, 420, 740, 576, "Ring  (ring.go)",
               ["160 virtual nodes per node", "Get: first point clockwise", "Replicas: next N distinct nodes"],
               "amber", line_size=17)
    hs = box(c, 800, 206, 1015, 356, "Hash32", ["hash.go: FNV-1a", "+ murmur3 finaliser"], "gray", line_size=17)

    nodes = [("Node a", "owns ~25% of the ring", "green"), ("Node b", "owns ~25%", "green"),
             ("Node c", "owns ~25%", "green"), ("Node d", "owns ~25%", "green"),
             ("Node e (just added)", "takes ~1/5 of keys", "teal")]
    nb = [box(c, 1200, 160 + i * 90, 1450, 160 + i * 90 + 76, t, [s], k, title_size=20, line_size=17)
          for i, (t, s, k) in enumerate(nodes)]
    mem = box(c, 1520, 240, 1780, 400, "Membership", ["ZooKeeper, etcd,", "Consul or gossip,", "not in this code"],
              "teal", line_size=17)

    c.arrow([(sh.x1, sh.cy), (rt.x0, sh.cy)])
    c.arrow([(op.x1, op.cy), (rt.x0, op.cy)])
    c.arrow([(svc.cx, svc.y1), (svc.cx, own.y0)])
    c.text(svc.cx + 14, 534, "look up", 17, color=QUIET)
    c.arrow([(rt.cx, rt.y1), (rt.cx, ring.y0)])
    c.text(rt.cx + 14, 376, "look up, add, remove", 17, color=QUIET)
    c.arrow([(ring.x1, 460), (hs.cx, 460), (hs.cx, hs.y1)])
    c.text(hs.cx + 14, 396, "hashes", 17, color=QUIET)
    c.arrow([(ring.x1, 530), (1120, 530), (1120, nb[0].cy), (nb[0].x0, nb[0].cy)])
    for b in nb[1:4]:
        c.arrow([(1120, b.cy), (b.x0, b.cy)])
    c.text_c(890, 512, "key -> node", 17, color=QUIET)
    # The embedded ring names the same nodes: a second line up to all four.
    c.line([(own.x1, own.cy), (1160, own.cy), (1160, nb[0].cy)])
    c.text_c(890, 618, "key -> node", 17, color=QUIET)
    c.arrow([(1120, 530), (1120, nb[4].cy), (nb[4].x0, nb[4].cy)], dash=True, color=teal)
    c.arrow([(mem.cx, mem.y0), (mem.cx, 126), (690, 126), (690, 160)], "members", at=(1170, 126), dash=True,
            color=teal, label_color=teal)

    # The other schemes ------------------------------------------------------------
    bl = box(c, 370, 740, 660, 840, "BoundedLoad", ["bounded.go:", "caps the load per node"], "gray",
             title_size=20, line_size=17)
    c.arrow([(bl.cx, bl.y0), (bl.cx, ring.y1)])
    c.text(bl.cx + 14, 690, "walks the ring", 17, color=QUIET)
    zone(c, 720, 694, 1780, 894, "Other schemes with the same Locator interface", "gray")
    loc = box(c, 1530, 740, 1760, 840, "Locator", ["spread.go:", "Get(key) -> node"], "purple", title_size=20,
              line_size=17)
    alts = [("Rendezvous (HRW)", ["rendezvous.go:", "highest score wins"]),
            ("Jump hash", ["jump.go:", "numbered buckets"]), ("Hash mod N", ["movement.go:", "the baseline"])]
    ab = [box(c, 738 + i * 262, 740, 980 + i * 262, 840, t, ls, "gray", title_size=20, line_size=17)
          for i, (t, ls) in enumerate(alts)]
    c.arrow([(ab[0].cx, 840), (ab[0].cx, 868), (loc.cx, 868), (loc.cx, 840)], dash=True)
    for b in ab[1:]:
        c.line([(b.cx, 840), (b.cx, 868)], dash=True)
    c.arrow([(690, ring.y1), (690, 668), (loc.cx, 668), (loc.cx, 740)], dash=True)
    legend(c, [("blue", "router process, HTTP API"), ("amber", "the ring"), ("gray", "client, helper, other scheme"),
               ("purple", "interface"), ("green", "cache or storage node"), ("teal", "change / production"),
               ("arrow", "request, call"), ("dash", "implements Locator"),
               ("dash-teal", "added node, production membership")])
    return c


def algorithms() -> Canvas:
    c = Canvas(1360, "Consistent hashing: the ring, virtual nodes, key movement and bounded load",
               "Ring computed with the rules of ring.go; every measured number is read from "
               "tests/regression/golden/*.json.")

    # 1. The ring and a replica walk -------------------------------------------
    zone(c, 20, 140, 880, 760, "1. Lookup and replicas on the ring", "amber")
    nodes, vnodes, rf = ["a", "b", "c", "d"], 3, 3
    points = ring_points(nodes, vnodes)
    key = "user-42"
    h, visited, replicas = walk(points, key, rf)
    c.text(40, 176, f"4 nodes x {vnodes} virtual nodes (the code uses 160), replication factor {rf}", 17,
           color=QUIET)
    cx, cy, r = 290, 440, 190
    c.circle(cx, cy, r, None, (203, 208, 216), 4)
    f_key = h / SPACE
    last = visited[-1][0] / SPACE + (1 if visited[-1][0] < h else 0)
    c.arrow(arc(cx, cy, r - 30, f_key, last))
    placed = []
    on_walk = {(n, i) for _, n, i in visited}
    # Points on the walk are drawn last and larger, so a neighbour that
    # happens to sit at almost the same position cannot hide them.
    for p, n, i in sorted(points, key=lambda q: (q[1], q[2]) in on_walk):
        stroke, _ = PAL[NODE_COLORS[n]]
        big = (n, i) in on_walk
        c.circle(*ring_point(cx, cy, r, p / SPACE), 13 if big else 9, stroke, WHITE if big else None, 2.5)
    for p, n, i in visited:
        ring_label(c, cx, cy, r, p / SPACE, f"{n}#{i}", 16, placed, bold=True)
    c.circle(*ring_point(cx, cy, r, f_key), 10, WHITE, INK, 3)
    ring_label(c, cx, cy, r, f_key, key, 17, placed, bold=True)
    c.text_c(cx, cy - 14, "2^32 positions", 17, color=QUIET)
    c.text_c(cx, cy + 12, "clockwise", 17, color=QUIET)

    x0 = 590
    c.text(x0, 220, "Walk clockwise from", 18, bold=True)
    c.text(x0, 246, f"Hash32(\"{key}\")", 18, mono=True)
    c.text(x0, 274, f"= {h:,}", 18, mono=True)
    y = 320
    seen = []
    for p, n, i in visited:
        new = n not in seen
        seen.append(n)
        kind = NODE_COLORS[n] if new else "gray"
        chip(c, x0, y, f"{n}#{i}", kind, 17, bold=True)
        c.text(x0 + 90, y + 6, f"-> replica {len(set(seen))}" if new else "skip: same machine", 17,
               color=INK if new else PAL["red"][0])
        y += 44
    c.text(x0, y + 6, f"Replicas = {', '.join(replicas)}", 18, bold=True)
    rep = golden(PATTERN, "replication.json")
    paragraph(c, 40, 706,
              f"Taking the next 3 virtual nodes instead would put two copies on one machine for "
              f"{rep['naive_walk_duplicate_keys']:,} of {rep['keys_checked']:,} keys (replication.json).", 820)

    # 2. Virtual nodes and load spread ----------------------------------------
    zone(c, 900, 140, 1780, 760, "2. More virtual nodes, more even load", "blue")
    vs = golden(PATTERN, "vnode_spread.json")
    c.text(920, 176, f"{vs['keys']:,} keys on 4 nodes: idlest and busiest node, as a share of the mean "
           f"(vnode_spread.json)", 17, color=QUIET)
    ax0, ax1, scale_max = 1080, 1600, 1800
    sx = lambda v: ax0 + (ax1 - ax0) * v / scale_max  # noqa: E731
    top = 250
    for v in (0, 500, 1000, 1500):
        c.line([(sx(v), top - 20), (sx(v), top + 6 * 62)], (226, 232, 240), 1.5)
        c.text_c(sx(v), top + 6 * 62 + 14, f"{v / 1000:.1f}x", 16, color=QUIET)
    c.line([(sx(1000), top - 20), (sx(1000), top + 6 * 62)], PAL["green"][0], 2.5, dash=True)
    for k, row in enumerate(vs["rows"]):
        y = top + k * 62
        c.text(920, y + 4, f"{row['vnodes']} vnode{'s' if row['vnodes'] > 1 else ''}", 18, bold=True)
        lo, hi = row["min_over_mean_permille"], row["max_over_mean_permille"]
        kind = "red" if hi > 1200 else ("amber" if hi > 1100 else "green")
        stroke, fill = PAL[kind]
        c.rect(sx(lo), y, sx(hi), y + 30, 6, fill, stroke, 2)
        c.text(sx(hi) + 10, y + 4, f"{lo / 1000:.2f}x - {hi / 1000:.2f}x", 17, color=QUIET)
    paragraph(c, 920, 660,
              "With one point per node the ring's arcs are wildly unequal; hundreds of points per node "
              "average the arcs out. The dashed line is a perfect 1.00x.", 840)

    # 3. Key movement --------------------------------------------------------
    zone(c, 20, 780, 880, 1270, "3. Keys moved when the cluster changes", "purple")
    km = golden(PATTERN, "key_movement.json")
    c.text(40, 816, f"{km['keys']:,} keys; hatched part = moved between two surviving nodes (pure waste)",
           17, color=QUIET)
    labels = {"hash_mod_n": "hash mod N", "ring_160": "ring, 160 vnodes", "rendezvous": "rendezvous",
              "jump": "jump hash", "jump_renumbered": "jump (renumbered)"}
    y = 856
    bx0, bx1 = 250, 760
    for title, block in (("add e to a,b,c,d", km["add_e_to_abcd"]), ("remove b", km["remove_b_from_abcd"])):
        c.text(40, y, title, 18, bold=True)
        y += 32
        for name in ("hash_mod_n", "ring_160", "rendezvous", "jump", "jump_renumbered"):
            if name not in block:
                continue
            m = block[name]
            w = (bx1 - bx0) * m["moved"] / m["keys"]
            ws = (bx1 - bx0) * m["between_survivors"] / m["keys"]
            kind = "red" if m["moved_permille"] > 500 else "green"
            stroke, fill = PAL[kind]
            c.text(60, y + 3, labels[name], 17)
            c.rect(bx0, y, bx0 + w, y + 26, 5, fill, stroke, 2)
            if ws > 0:
                for xx in range(int(bx0) + 6, int(bx0 + ws) - 2, 12):
                    c.line([(xx, y + 24), (xx + 10, y + 2)], stroke, 1.5)
            c.text(bx0 + w + 10, y + 3, f"{m['moved']:,} ({m['moved_permille'] / 10:.1f}%)", 17, color=QUIET)
            y += 36
        y += 10

    # 4. Bounded load ----------------------------------------------------------
    zone(c, 900, 780, 1780, 1270, "4. Bounded load: a hot key cannot sink one node", "teal")
    bl = golden(PATTERN, "bounded_load.json")
    hot = bl["hot_key"]
    c.text(920, 816, f"{hot['requests']:,} requests, 40% for one key, {bl['vnodes']} vnodes, factor "
           f"{bl['factor_permille'] / 1000:.2f} (bounded_load.json)", 17, color=QUIET)
    base, height = 1200, 250
    scale = max(hot["plain_max"], hot["final_capacity"]) * 1.1
    cap_y = base - height * hot["final_capacity"] / scale
    for k, n in enumerate(bl["nodes"]):
        x = 1010 + k * 180
        for j, (which, kind) in enumerate((("plain_loads", "gray"), ("bounded_loads", NODE_COLORS[n]))):
            v = hot[which][n]
            stroke, fill = PAL[kind]
            bx = x + j * 62
            c.rect(bx, base - height * v / scale, bx + 54, base, 5, fill, stroke, 2)
            c.text_c(bx + 27, base - height * v / scale - 16, str(v), 16, color=QUIET)
        c.text_c(x + 58, base + 18, f"node {n}", 17, bold=True)
    c.line([(980, cap_y), (1730, cap_y)], PAL["red"][0], 2.5, dash=True)
    c.text(1590, cap_y - 30, f"cap {hot['final_capacity']}", 17, color=PAL["red"][0], bg=WHITE)
    c.rect(920, 852, 950, 874, 5, PAL["gray"][1], PAL["gray"][0], 2)
    c.text(958, 852, "plain ring", 16, color=QUIET)
    c.rect(1070, 852, 1100, 874, 5, PAL["blue"][1], PAL["blue"][0], 2)
    c.text(1108, 852, f"bounded: {hot['displaced']} requests walked on to the next node", 16, color=QUIET)
    legend(c, [("blue", "node a"), ("amber", "node b / uneven"), ("purple", "node c"), ("teal", "node d"),
               ("gray", "plain ring / skipped"), ("green", "good / perfect"), ("red", "bad or a cap"),
               ("arrow", "clockwise walk")])
    return c


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}

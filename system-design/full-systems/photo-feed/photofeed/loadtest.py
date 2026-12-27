"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part 1 prints the tables of :mod:`photofeed.simulation` (virtual clock, the
same numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``).

Part 2 starts the real HTTP API in this process on a free port (port 0),
with the background workers running, and drives it over keep-alive
connections:

* **setup** (one client): 40 users (4 private), about 10 follows each,
  requests to private accounts approved or left pending, 6 blocks (which
  remove follows both ways), two "stars" above the celebrity threshold, and
  40 seed posts uploaded through pre-signed URLs and processed;
* **concurrent phase** (8 clients, each owning 5 users): new posts (some
  ``POST /posts`` retried with the same ``Idempotency-Key``), likes and
  unlikes with sequence numbers (some pairs sent in reverse order), comments,
  feed reads and media fetches through the CDN, while the workers process
  and fan out in the background;
* **verification**: drain the queues, aggregate counters, then page through
  every user's whole feed and read every seed post.

Timings depend on the machine, so only *correctness* is checked: every
status is a documented one; every post is in the feed of every eligible
viewer exactly once and never in a feed it must not be in (blocked either
way, not followed, private and not approved); a retried post is the same
post; like and comment counts equal what the clients intended (the last
sequence number wins); media URLs serve the variant; ``/metrics`` agrees.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
import time

from photofeed.client import sample_photo
from photofeed.clock import SystemClock
from photofeed.feed import FeedConfig
from photofeed.http_api import make_server, serve_in_background, start_workers
from photofeed.metrics import Histogram, parse_prometheus_text
from photofeed.service import Config, PhotoService
from photofeed.simulation import run_all


class _Conn:
    """A keep-alive client that records latency per route."""

    def __init__(self, port: int, latency: Histogram, lock: threading.Lock, statuses: dict) -> None:
        self.conn = http.client.HTTPConnection("127.0.0.1", port, timeout=20)
        self.latency, self.lock, self.statuses = latency, lock, statuses
        self.n = 0

    def call(self, method: str, path: str, route: str, body=None, raw: bytes | None = None,
             headers: dict | None = None) -> tuple[int, object]:
        data = raw if raw is not None else (b"" if body is None else json.dumps(body).encode())
        started = time.perf_counter()
        self.conn.request(method, path, body=data, headers={"Content-Length": str(len(data)),
                                                            "Content-Type": "application/json", **(headers or {})})
        resp = self.conn.getresponse()
        payload = resp.read()
        self.latency.observe(time.perf_counter() - started, route=route)
        self.n += 1
        with self.lock:
            key = (method, route, resp.status)
            self.statuses[key] = self.statuses.get(key, 0) + 1
        ctype = resp.getheader("Content-Type", "")
        return resp.status, (json.loads(payload) if ctype == "application/json" else payload)

    def close(self) -> None:
        self.conn.close()


def _post_photo(c: _Conn, user: str, seed: str, key: str, retry: bool) -> tuple[str, bool]:
    """Upload and post over HTTP; with ``retry`` the POST /posts is sent twice with the same key."""
    img = sample_photo(seed, 1200, 900, pixels=96)
    st, up = c.call("POST", "/uploads", "/uploads", {"user_id": user, "size_bytes": len(img)})
    assert st == 201, (st, up)
    st, _ = c.call("PUT", up["url"], "/uploads/{id}", raw=img)
    assert st == 200, st
    body = {"user_id": user, "upload_id": up["upload_id"], "caption": seed}
    st, view = c.call("POST", "/posts", "/posts", body, headers={"Idempotency-Key": key})
    assert st == 202, (st, view)
    same = True
    if retry:
        st2, again = c.call("POST", "/posts", "/posts", body, headers={"Idempotency-Key": key})
        same = st2 == 200 and again["post_id"] == view["post_id"]
    return view["post_id"], same


def run_http_load(clients: int = 8, users_per_client: int = 5, ops_per_client: int = 160, seed: int = 5) -> dict:
    """Drive the real HTTP API; return timings and checked results."""
    service = PhotoService(SystemClock(), Config(feed=FeedConfig(threshold=12)))
    server = make_server(service)
    serve_in_background(server)
    stop = start_workers(service, 0.02)
    port = server.server_address[1]
    latency = Histogram("client_latency_seconds", "client-side latency", ("route",), window=None)
    lock = threading.Lock()
    statuses: dict = {}
    bad: list = []
    rng = random.Random(seed)
    n_users = clients * users_per_client
    setup = _Conn(port, latency, lock, statuses)

    # -- setup ---------------------------------------------------------------------
    names = [f"lt{i:03d}" for i in range(n_users)]
    private = set(rng.sample(range(2, n_users), 4))
    uid = {}
    for i, n in enumerate(names):
        st, u = setup.call("POST", "/users", "/users", {"username": n, "private": i in private})
        assert st == 201, (st, u)
        uid[i] = u["user_id"]
    follows: set[tuple[int, int]] = set()
    stars = (0, 1)
    for i in range(n_users):
        targets = set(rng.sample(range(n_users), 8)) | ({0, 1} if rng.random() < 0.7 else set())
        for j in sorted(targets - {i}):
            st, out = setup.call("POST", "/follows", "/follows", {"follower_id": uid[i], "followee_id": uid[j]})
            if st != 200:
                bad.append(("follow", st, out))
            elif out["status"] == "following":
                follows.add((i, j))
            elif rng.random() < 0.7:  # the private account approves most requests
                st, _ = setup.call("POST", "/follows/approve", "/follows/approve",
                                   {"owner_id": uid[j], "requester_id": uid[i]})
                if st == 200:
                    follows.add((i, j))
    blocks: set[tuple[int, int]] = set()
    while len(blocks) < 6:
        a, b = rng.sample(range(2, n_users), 2)
        if (a, b) not in blocks and (b, a) not in blocks:
            st, _ = setup.call("POST", "/blocks", "/blocks", {"blocker_id": uid[a], "blocked_id": uid[b]})
            blocks.add((a, b))
            follows -= {(a, b), (b, a)}
    blocked = {(a, b) for a, b in blocks} | {(b, a) for a, b in blocks}
    posts: dict[str, int] = {}  # post id -> author index
    seed_posts = []
    for i in range(n_users):
        pid, _ = _post_photo(setup, uid[i], f"seed-{i}", f"seed-{i}", False)
        posts[pid] = i
        seed_posts.append(pid)
    for _ in range(3):  # stars post a few more
        for s in stars:
            pid, _ = _post_photo(setup, uid[s], f"star-{s}-{len(posts)}", f"s-{len(posts)}", False)
            posts[pid] = s
    setup.call("POST", "/admin/process", "/admin/process")
    likable = [p for p in seed_posts if posts[p] not in private]

    setup.close()  # it would sit idle past the server's timeout on a slow machine; the next call reconnects

    # -- concurrent phase -------------------------------------------------------------
    intents: dict[tuple[int, str], tuple[int, bool]] = {}  # (user, post) -> (seq, liked)
    comments: dict[str, int] = {}
    retries_same: list[bool] = []
    feed_violations: list = []

    def client(k: int) -> None:
        crng = random.Random(seed * 100 + k)
        mine = list(range(k * users_per_client, (k + 1) * users_per_client))
        c = _Conn(port, latency, lock, statuses)
        seqs: dict[tuple[int, str], int] = {}
        local_intents: dict[tuple[int, str], tuple[int, bool]] = {}
        try:
            for n in range(ops_per_client):
                u = crng.choice(mine)
                op = crng.random()
                if op < 0.10 and u not in stars:
                    pid, same = _post_photo(c, uid[u], f"c{k}-{n}", f"c{k}-{n}", crng.random() < 0.3)
                    with lock:
                        posts[pid] = u
                        retries_same.append(same)
                elif op < 0.45:
                    targets = [p for p in likable if (u, posts[p]) not in blocked]
                    p = crng.choice(targets)
                    s = seqs.get((u, p), 0)
                    if crng.random() < 0.2:  # like then unlike, delivered in reverse order
                        c.call("DELETE", f"/posts/{p}/likes?user_id={uid[u]}&seq={s + 2}", "/posts/{id}/likes")
                        st, out = c.call("POST", f"/posts/{p}/likes", "/posts/{id}/likes",
                                         {"user_id": uid[u], "seq": s + 1})
                        seqs[(u, p)] = s + 2
                        local_intents[(u, p)] = (s + 2, False)
                        if st != 200 or out["result"] != "stale":
                            bad.append(("reordered like", st, out))
                    else:
                        liked = crng.random() < 0.7
                        if liked:
                            st, out = c.call("POST", f"/posts/{p}/likes", "/posts/{id}/likes",
                                             {"user_id": uid[u], "seq": s + 1})
                        else:
                            st, out = c.call("DELETE", f"/posts/{p}/likes?user_id={uid[u]}&seq={s + 1}",
                                             "/posts/{id}/likes")
                        seqs[(u, p)] = s + 1
                        local_intents[(u, p)] = (s + 1, liked)
                        if st != 200:
                            bad.append(("like", st, out))
                elif op < 0.55:
                    targets = [p for p in likable if (u, posts[p]) not in blocked]
                    p = crng.choice(targets)
                    st, out = c.call("POST", f"/posts/{p}/comments", "/posts/{id}/comments",
                                     {"user_id": uid[u], "text": f"nice {k}-{n}"})
                    if st == 201:
                        with lock:
                            comments[p] = comments.get(p, 0) + 1
                    else:
                        bad.append(("comment", st, out))
                else:
                    st, page = c.call("GET", f"/feed?viewer_id={uid[u]}&limit=10", "/feed")
                    if st != 200:
                        bad.append(("feed", st, page))
                        continue
                    for item in page["posts"]:
                        a = next(i for i, v in uid.items() if v == item["author_id"])
                        if a != u and ((u, a) in blocked or (u, a) not in follows):
                            feed_violations.append((u, item["post_id"]))
                    if page["posts"] and crng.random() < 0.5 and "media" in page["posts"][0]:
                        st, data = c.call("GET", page["posts"][0]["media"]["thumb"], "/media/{hash}/{variant}",
                                          headers={"X-Client": f"lt{k}"})
                        if st != 200 or not bytes(data).startswith(b"PFIMG1"):
                            bad.append(("media", st))
        finally:
            c.close()
            with lock:
                for key, val in local_intents.items():
                    intents[key] = val

    threads = [threading.Thread(target=client, args=(k,)) for k in range(clients)]
    started = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall = time.perf_counter() - started
    concurrent_requests = sum(latency.count(**ls) for ls in latency.label_sets()) - setup.n

    # -- verification -------------------------------------------------------------------
    setup.call("POST", "/admin/process", "/admin/process")
    setup.call("POST", "/admin/aggregate", "/admin/aggregate")
    stop.set()
    exactly_once = never_forbidden = True
    missing, extra, dupes = [], [], []
    for v in range(n_users):
        got: list[str] = []
        cursor = None
        while True:
            q = f"/feed?viewer_id={uid[v]}&limit=20" + (f"&cursor={cursor}" if cursor else "")
            st, page = setup.call("GET", q, "/feed")
            if st != 200:
                bad.append(("final feed", st, page))
                break
            got += [p["post_id"] for p in page["posts"]]
            cursor = page["next_cursor"]
            if not cursor:
                break
        expected = {p for p, a in posts.items() if a == v or ((v, a) in follows and (v, a) not in blocked)}
        if len(got) != len(set(got)):
            dupes.append(v)
            exactly_once = False
        if set(got) != expected:
            exactly_once = False
            missing += sorted(expected - set(got))
            extra += sorted(set(got) - expected)
        if any((v, posts[p]) in blocked or (posts[p] != v and (v, posts[p]) not in follows) for p in got):
            never_forbidden = False
    counts_ok = True
    for p in seed_posts:
        st, view = setup.call("GET", f"/posts/{p}?viewer_id={uid[posts[p]]}", "/posts/{id}")
        want = sum(1 for (u, q), (_, liked) in intents.items() if q == p and liked)
        if st != 200 or view["like_count"] != want or view["comment_count"] != comments.get(p, 0):
            counts_ok = False
            bad.append(("counts", p, view.get("like_count") if isinstance(view, dict) else None, want))
    st, raw = setup.call("GET", "/metrics", "/metrics")
    metrics = parse_prometheus_text(raw.decode())
    setup.close()
    server.shutdown()
    server.server_close()

    total_requests = sum(latency.count(**ls) for ls in latency.label_sets())
    served = sum(v for k, v in metrics.items() if k.startswith("http_requests_total{"))
    unique_posts = len(posts)
    like_calls = sum(v for (m, r, s), v in statuses.items() if r == "/posts/{id}/likes")
    documented = {200, 201, 202}
    report = {
        "clients": clients, "users": n_users, "requests": total_requests, "concurrent_requests": concurrent_requests,
        "wall_s": wall, "req_per_s": concurrent_requests / wall if wall else 0.0,
        "latency_ms": {ls["route"]: {k: v * 1000 for k, v in latency.percentiles(**ls).items()}
                       for ls in latency.label_sets()},
        "posts": unique_posts, "follows": len(follows), "blocks": len(blocks), "private": len(private),
        "like_requests": like_calls, "comments": sum(comments.values()),
        "missing": missing[:5], "extra": extra[:5], "bad": bad[:5],
        "statuses": {f"{m} {r} {s}": n for (m, r, s), n in sorted(statuses.items())},
    }
    report["checks"] = {
        "only documented statuses (2xx) and every reordered unlike/like pair answered stale":
            not bad and all(s in documented for (_, _, s) in statuses),
        "every post in every eligible viewer's feed exactly once (paged to the end)": exactly_once,
        "no post in a feed it must not be in (blocked, not followed, private)": never_forbidden
            and not feed_violations,
        "a retried POST /posts with the same Idempotency-Key returned the same post": all(retries_same),
        "like counts = last intent per user (sequence numbers), comment counts add up": counts_ok,
        "metrics: every request counted": served == total_requests - 1,
        "metrics: posts created = unique posts": metrics.get('photo_posts_total{result="created"}') == unique_posts,
        "metrics: likes_total = like requests": sum(v for k, v in metrics.items()
                                                     if k.startswith("likes_total{")) == like_calls,
        "metrics: no dead letters, queues drained": metrics.get("dead_letter_jobs") == 0
            and metrics.get('queue_depth{queue="media"}') == 0 and metrics.get('queue_depth{queue="fanout"}') == 0,
    }
    return report


def print_simulation(results: dict) -> None:
    """Print the simulation tables."""
    w = results["workload"]
    print(f"Simulation (virtual clock, deterministic): {w['users']:,} users following {w['follows_per_user']} others, "
          f"celebrities followed by {', '.join(w['celebrities'])};")
    print(f"{w['history_posts']:,} posts of history, then {w['duration_s']} s of evening peak "
          f"({w['post_rate_per_s']:g} posts/s, {w['read_rate_per_s']:g} feed reads/s); {w['storm']}.")
    print(f"Celebrity threshold {w['celebrity_threshold']} followers; requests slower than "
          f"{w['deadline_ms']:,.0f} ms are errors.")
    head = f"{'configuration':<38}{'reads':>7}{'p50':>8}{'p95':>8}{'p99':>9}{'err %':>7}  {'p99 before/storm/after':>26}"
    print("\n1. Feed reads (ms)\n" + head)
    for r in results["runs"]:
        lat, ph = r["read_ms"], r["read_p99_by_phase_ms"]
        print(f"{r['name']:<38}{r['reads']:>7,}{lat['p50']:>8,.1f}{lat['p95']:>8,.1f}{lat['p99']:>9,.1f}"
              f"{r['read_error_rate']:>7.1%}  {ph['before']:>8,.1f} /{ph['storm']:>8,.1f} /{ph['after']:>7,.1f}")
    print(f"\n2. Writes and likes\n{'configuration':<38}{'fan-out':>9}{'per post':>9}{'star posts':>11}"
          f"{'lag p99':>9}{'like p99':>10}{'like err':>9}{'DB storm':>9}{'rows':>5}")
    for r in results["runs"]:
        print(f"{r['name']:<38}{r['fanout_writes']:>9,}{r['write_amplification']:>9.1f}"
              f"{r['celebrity_post_writes']:>11,}{r['fanout_lag_ms']['p99']:>9,.1f}{r['like_ms']['p99']:>10,.1f}"
              f"{r['like_error_rate']:>9.1%}{r['db_utilisation_storm_max']:>9.0%}{r['storm_post_counter_rows']:>5}")
    r = results["runs"][-1]
    print(f"\n3. The chosen design (hybrid, sharded counters): {r['posts']} posts ({r['media_deduped']} deduplicated), "
          f"time to ready p50 {r['time_to_ready_ms']['p50']:,.0f} ms / p99 {r['time_to_ready_ms']['p99']:,.0f} ms, "
          f"upload+post API p99 {r['post_api_ms']['p99']:.0f} ms;")
    print(f"   {r['timelines_pulled_per_read']} timelines pulled per read, CDN hit ratio {r['cdn_hit_ratio']:.1%} "
          f"({r['cdn_origin_fetches']:,} origin fetches), {r['feed_cache_entries']:,} feed cache entries "
          f"({r['feed_cache_bytes'] / 1e6:.1f} MB), storm post {r['storm_post_likes']:,} likes on "
          f"{r['storm_post_counter_rows']} counter rows, {r['throughput_per_s']:,.0f} requests/s.")


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    print(f"\nReal HTTP run (machine-dependent): {report['users']} users, {report['follows']} follows, "
          f"{report['blocks']} blocks, {report['private']} private accounts; {report['clients']} keep-alive clients, "
          f"in-process server on a free port, workers in the background")
    print(f"  {report['concurrent_requests']:,} requests in the concurrent phase at {report['req_per_s']:,.0f} req/s; "
          f"{report['requests']:,} requests in all; {report['posts']} posts, {report['like_requests']:,} like "
          f"requests, {report['comments']} comments")
    for route in ("/feed", "/posts", "/uploads", "/uploads/{id}", "/posts/{id}/likes", "/posts/{id}/comments",
                  "/media/{hash}/{variant}"):
        lat = report["latency_ms"].get(route)
        if lat:
            print(f"  {route:<26} p50 {lat['p50']:6.2f} ms  p95 {lat['p95']:6.2f} ms  p99 {lat['p99']:6.2f} ms")
    for name, ok in report["checks"].items():
        print(f"  [{'ok' if ok else 'FAIL'}] {name}")
    if not all(report["checks"].values()):
        print("  missing:", report["missing"], "extra:", report["extra"], "bad:", report["bad"])


def main() -> int:
    """Run both parts; exit status 1 if a correctness check failed."""
    print_simulation(run_all())
    report = run_http_load()
    print_http_run(report)
    return 0 if all(report["checks"].values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())

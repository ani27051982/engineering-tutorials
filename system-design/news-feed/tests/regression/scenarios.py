"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. A change to the fan-out rules,
the score formula or the cursor shows up as a JSON diff, which matters
because users notice when their feed reorders after a deploy.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from newsfeed import (
    AffinityStore,
    Cursor,
    FakeClock,
    FeedRanker,
    FollowGraph,
    HybridFeed,
    NewsFeedService,
    Post,
    PostStore,
    SequentialIds,
    offset_page,
)
from newsfeed.service import scaled_fanout
from newsfeed.simulation import run_all
from newsfeed.workload import comparison, threshold_sweep

MIN = 60_000
START = 1_700_000_000_000


def fanout_costs():
    """Push vs pull vs hybrid (threshold 100) on the seeded network: work done and a feed digest."""
    return comparison(threshold=100)


def hybrid_threshold_sweep():
    """Hybrid work as the threshold goes from "pull everyone" (1) to "push everyone" (1,000)."""
    return threshold_sweep(thresholds=(1, 8, 12, 100, 1_000))


def hybrid_script():
    """One celebrity and two regular authors: what each publish costs and what readers see."""
    clock = FakeClock(START)
    store, graph = PostStore(clock, SequentialIds()), FollowGraph()
    for fan in ("ana", "bo", "cy", "di", "ed"):
        graph.follow(fan, "star")
    graph.follow("ana", "pal")
    graph.follow("bo", "pal")
    graph.follow("ana", "bo")
    feed = HybridFeed(store, graph, celebrity_threshold=4)
    steps = []
    for author in ("pal", "star", "bo", "star", "pal"):
        clock.advance(MIN)
        before = feed.counters.feed_writes
        post = store.publish(author, f"{author} says hi")
        feed.on_publish(post)
        steps.append({
            "post_id": post.post_id,
            "author": author,
            "followers": graph.follower_count(author),
            "celebrity": feed.is_celebrity(author),
            "feed_writes": feed.counters.feed_writes - before,
        })
    reads = {}
    for reader in ("ana", "bo", "ed"):
        before = feed.counters.timeline_reads
        reads[reader] = {
            "feed": [p.post_id for p in feed.read(reader, 10)],
            "timelines_pulled": feed.counters.timeline_reads - before,
        }
    return {"threshold": 4, "publishes": steps, "reads": reads, "totals": feed.counters.as_dict()}


def ranking_example():
    """Six posts scored for one reader: recency, affinity and the final order."""
    affinity = AffinityStore()
    affinity.record("bo", "best_friend", 4)
    affinity.record("bo", "colleague", 1)
    ranker = FeedRanker(affinity)
    as_of = START + 600 * MIN
    posts = [
        Post(1, "best_friend", "t", as_of - 300 * MIN),
        Post(2, "news_site", "t", as_of - 10 * MIN),
        Post(3, "colleague", "t", as_of - 45 * MIN),
        Post(4, "news_site", "t", as_of - 120 * MIN),
        Post(5, "old_friend", "t", as_of - 2_000 * MIN),
        Post(6, "best_friend", "t", as_of - 1_500 * MIN),
    ]
    ranked = ranker.rank("bo", posts, as_of)
    return {
        "parameters": {"affinity_weight": ranker.affinity_weight, "horizon_minutes": ranker.horizon_minutes,
                       "max_affinity": ranker.max_affinity},
        "ranked": [
            {"post_id": r.post.post_id, "author": r.post.author, "age_minutes": (as_of - r.post.created_at) // MIN,
             "recency": r.recency, "affinity": r.affinity, "score": r.score}
            for r in ranked
        ],
    }


def pagination_script():
    """Page size 3 over 8 posts; 2 new posts arrive after page 1. Cursor vs offset."""
    clock = FakeClock(START)
    svc = NewsFeedService(clock)
    svc.follow("bo", "ana")
    for i in range(8):
        clock.advance(MIN)
        svc.publish("ana", f"p{i + 1}")
    cursor_pages, cursor = [], None
    offset_pages = []
    for page_no in range(3):
        page = svc.feed("bo", limit=3, cursor=cursor)
        cursor_pages.append([i.post.text for i in page.items])
        # The offset version re-ranks "now" on every request, like a naive API would.
        now = clock.now_ms()
        ranked = svc.ranker.rank("bo", svc.fanout.read("bo", 200, now), now)
        offset_pages.append([i.post.text for i in offset_page(ranked, 3, 3 * page_no)])
        if page_no == 0:
            first_cursor = Cursor.decode(page.next_cursor)
            for j in range(2):
                clock.advance(MIN)
                svc.publish("ana", f"new{j + 1}")
        cursor = page.next_cursor
        if cursor is None:
            break
    flat_offset = [t for page in offset_pages for t in page]
    return {
        "cursor_pages": cursor_pages,
        "offset_pages": offset_pages,
        "offset_duplicates": sorted({t for t in flat_offset if flat_offset.count(t) > 1}),
        "offset_not_shown": [t for page in cursor_pages for t in page if t not in flat_offset],
        "first_cursor": {"as_of": first_cursor.as_of, "score": first_cursor.score, "post_id": first_cursor.post_id},
    }


def consistency_window():
    """The async fan-out step by step: what each user sees before and after the queue drains."""
    clock = FakeClock(START)
    svc = NewsFeedService(clock, fanout_factory=scaled_fanout(celebrity_threshold=100, batch_size=1),
                          auto_drain=False)
    users = ("ana", "bo", "cy", "dee")
    for fan in ("bo", "cy"):
        svc.follow(fan, "ana")
    svc.session_start("dee")
    svc.drain()

    def view():
        return {u: [i.post.text for i in svc.feed(u).items] for u in users}

    steps = []

    def step(name, action):
        clock.advance(MIN)
        action()
        before = {"queue_depth": svc.fanout.queue.depth(), "feeds": view(),
                  "cached_entries": {u: svc.fanout.cache.length(u) for u in users}}
        tasks = svc.drain()
        after = {"tasks_applied": tasks, "feeds": view(),
                 "cached_entries": {u: svc.fanout.cache.length(u) for u in users}}
        steps.append({"step": name, "before_drain": before, "after_drain": after})

    posts = {}
    step("ana publishes p1", lambda: posts.setdefault("p1", svc.publish("ana", "p1")))
    step("dee follows ana", lambda: svc.follow("dee", "ana"))
    step("bo unfollows ana", lambda: svc.unfollow("bo", "ana"))
    step("ana deletes p1", lambda: svc.delete_post(posts["p1"].post_id, "ana"))
    return {"users": list(users), "steps": steps}


def load_simulation():
    """``make load-test`` part 1: push vs pull vs hybrid, operating the hybrid, slow features."""
    return run_all()


#: name -> function; one golden file per entry.
SCENARIOS = {
    "fanout_costs": fanout_costs,
    "hybrid_threshold_sweep": hybrid_threshold_sweep,
    "hybrid_script": hybrid_script,
    "ranking_example": ranking_example,
    "pagination_script": pagination_script,
    "consistency_window": consistency_window,
    "load_simulation": load_simulation,
}

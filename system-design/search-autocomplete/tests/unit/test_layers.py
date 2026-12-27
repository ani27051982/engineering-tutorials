"""Unit tests for the layers around the index: trending, user history, edge cache, client policy.

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete.client import NO_POLICY, ClientPolicy, ClientStats, requests_for_session
from autocomplete.clock import FakeClock
from autocomplete.edge import EdgeCache, cache_control, edge_ttl_ms
from autocomplete.personalize import UserHistory, blend_history
from autocomplete.safety import Blocklist
from autocomplete.trending import TrendingLayer, blend_trending

pytestmark = pytest.mark.unit

MIN = 60_000


def layer(clock, **kw):
    t = TrendingLayer(clock, bucket_ms=MIN, window_buckets=5, min_users=3, **kw)
    t.set_baseline({"weather": 900, "news": 100})
    return t


def test_trending_counts_distinct_users_in_closed_buckets_only():
    clock = FakeClock(0)
    t = layer(clock)
    for u in ("a", "b", "c"):
        t.record("Solar Eclipse", u)
    for _ in range(50):
        t.record("buy followers", "bot")  # one account, many searches
    assert t.trending() == []  # the minute is still open
    clock.advance(MIN)
    rows = t.trending()
    assert [(r["query"], r["users"]) for r in rows] == [("solar eclipse", 3)]
    assert t.top("sol") == [("solar eclipse", rows[0]["score"])] and t.top("buy") == []


def test_trending_needs_a_lift_over_the_baseline():
    clock = FakeClock(0)
    t = layer(clock)
    for i in range(9):
        t.record("weather", f"w{i}")  # 9 of 12 users: 75% of the window, 90% of the index
    for i in range(3):
        t.record("news", f"n{i}")  # 25% of the window, 10% of the index: 2.5x, below 3x
    clock.advance(MIN)
    assert t.trending() == []
    for i in range(3, 9):
        t.record("news", f"n{i}")
    clock.advance(MIN)
    news = {r["query"]: r for r in t.trending()}["news"]
    assert news["users"] == 9 and news["lift_x100"] >= 300


def test_trending_forgets_old_buckets_and_respects_the_blocklist():
    clock = FakeClock(0)
    bl = Blocklist()
    t = layer(clock, blocklist=bl)
    for u in "abc":
        t.record("eclipse", u)
    clock.advance(MIN)
    assert len(t.trending()) == 1
    bl.add("eclipse")
    assert t.trending() == []  # a blocklist change rebuilds the trending trie at once
    assert t.record("eclipse", "d") is None and t.rejected == 1
    bl.remove("eclipse")
    clock.advance(5 * MIN)
    assert t.trending() == []  # the bucket left the 5-minute window


def test_blend_trending_caps_trending_only_entries():
    rows = [{"query": "news", "score": 100, "fuzzy": False, "matched_prefix": "n", "source": "index"}]
    trending = [("nasa launch", 500), ("nba trade", 400), ("news", 50), ("nfl draft", 300)]
    out = blend_trending(rows, trending, k=5, slots=2, prefix="n")
    assert [(r["query"], r["source"]) for r in out] == [("nasa launch", "trending"), ("nba trade", "trending"),
                                                        ("news", "index")]
    assert blend_trending(rows, [("news", 700)], 5, 0)[0]["source"] == "trending"  # a boost, not a new entry


def test_history_comes_first_within_the_budget_and_decays():
    clock = FakeClock(0)
    h = UserHistory(clock, max_per_user=3, half_life_ms=1_000)
    h.record("ana", "Weather Radar")
    h.record("ana", "weather radar")
    h.record("ana", "web design")
    assert h.matches("ana", "we", 5) == [("web design", 1000), ("weather radar", 2000)]  # the latest search first
    clock.advance(1_000)
    assert h.matches("ana", "we", 5) == [("web design", 500), ("weather radar", 1000)]
    assert h.matches("bo", "we", 5) == []
    rows = [{"query": "weather", "score": 900, "fuzzy": False, "matched_prefix": "we", "source": "index"},
            {"query": "weather radar", "score": 800, "fuzzy": False, "matched_prefix": "we", "source": "index"}]
    h.record("ana", "weather radar")
    out = blend_history(rows, h.matches("ana", "we", 5), k=3, budget=1, prefix="we")
    assert [(r["query"], r["source"], r["score"]) for r in out] == [
        ("weather radar", "history", 800), ("weather", "index", 900)]
    for q in ("a1", "a2", "a3"):
        h.record("ana", q)
    assert h.matches("ana", "we", 5) == []  # only the 3 most recent searches are kept
    assert h.forget("ana") and not h.forget("ana")


def test_the_latest_search_always_has_the_first_history_slot():
    h = UserHistory(FakeClock(0))
    for q in ("weather radar", "weather radar", "web design", "web design", "wedding dress"):
        h.record("ana", q)
    assert [q for q, _ in h.matches("ana", "we", 2)] == ["wedding dress", "weather radar"]


def test_history_is_bounded_in_users_and_forgets_idle_ones():
    clock = FakeClock(0)
    h = UserHistory(clock, half_life_ms=1_000, max_users=3)
    for u in ("a", "b", "c"):
        h.record(u, "weather")
    h.record("a", "news")  # "b" is now the user who has been quiet for the longest time
    h.record("d", "weather")
    assert len(h) == 3 and h.matches("b", "", 5) == [] and len(h.matches("a", "", 5)) == 2
    clock.advance(10_000)  # ten half-lives: one old search weighs nothing
    h.record("e", "weather")
    assert len(h) == 1 and h.matches("a", "", 5) == []
    with pytest.raises(ValueError):
        UserHistory(clock, max_users=0)


def test_edge_ttl_by_prefix_length_and_private_answers():
    assert [edge_ttl_ms(p) for p in ("", "w", "we", "wea", "weat")] == [0, 300_000, 120_000, 60_000, 0]
    assert cache_control("we") == "public, max-age=120"
    assert cache_control("weat") == "public, max-age=0"
    assert cache_control("we", personalized=True) == "private, max-age=0"
    assert edge_ttl_ms("we", personalized=True) == 0
    assert cache_control("we", storable=False) == cache_control("we", True, storable=False) == "no-store"


def test_edge_cache_expires_evicts_and_purges():
    clock = FakeClock(0)
    c = EdgeCache(clock, capacity=2)
    assert c.put("a", 1, 100) and not c.put("x", 9, 0)
    c.put("b", 2, 100)
    assert c.get("a") == 1
    c.put("c", 3, 100)  # "b" is least recently used
    assert c.get("b") is None and c.stats.evictions == 1
    clock.advance(100)
    assert c.get("a") is None and c.stats.expired == 1
    c.put("d", 4, 100)
    c.put("e", 5, 100)
    assert c.purge_where(lambda k, v: v == 4) == 1 and len(c) == 1
    assert c.clear() == 1 and c.stats.purged == 2
    assert c.stats.hit_ratio() == pytest.approx(1 / 3)


def test_edge_cache_refuses_a_value_that_is_older_than_a_purge():
    c = EdgeCache(FakeClock(0))
    before = c.generation
    assert c.put("a", 1, 100, before)
    c.purge_where(lambda k, v: False)
    assert not c.put("a", 2, 100, before) and c.get("a") == 1
    before = c.generation
    c.clear()
    assert not c.put("a", 2, 100, before) and c.put("a", 3, 100, c.generation) and c.get("a") == 3


def test_the_baseline_is_copied_before_the_lock_that_keystrokes_need():
    t = layer(FakeClock(0))
    held = []

    class Scores(dict):
        def values(self):
            held.append(t._lock.locked())
            return super().values()

    t.set_baseline(Scores(weather=5))
    assert held == [False] and t._baseline_total == 5


def session(text, gaps):
    t, out = 0, []
    for i, g in enumerate(gaps):
        t += g
        out.append((t, text[: i + 1]))
    return out


def test_debounce_sends_only_after_a_pause():
    s = session("weather", [0, 50, 50, 300, 50, 50, 50])
    assert requests_for_session(s, NO_POLICY) == s
    stats = ClientStats()
    got = requests_for_session(s, ClientPolicy(debounce_ms=150), stats)
    assert got == [(100 + 150, "wea"), (550 + 150, "weather")]
    assert (stats.keystrokes, stats.sent, stats.debounced) == (7, 2, 5)


def test_min_length_browser_cache_and_dead_prefixes():
    s = [(0, "w"), (1_000, "we"), (2_000, "w"), (3_000, "we")]  # typed, deleted, typed again
    stats = ClientStats()
    assert requests_for_session(s, ClientPolicy(debounce_ms=0, min_length=2), stats) == [(1_000, "we")]
    assert (stats.too_short, stats.browser_hits) == (2, 1)
    typo = session("xqzzy", [0, 300, 300, 300, 300])
    empty = lambda text: text.startswith("xqz")  # noqa: E731 - the server answered nothing for "xqz"
    stats = ClientStats()
    got = requests_for_session(typo, ClientPolicy(debounce_ms=0), stats, came_back_empty=empty)
    assert [p for _, p in got] == ["x", "xq", "xqz"] and stats.dead_skipped == 2
    with pytest.raises(ValueError):
        ClientPolicy(min_length=0)

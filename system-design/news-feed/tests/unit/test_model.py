"""Unit tests for the shared model: posts, timelines and the follow graph.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import FakeClock, FollowGraph, PostStore, SequentialIds, SystemClock
from newsfeed.model import MAX_TEXT_LENGTH, MAX_USER_LENGTH

pytestmark = pytest.mark.unit


def make_store():
    clock = FakeClock(1_000)
    return PostStore(clock, SequentialIds()), clock


def test_publish_assigns_increasing_ids_and_clock_time():
    store, clock = make_store()
    a = store.publish("ana", "hello")
    clock.advance(5)
    b = store.publish("ana", "again")
    assert (a.post_id, a.created_at) == (1, 1_000)
    assert (b.post_id, b.created_at) == (2, 1_005)
    assert store.get(2) is b and store.get(99) is None
    assert len(store) == 2


def test_recent_is_newest_first_limited_and_cut_at_as_of():
    store, clock = make_store()
    for i in range(5):
        store.publish("ana", f"p{i}")
        clock.advance(10)
    assert [p.text for p in store.recent("ana", 3)] == ["p4", "p3", "p2"]
    assert [p.text for p in store.recent("ana", 10, as_of=1_020)] == ["p2", "p1", "p0"]
    assert store.recent("ana", 10, as_of=999) == []
    assert store.recent("nobody", 10) == []
    assert store.timeline_length("ana") == 5


@pytest.mark.parametrize("author,text", [("", "x"), ("a/b", "x"), ("ana", ""), ("ana", "   "),
                                         ("ana", "x" * (MAX_TEXT_LENGTH + 1)), (None, "x")])
def test_publish_rejects_bad_input(author, text):
    store, _ = make_store()
    with pytest.raises(ValueError):
        store.publish(author, text)


def test_follow_graph_is_indexed_both_ways_and_ordered():
    g = FollowGraph()
    assert g.follow("bo", "ana") is True
    assert g.follow("cy", "ana") is True
    assert g.follow("bo", "ana") is False
    assert g.followers("ana") == ["bo", "cy"]
    assert g.following("bo") == ["ana"]
    assert g.follower_count("ana") == 2 and g.is_following("cy", "ana")
    assert g.unfollow("bo", "ana") is True
    assert g.unfollow("bo", "ana") is False
    assert g.followers("ana") == ["cy"]
    assert sorted(g.users()) == ["ana", "bo", "cy"]


def test_cannot_follow_yourself():
    with pytest.raises(ValueError):
        FollowGraph().follow("ana", "ana")


def test_fake_clock_refuses_to_go_backwards():
    with pytest.raises(ValueError):
        FakeClock().advance(-1)


@pytest.mark.parametrize("name", ["\ud800", "x" * (MAX_USER_LENGTH + 1), 7, None, "", "a/b"])
def test_names_that_cannot_be_stored_are_refused_everywhere_and_leave_nothing_behind(name):
    store, _ = make_store()
    with pytest.raises(ValueError):
        store.publish(name, "x")
    with pytest.raises(ValueError):
        FollowGraph().follow("bo", name)
    assert len(store) == 0


def test_text_with_half_a_surrogate_pair_is_refused():
    store, _ = make_store()
    with pytest.raises(ValueError, match="Unicode"):
        store.publish("ana", "\ud83d")
    assert store.publish("ana", "\U0001f600").text == "\U0001f600"


def test_system_clock_stands_still_while_the_wall_clock_is_behind(monkeypatch):
    wall = [5_000]
    monkeypatch.setattr("newsfeed.clock.time.time_ns", lambda: wall[0] * 1_000_000)
    clock = SystemClock()
    assert clock.now_ms() == 5_000
    wall[0] = 4_000  # NTP steps the clock back by one second
    assert clock.now_ms() == 5_000
    wall[0] = 5_001
    assert clock.now_ms() == 5_001

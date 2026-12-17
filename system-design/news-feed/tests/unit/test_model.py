"""Unit tests for the shared model: posts, timelines and the follow graph.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import FakeClock, FollowGraph, PostStore, SequentialIds
from newsfeed.model import MAX_TEXT_LENGTH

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

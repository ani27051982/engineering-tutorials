"""Unit tests for example 4, ranking by recency and affinity.

Author: Animesh Kumar Dubey
"""

import pytest

from newsfeed import AffinityStore, FeedRanker, Post

pytestmark = pytest.mark.unit

MIN = 60_000


def test_score_is_recency_plus_weighted_affinity():
    aff = AffinityStore()
    aff.record("bo", "ana", 3)
    ranker = FeedRanker(aff, affinity_weight=60, horizon_minutes=1_440)
    post = Post(1, "ana", "t", created_at=0)
    scored = ranker.score("bo", post, as_of=90 * MIN)
    assert (scored.recency, scored.affinity, scored.score) == (1_350, 3, 1_350 + 180)


def test_age_rounds_down_to_whole_minutes():
    ranker = FeedRanker()
    post = Post(1, "ana", "t", created_at=0)
    assert ranker.score("bo", post, as_of=MIN - 1).recency == 1_440
    assert ranker.score("bo", post, as_of=MIN).recency == 1_439


def test_old_posts_score_zero_recency_never_negative():
    ranker = FeedRanker()
    post = Post(1, "ana", "t", created_at=0)
    assert ranker.score("bo", post, as_of=10 * 1_440 * MIN).score == 0


def test_affinity_is_capped():
    aff = AffinityStore()
    aff.record("bo", "ana", 50)
    ranker = FeedRanker(aff, max_affinity=10)
    assert ranker.score("bo", Post(1, "ana", "t", 0), 0).affinity == 10


def test_close_friend_beats_newer_stranger():
    aff = AffinityStore()
    aff.record("bo", "friend", 2)  # worth 2 hours of freshness
    ranker = FeedRanker(aff)
    friend = Post(1, "friend", "t", created_at=0)
    stranger = Post(2, "stranger", "t", created_at=90 * MIN)
    ranked = ranker.rank("bo", [stranger, friend], as_of=100 * MIN)
    assert [r.post.author for r in ranked] == ["friend", "stranger"]


def test_ties_break_by_newer_post_id():
    ranker = FeedRanker()
    posts = [Post(i, "ana", "t", created_at=0) for i in (3, 9, 5)]
    assert [r.post.post_id for r in ranker.rank("bo", posts, as_of=0)] == [9, 5, 3]


def test_record_rejects_non_positive_weight():
    with pytest.raises(ValueError):
        AffinityStore().record("bo", "ana", 0)


@pytest.mark.parametrize("kwargs", [{"affinity_weight": -1}, {"horizon_minutes": 0}, {"max_affinity": -1}])
def test_ranker_rejects_bad_parameters(kwargs):
    with pytest.raises(ValueError):
        FeedRanker(**kwargs)

"""Integration tests for redis/vectorsearch against the real server: index, KNN, hybrid and range queries.

Author: Animesh Kumar Dubey
"""

import os

import pytest
import redis

from conftest import DATABASES_DIR, load_lesson, require

pytestmark = pytest.mark.integration

lesson = load_lesson(DATABASES_DIR / "redis" / "vectorsearch" / "vectorsearch.py")


@pytest.fixture
def r():
    require("redis")
    client = redis.Redis.from_url(os.environ.get("REDIS_URL", lesson.DEFAULT_URL), decode_responses=True)
    lesson.reset(client)
    yield client
    lesson.reset(client)
    client.close()


@pytest.fixture
def idx(r):
    lesson.create_index(r)
    for movie in lesson.MOVIES:
        lesson.add_movie(r, *movie)
    return r


def test_all_movies_indexed(idx):
    info = lesson.index_info(idx)
    assert info == {"num_docs": len(lesson.MOVIES), "hash_indexing_failures": 0, "percent_indexed": 1.0}


def test_knn_matches_numpy(idx):
    q = [1, 0, 0, 0]
    got = lesson.search(idx, lesson.knn_query(3), q)
    expected = sorted((round(lesson.cosine_distance(q, m[4]), 3), m[1]) for m in lesson.MOVIES)[:3]
    assert [(t, s) for s, t in expected] == got


def test_hybrid_filter_only_returns_matching_genre(idx):
    got = lesson.search(idx, lesson.knn_query(5, "@genre:{romance}"), [1, 0, 0, 0])
    romance = {m[1] for m in lesson.MOVIES if m[2] == "romance"}
    assert {t for t, _ in got} == romance


def test_numeric_and_tag_filter(idx):
    got = lesson.search(idx, lesson.knn_query(3, "@genre:{scifi|comedy} @year:[2014 +inf]"), [0, 0, 1, 0])
    assert [t for t, _ in got] == ["Space Cops", "Moon Colony"]


def test_range_query(idx):
    assert lesson.search(idx, lesson.range_query(0.1), [0, 0, 0, 1]) == [("Laugh Track", 0.027)]


def test_flat_equals_hnsw_on_small_data(idx):
    lesson.create_index(idx, lesson.FLAT_INDEX, "FLAT")
    for v in ([1, 0, 0, 0], [0, 1, 0, 0], [0.3, 0.3, 0.3, 0.3]):
        assert lesson.search(idx, lesson.knn_query(5), v) == lesson.search(idx, lesson.knn_query(5), v, index=lesson.FLAT_INDEX)


def test_new_hash_is_indexed_on_write(idx):
    lesson.add_movie(idx, 50, "Pure Space", "scifi", 2024, [1, 0, 0, 0])
    assert lesson.search(idx, lesson.knn_query(1), [1, 0, 0, 0]) == [("Pure Space", 0.0)]


def test_wrong_dimension_counts_as_failure(idx):
    idx.hset(lesson.key("movie", 98), mapping={"title": "x", "embedding": b"\x00" * 12})
    info = lesson.index_info(idx)
    assert info["hash_indexing_failures"] == 1 and info["num_docs"] == len(lesson.MOVIES)


def test_create_twice_fails_and_drop_is_idempotent(idx):
    with pytest.raises(redis.ResponseError):
        lesson.create_index(idx)
    assert lesson.drop_index(idx, lesson.INDEX) is True
    assert lesson.drop_index(idx, lesson.INDEX) is False
    assert idx.exists(lesson.key("movie", 1)) == 1  # DROPINDEX without DD keeps the hashes

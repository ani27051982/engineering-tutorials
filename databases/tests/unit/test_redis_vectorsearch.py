"""Unit tests for redis/vectorsearch: vector bytes, query text, cosine distance.

Author: Animesh Kumar Dubey
"""

import numpy as np
import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "redis" / "vectorsearch" / "vectorsearch.py")


def test_vector_bytes_are_little_endian_float32():
    data = lesson.to_bytes([1, 0, 0, 0.5])
    assert len(data) == 4 * lesson.DIM
    assert data[:4] == b"\x00\x00\x80\x3f"  # 1.0f, little endian
    assert lesson.from_bytes(data) == [1.0, 0.0, 0.0, 0.5]


def test_wrong_dimension_is_rejected():
    with pytest.raises(ValueError, match="expected 4"):
        lesson.to_bytes([1, 2, 3])


def test_knn_query_text():
    q = lesson.knn_query(3)
    assert q.query_string() == "*=>[KNN 3 @embedding $vec AS score]"
    assert "DIALECT" in q.get_args() and 2 in q.get_args()
    assert lesson.knn_query(2, "@genre:{romance}").query_string() == "(@genre:{romance})=>[KNN 2 @embedding $vec AS score]"


def test_range_query_text():
    assert lesson.range_query(0.1).query_string() == "@embedding:[VECTOR_RANGE 0.1 $vec]=>{$YIELD_DISTANCE_AS: score}"


def test_cosine_distance():
    assert lesson.cosine_distance([1, 0], [1, 0]) == pytest.approx(0)
    assert lesson.cosine_distance([1, 0], [0, 1]) == pytest.approx(1)
    assert lesson.cosine_distance([1, 0], [-1, 0]) == pytest.approx(2)
    assert lesson.cosine_distance([1, 1], [2, 2]) == pytest.approx(0)  # length does not matter


def test_index_names_and_prefix_follow_the_convention():
    assert lesson.INDEX == "t_vectorsearch_idx" and lesson.FLAT_INDEX.startswith("t_vectorsearch_")
    assert lesson.PREFIX == "t:vectorsearch:"
    assert all(len(m[4]) == lesson.DIM for m in lesson.MOVIES)
    assert len({m[0] for m in lesson.MOVIES}) == len(lesson.MOVIES)


def test_schema_has_a_cosine_float32_vector():
    vector = lesson.schema("FLAT")[-1]
    args = [str(a) for a in vector.args]
    assert "FLAT" in args and "FLOAT32" in args and "COSINE" in args
    assert np.float32(1).nbytes == 4

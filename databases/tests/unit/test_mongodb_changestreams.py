"""Unit tests for mongodb/changestreams: event formatting, reading with a fake stream, cosine.

Author: Animesh Kumar Dubey
"""

import pytest

from conftest import DATABASES_DIR, load_lesson

pytestmark = pytest.mark.unit

lesson = load_lesson(DATABASES_DIR / "mongodb" / "changestreams" / "changestreams.py")


class FakeStream:
    """Returns None (nothing yet) a few times, then the queued events."""

    def __init__(self, events, idle=2):
        self.events, self.idle = list(events), idle

    def try_next(self):
        if self.idle:
            self.idle -= 1
            return None
        return self.events.pop(0) if self.events else None


def test_read_events_reads_exactly_n():
    stream = FakeStream([{"n": 1}, {"n": 2}, {"n": 3}])
    assert lesson.read_events(stream, 2, timeout=1) == [{"n": 1}, {"n": 2}]
    assert stream.events == [{"n": 3}]


def test_read_events_times_out():
    with pytest.raises(TimeoutError):
        lesson.read_events(FakeStream([]), 1, timeout=0.05)


def test_describe_leaves_out_tokens_and_times():
    event = {
        "_id": {"_data": "8263..."},
        "operationType": "update",
        "clusterTime": "ts",
        "ns": {"db": "d", "coll": "orders"},
        "documentKey": {"_id": 7},
        "updateDescription": {"updatedFields": {"status": "shipped"}, "removedFields": []},
        "fullDocument": None,
    }
    assert lesson.describe(event) == "update | orders _id=7 | set={'status': 'shipped'} | full=None"
    insert = {"operationType": "insert", "ns": {"coll": "o"}, "documentKey": {"_id": 1}, "fullDocument": {"_id": 1}}
    assert lesson.describe(insert) == "insert | o _id=1 | full={'_id': 1}"


def test_filters():
    assert lesson.operation_filter(["insert"]) == [{"$match": {"operationType": {"$in": ["insert"]}}}]
    ors = lesson.big_order_filter(500)[0]["$match"]["$or"]
    assert {"fullDocument.total": {"$gte": 500}} in ors


def test_cosine():
    assert lesson.cosine([1, 0], [1, 0]) == pytest.approx(1)
    assert lesson.cosine([1, 0], [0, 1]) == pytest.approx(0)
    assert lesson.cosine([1, 1], [2, 2]) == pytest.approx(1)  # length does not matter


def test_cosine_expression_folds_the_query_norm_in():
    expr = lesson.cosine_expression("embedding", [3.0, 4.0])
    assert expr["$divide"][1]["$multiply"][1] == 5.0
    assert expr["$divide"][0]["$reduce"]["input"] == {"$zip": {"inputs": ["$embedding", {"$literal": [3.0, 4.0]}]}}


def test_vector_search_stage_syntax():
    stage = lesson.vector_search_stage([0.1, 0.2], 3, "Home")["$vectorSearch"]
    assert stage["limit"] == 3 and stage["numCandidates"] >= stage["limit"]
    assert stage["filter"] == {"category": "Home"}
    assert "filter" not in lesson.vector_search_stage([0.1], 1)["$vectorSearch"]


def test_similar_products_filters_before_scoring():
    pipeline = lesson.similar_products([1, 0, 0, 0], 2, "Books")
    assert pipeline[0] == {"$match": {"category": "Books"}}
    assert pipeline[2] == {"$sort": {"score": -1, "_id": 1}}

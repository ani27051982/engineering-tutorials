"""Unit tests of the trace window and the diagnosis.

Author: Animesh Kumar Dubey
"""

import pytest

from cachecheck import Tracer, diagnose
from cachecheck.tracing import CAUSES

pytestmark = pytest.mark.unit


def test_only_changes_inside_the_window_of_a_write_are_kept():
    tracer = Tracer(window_ms=1_000)
    tracer.record(0, "x", "r1", "set", 1)  # never written: not risky
    tracer.open_window("x", 100)
    tracer.record(1_100, "x", "r1", "set", 2)
    tracer.record(1_101, "x", "r1", "set", 2)
    tracer.record(200, "y", "r1", "set", 1)
    assert [(r["key"], r["at_ms"]) for r in tracer.records("x")] == [("x", 1_100)]
    assert (tracer.offered, tracer.kept, len(tracer)) == (4, 1, 1) and tracer.records("y") == []


def test_a_second_write_opens_the_window_again():
    tracer = Tracer(window_ms=1_000)
    tracer.open_window("x", 0)
    tracer.open_window("y", 600)
    tracer.open_window("x", 900)
    tracer.record(1_800, "x", "r1", "set", 2)
    assert tracer.kept == 1


def test_old_records_and_old_windows_are_dropped():
    tracer = Tracer(window_ms=1_000, keep_ms=5_000)
    for at, key in ((0, "x"), (10, "x"), (20, "y")):
        tracer.open_window(key, at)
        tracer.record(at, key, "database", "commit", 1)
    tracer.open_window("z", 5_005)
    assert len(tracer.records("x")) == 1 and len(tracer) == 2
    tracer.open_window("z", 9_000)
    assert len(tracer) == 0 and tracer.records("x") == [] and not tracer._by_key


def record(where, action, version, **details):
    return {"at_ms": 0, "key": "x", "where": where, "action": action, "version": version, **details}


COMMIT = record("database", "commit", 10, digest="new")
SENT = record("relay", "sent", 10, to=["r1", "r2"])
RECEIVED = record("r1", "received", 10)


@pytest.mark.parametrize(("records", "cause"), [
    ([], "no_trace"),
    ([record("database", "commit", 9, digest="old")], "no_trace"),
    ([COMMIT, record("relay", "sent", 10, to=["r2"])], "replica_skipped"),
    ([COMMIT, SENT], "delivery_late"),
    ([COMMIT, SENT, record("r2", "received", 10)], "delivery_late"),
    ([COMMIT, SENT, RECEIVED], "lost_delete"),
    ([COMMIT, SENT, record("r1", "set", 9, digest="old"), RECEIVED], "lost_delete"),
    ([COMMIT, SENT, RECEIVED, record("r1", "kept", 10, held=9)], "wrong_compare"),
    ([COMMIT, SENT, RECEIVED, record("r1", "set", 9, digest="old")], "stale_fill"),
    ([COMMIT, SENT, RECEIVED, record("r1", "removed", 10, held=9), record("r1", "set", 9, digest="old")], "stale_fill"),
    ([COMMIT, SENT, RECEIVED, record("r1", "set", 10, digest="old")], "torn_fill"),
    ([COMMIT, record("r1", "set", 10, digest="old"), SENT, RECEIVED, record("r1", "kept", 10, held=10)], "torn_fill"),
    ([COMMIT, SENT, RECEIVED, record("r1", "removed", 10, held=9)], "unexplained"),
])
def test_diagnosis(records, cause):
    assert diagnose(records, "r1", 10) == cause and CAUSES[cause]


def test_a_delete_the_replica_has_processed_without_a_record_came_after_the_window():
    assert diagnose([COMMIT, SENT], "r1", 10, processed=True) == "outside_window" and CAUSES["outside_window"]
    assert diagnose([COMMIT, SENT, RECEIVED], "r1", 10, processed=True) == "lost_delete"
    assert diagnose([COMMIT, record("relay", "sent", 10, to=["r2"])], "r1", 10, processed=True) == "replica_skipped"

"""Unit tests for the TSDB head: appends, late and repeated samples, limits, blocks, the index, memory.

Author: Animesh Kumar Dubey
"""

import pytest

from stores.gorilla import XORChunk
from stores.tsdb import (BLOCK_MS, MAX_LABEL_VALUE, TSDB, Matcher, MemoryModel, Postings, QueryLimitError, make_labels,
                         metric_name, series_key)

pytestmark = pytest.mark.unit

MIN = 60_000
HOUR = 60 * MIN


def L(name="m", **labels):
    return make_labels({"__name__": name, **labels})


def test_labels_are_validated_and_sorted():
    assert L("up", job="a", instance="x") == (("__name__", "up"), ("instance", "x"), ("job", "a"))
    assert series_key(L("up", job="a")) == 'up{job="a"}' and metric_name(L("up")) == "up"
    assert L(a="x" * MAX_LABEL_VALUE)
    for bad in ({"job": "a"}, {"__name__": "1bad"}, {"__name__": "m", "bad-name": "x"}, {"__name__": "m", "a": ""},
                {"__name__": "m\n"}, {"__name__": "m", "a\n": "x"}, {"__name__": "m", "a": "x" * (MAX_LABEL_VALUE + 1)}):
        with pytest.raises(ValueError):
            make_labels(bad)


def test_in_order_appends_and_select():
    db = TSDB()
    for i in range(300):
        assert db.append(L(job="a"), i * 10_000, float(i)) == "ok"
    out, cost = db.select([Matcher("__name__", "=", "m")], 1_000_000, 1_500_000)
    assert [t for t, _ in out[0][1]] == list(range(1_000_000, 1_500_001, 10_000))
    assert cost.series == 1 and cost.samples == 51 and cost.chunks >= 1


def test_head_chunks_hold_120_samples_and_never_span_a_block_boundary():
    db = TSDB()
    for i in range(1_000):
        db.append(L(), i * 10_000, 1.0)
    s = next(iter(db.series.values()))
    for c in [*s.chunks, s.head]:
        assert c.count <= 120 and c.min_t // BLOCK_MS == c.max_t // BLOCK_MS


def test_duplicate_is_idempotent_and_conflict_is_refused():
    db = TSDB()
    for i in range(10):
        db.append(L(), i * 1000, float(i))
    assert db.append(L(), 5000, 5.0) == "duplicate"
    assert db.append(L(), 5000, 6.0) == "duplicate_conflict"
    assert db.stats.duplicates == 1 and db.stats.rejected["duplicate_conflict"] == 1


def test_out_of_order_window():
    """Inside the window a late sample is accepted (and merged in order), outside it is refused."""
    db = TSDB(ooo_window_ms=10 * MIN)
    for i in range(0, 60):
        if i != 50:
            db.append(L(), i * MIN, float(i))
    assert db.append(L(), 50 * MIN, 50.0) == "out_of_order"
    assert db.append(L(), 50 * MIN + 1, 50.5) == "out_of_order"
    assert db.append(L(), 40 * MIN + 1, 1.0) == "out_of_bounds"  # 19 min older than the newest sample
    out, _ = db.select([Matcher("__name__", "=", "m")], 0, 60 * MIN)
    ts = [t for t, _ in out[0][1]]
    assert ts == sorted(ts) and 50 * MIN in ts and 50 * MIN + 1 in ts
    assert db.stats.out_of_order == 2


def test_without_an_ooo_window_late_samples_are_refused():
    db = TSDB(ooo_window_ms=0)
    for i in range(10):
        db.append(L(), i * MIN + (MIN if i >= 5 else 0), float(i))
    assert db.append(L(), 5 * MIN, 1.0) == "out_of_bounds"


def test_a_new_series_cannot_start_far_behind_the_head():
    """Newest sample at 3:54, the window from 2:00 is still open: only the one hour rule can refuse 2:06."""
    db = TSDB(ooo_window_ms=10 * MIN)
    newest = 3 * HOUR + 54 * MIN
    db.append(L(job="a"), newest, 1.0)
    assert db.head_min_block == 2 * HOUR
    assert db.append(L(job="b"), newest - 2 * MIN, 1.0) == "ok"  # an agent back online, 2 min late
    assert db.append(L(job="c"), newest - HOUR, 1.0) == "ok"
    assert db.append(L(job="d"), 2 * HOUR + 6 * MIN, 1.0) == "out_of_bounds"


def test_a_refused_new_series_leaves_nothing_in_the_head():
    """An empty series would take a place under the series limit and show up as an active one."""
    db = TSDB(max_series_per_metric=2)
    db.append(L(job="a"), 3 * HOUR + 54 * MIN, 1.0)
    assert db.append(L(job="old"), 2 * HOUR + 6 * MIN, 1.0) == "out_of_bounds"
    assert db.active_series == 1 and db.stats.series_created == 1
    assert db.append(L(job="b"), 3 * HOUR + 54 * MIN, 1.0) == "ok"


def test_a_head_that_starts_just_after_a_block_boundary_still_takes_late_samples():
    """The first sample arrives 5 s after 4:00; what is a little older belongs to a window nobody has cut."""
    db = TSDB(ooo_window_ms=10 * MIN)
    db.append(L(job="a"), 4 * HOUR + 5_000, 1.0)
    assert db.append(L(job="b"), 4 * HOUR - 2_000, 1.0) == "ok"
    assert db.append(L(job="a"), 4 * HOUR - 2 * MIN, 1.0) == "out_of_order"
    db.append(L(job="a"), 5 * HOUR, 1.0)
    (block,) = db.compact()
    assert (block.min_t, block.samples) == (2 * HOUR, 2)


def test_a_long_gap_between_samples_makes_no_empty_blocks():
    """A first sample stamped 1970 (seconds taken for milliseconds) and then a correct one: two blocks, not 200,000."""
    db = TSDB()
    now = 1_700_000_000_000
    db.append(L(), now // 1000, 1.0)
    db.append(L(), now, 2.0)
    assert len(db.compact()) == 1 and db.append(L(job="b"), now - MIN, 1.0) == "ok"
    db.append(L(), now + 4 * HOUR, 3.0)
    assert len(db.compact()) == 1 and len(db.blocks) == 2


def test_the_clock_cuts_the_windows_of_a_shard_that_gets_no_more_samples():
    db = TSDB()
    for i in range(60):
        db.append(L(), i * MIN, 1.0)
    assert db.compact(now=HOUR) == [] and db.compact(now=3 * HOUR - 1) == []
    (block,) = db.compact(now=3 * HOUR)  # the end of the window plus one hour
    assert block.samples == 60 and db.active_series == 0 and db.head_min_block == 2 * HOUR
    assert db.compact(now=24 * HOUR) == [] and db.head_min_block == 22 * HOUR
    assert db.append(L(), 24 * HOUR, 1.0) == "ok"


def test_the_clock_does_not_cut_a_shard_that_is_being_backfilled():
    """An agent sends yesterday's samples in many batches: as long as they come, their own time counts."""
    db, now = TSDB(), 24 * HOUR
    for i in range(119):
        assert db.append(L(), i * MIN, 1.0) == "ok"
        assert db.compact(now + i * MIN) == []


def test_per_metric_series_limit_refuses_new_series_only():
    db = TSDB(max_series_per_metric=3)
    for u in range(5):
        db.append(L(user=str(u)), 0, 1.0)
    assert db.active_series == 3 and db.stats.rejected["series_limit"] == 2
    assert db.append(L(user="0"), 1000, 2.0) == "ok"  # existing series keep working
    assert db.append(L("other", user="9"), 0, 1.0) == "ok"  # another metric is not affected


def test_query_limit_is_checked_on_the_index_before_decoding():
    db = TSDB(max_query_series=5)
    for u in range(10):
        db.append(L(user=str(u)), 0, 1.0)
    with pytest.raises(QueryLimitError):
        db.select([Matcher("__name__", "=", "m")], 0, 1)
    assert db.head_series_count([Matcher("user", "=~", "[0-4]")]) == 5
    out, _ = db.select([Matcher("user", "=~", "[0-4]")], 0, 1)
    assert len(out) == 5


def test_sample_limit():
    db = TSDB(max_query_samples=50)
    for i in range(100):
        db.append(L(), i * 1000, 1.0)
    with pytest.raises(QueryLimitError):
        db.select([Matcher("__name__", "=", "m")], 0, 100_000)
    assert len(db.select([Matcher("__name__", "=", "m")], 0, 49_000)[0][0][1]) == 50


def test_the_sample_limit_stops_the_select_as_soon_as_it_is_passed(monkeypatch):
    db = TSDB(max_query_samples=50)
    for u in range(20):
        for i in range(30):
            db.append(L(user=str(u)), i * 1000, 1.0)
    decoded = []
    real = XORChunk.samples
    monkeypatch.setattr(XORChunk, "samples", lambda self: decoded.append(1) or real(self))
    with pytest.raises(QueryLimitError):
        db.select([Matcher("__name__", "=", "m")], 0, 100_000)
    assert len(decoded) == 2  # 30 samples a series: the second one passes the limit, 18 are not read


def test_blocks_are_cut_after_the_window_closes_and_churned_series_are_collected():
    db = TSDB(ooo_window_ms=10 * MIN)
    for i in range(0, 4 * 60, 1):  # 4 h at 1/min; "old" only lives in the first hour
        db.append(L(job="live"), i * MIN, float(i))
        if i < 60:
            db.append(L(job="old"), i * MIN, float(i))
    cut = db.compact()
    assert [(b.min_t, b.max_t) for b in cut] == [(0, BLOCK_MS - 1)]
    assert db.active_series == 1 and db.stats.series_removed == 1
    assert cut[0].samples == 120 + 60
    out, _ = db.select([Matcher("job", "=", "old")], 0, BLOCK_MS)
    assert len(out[0][1]) == 60  # still readable from the block
    # a sample for the cut window is now out of bounds
    assert db.append(L(job="live"), 30 * MIN + 1, 1.0) == "out_of_bounds"
    assert db.drop_blocks_before(BLOCK_MS) == 1 and db.blocks == []


def test_samples_accepted_late_land_in_the_block():
    db = TSDB(ooo_window_ms=10 * MIN)
    for i in range(0, 125):
        if i != 115:
            db.append(L(), i * MIN, float(i))
    db.append(L(), 115 * MIN, 115.0)
    for i in range(125, 200):
        db.append(L(), i * MIN, float(i))
    block = db.compact()[0]
    (_, chunks), = block.series.values()
    ts = [t for c in chunks for t, _ in c.samples()]
    assert ts == [i * MIN for i in range(120)]


def test_postings_matchers():
    p = Postings()
    rows = {1: L(job="api", status="200"), 2: L(job="api", status="500"), 3: L(job="db", status="503"), 4: L(job="db")}
    for ref, labels in rows.items():
        p.add(ref, labels)

    def sel(*ms):
        return p.select([Matcher(*m) for m in ms], lambda r: rows[r])[0]

    assert sel(("job", "=", "api")) == [1, 2]
    assert sel(("status", "=~", "5..")) == [2, 3]
    assert sel(("job", "=", "db"), ("status", "!=", "503")) == [4]
    assert sel(("status", "!~", "5..")) == [1, 4]
    assert sel(("status", "=", "")) == [4]  # absent label matches the empty string, as in PromQL
    p.remove(2, rows[2])
    assert sel(("status", "=~", "5..")) == [3] and ("status", "500") not in p.by_pair


def test_matcher_regex_is_anchored():
    assert Matcher("a", "=~", "ap").matches("ap") and not Matcher("a", "=~", "ap").matches("api")
    for op, value in (("~", "x"), ("=~", "("), ("!~", "a**")):
        with pytest.raises(ValueError):
            Matcher("a", op, value)


def test_memory_grows_with_series_not_samples():
    db = TSDB(memory=MemoryModel())
    for u in range(100):
        db.append(L(user=f"u{u}"), 0, 1.0)
    one_sample = db.memory_bytes()["total"]
    for i in range(1, 60):
        for u in range(100):
            db.append(L(user=f"u{u}"), i * 10_000, 1.0)
    sixty = db.memory_bytes()
    assert sixty["total"] < one_sample * 1.2  # 59 more samples a series cost little
    assert sixty["series"] == 100 * MemoryModel().series_struct
    assert db.head_samples() == 6_000

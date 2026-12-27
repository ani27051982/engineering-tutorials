"""Unit: the log-linear histogram, its windowed version and the comparison sketches.

Author: Animesh Kumar Dubey
"""

import random

import pytest

from latency.histogram import (
    LogLinearHistogram,
    WindowedHistogram,
    delta_since,
    ms_to_us,
    precision_bits,
    quantile_name,
)
from latency.sketches import DDSketch, ExactQuantiles, PrometheusBuckets, exact_quantile

pytestmark = pytest.mark.unit


def test_precision_bits_for_significant_digits():
    assert [precision_bits(d) for d in (1, 2, 3)] == [4, 7, 10]
    with pytest.raises(ValueError):
        precision_bits(0)


def test_buckets_tile_every_integer_without_gaps_or_overlaps():
    h = LogLinearHistogram(2, highest=1 << 20)
    expected_low = 0
    for i in range(h.buckets):
        lo, hi = h.bounds(i)
        assert lo == expected_low and hi >= lo
        assert h.index_of(lo) == i and h.index_of(hi) == i
        expected_low = hi + 1


def test_bucket_width_over_its_lower_edge_is_at_most_two_over_2_to_the_bits():
    h = LogLinearHistogram(2)
    for i in range(h.sub, h.buckets):
        lo, hi = h.bounds(i)
        assert (hi - lo + 1) / lo <= 2 / h.sub + 1e-12


def test_every_quantile_is_within_the_relative_error_of_the_exact_sample():
    rng = random.Random(1)
    h, exact = LogLinearHistogram(2), []
    for _ in range(20_000):
        v = int(rng.lognormvariate(10, 1.5)) + 1
        h.record(v)
        exact.append(v)
    exact.sort()
    for q in (0.01, 0.1, 0.5, 0.9, 0.99, 0.999, 0.9999):
        truth = exact_quantile(exact, q)
        assert abs(h.value_at_quantile(q) - truth) / truth <= h.relative_error


def test_values_below_2_to_the_bits_are_exact():
    h = LogLinearHistogram(2)
    for v in range(1, 101):
        h.record(v)
    assert h.value_at_quantile(0.5) == 50 and h.value_at_quantile(0.99) == 99


def test_min_and_max_are_exact_and_empty_histogram_answers_zero():
    h = LogLinearHistogram(2)
    assert h.value_at_quantile(0.99) == 0.0 and h.mean() == 0.0
    for v in (12_345, 999_999, 3):
        h.record(v)
    assert h.value_at_quantile(0.0) == 3 and h.value_at_quantile(1.0) == 999_999
    with pytest.raises(ValueError):
        h.value_at_quantile(1.5)


def test_memory_is_constant_whatever_the_number_of_samples():
    a, b = LogLinearHistogram(2), LogLinearHistogram(2)
    a.record(5)
    for v in range(1, 200_000, 7):
        b.record(v)
    assert a.memory_bytes == b.memory_bytes == 8 * a.buckets
    assert a.buckets == 1708  # 1 us to 1 hour with 2 significant digits


def test_values_out_of_range_are_clamped_and_counted():
    h = LogLinearHistogram(2, highest=1_000_000)
    assert h.record(5_000_000) is True
    assert h.record(-3) is True
    assert h.clamped == 2 and h.max == 1_000_000 and h.min == 0


def test_merge_equals_recording_everything_in_one_histogram():
    rng = random.Random(2)
    a, b, both = LogLinearHistogram(2), LogLinearHistogram(2), LogLinearHistogram(2)
    for i in range(5_000):
        v = int(rng.expovariate(1 / 30_000)) + 1
        (a if i % 3 else b).record(v)
        both.record(v)
    a.merge(b)
    assert list(a.counts) == list(both.counts)
    assert (a.total, a.sum, a.min, a.max) == (both.total, both.sum, both.min, both.max)


def test_merge_refuses_a_different_layout():
    with pytest.raises(ValueError):
        LogLinearHistogram(2).merge(LogLinearHistogram(3))


def test_subtract_gives_what_happened_between_two_snapshots():
    h = LogLinearHistogram(2)
    for v in range(1, 1000):
        h.record(v * 10)
    before = h.copy()
    for v in range(1, 101):
        h.record(500_000 + v)
    delta = h.subtract(before)
    assert delta.total == 100
    assert 495_000 < delta.value_at_quantile(0.5) < 505_000


def test_delta_since_detects_a_restart():
    before = LogLinearHistogram(2)
    for v in range(1, 1000):
        before.record(v)
    after_restart = LogLinearHistogram(2)
    after_restart.record(10)
    with pytest.raises(ValueError):
        after_restart.subtract(before)
    delta, reset = delta_since(after_restart, before)
    assert reset and delta.total == 1


def test_delta_since_does_not_take_another_layout_for_a_restart():
    before, now = LogLinearHistogram(3), LogLinearHistogram(2)
    now.record(10)
    with pytest.raises(ValueError):
        delta_since(now, before)


def test_record_corrected_adds_the_samples_a_stalled_generator_never_sent():
    h = LogLinearHistogram(2)
    n = h.record_corrected(100_000, 10_000)  # 100 ms answer, one request every 10 ms intended
    assert n == 10 and h.total == 10
    assert h.min == 10_000 and h.max == 100_000
    h2 = LogLinearHistogram(2)
    assert h2.record_corrected(5_000, 10_000) == 1  # faster than the interval: nothing missing


def test_count_le_never_counts_a_sample_above_the_threshold():
    h = LogLinearHistogram(2)
    for v in range(1, 300_001, 13):
        h.record(v)
    for threshold in (500, 5_000, 99_999, 250_000):
        exact = len(range(1, threshold + 1, 13))
        got = h.count_le(threshold)
        assert got <= exact
        assert exact - got <= threshold / 64 / 13 + 2  # at most one straddling bucket left out


def test_quantile_names():
    assert [quantile_name(q) for q in (0.5, 0.99, 0.999, 0.9999)] == ["p50", "p99", "p99.9", "p99.99"]


def test_ms_to_us_rounds_instead_of_truncating():
    assert ms_to_us(12.345) == 12_345 and ms_to_us(0.0005) == 1 and ms_to_us(0) == 0


def test_windowed_histogram_aligns_slots_and_merges_a_window():
    w = WindowedHistogram(interval_ms=10_000, slots=6)
    for t in range(0, 60_000, 100):
        w.record(1_000 if t < 50_000 else 900_000, t, 59_999)
    last10 = w.window(59_999, 10_000)
    assert last10.total == 100 and last10.min == 900_000
    assert w.window(59_999, 60_000).total == 600
    assert w.cumulative.total == 600


def test_windowed_histogram_late_samples_count_only_cumulatively_and_old_slots_are_pruned():
    w = WindowedHistogram(interval_ms=1_000, slots=5)
    assert w.record(10, 500, 500) == "ok"
    assert w.record(10, 9_000, 9_500) == "ok"  # slot 0 falls out of the ring
    assert w.slot(0) is None
    assert w.record(10, 1_000, 9_500) == "late"
    assert w.cumulative.total == 3 and w.window(9_500, 5_000).total == 1


def test_exact_quantile_is_nearest_rank():
    assert exact_quantile([1, 2], 0.5) == 1
    assert exact_quantile(list(range(1, 101)), 0.99) == 99
    assert exact_quantile([], 0.5) == 0.0
    e = ExactQuantiles()
    for v in (5, 1, 3):
        e.record(v)
    assert e.value_at_quantile(0.5) == 3 and e.memory_bytes == 24


def test_ddsketch_is_within_alpha_and_merges():
    rng = random.Random(3)
    a, b, exact = DDSketch(0.01), DDSketch(0.01), []
    for i in range(10_000):
        v = int(rng.lognormvariate(9, 1.2)) + 1
        (a if i % 2 else b).record(v)
        exact.append(v)
    a.merge(b)
    exact.sort()
    for q in (0.5, 0.9, 0.99, 0.999):
        truth = exact_quantile(exact, q)
        assert abs(a.value_at_quantile(q) - truth) / truth <= 0.01 + 1e-9
    with pytest.raises(ValueError):
        a.merge(DDSketch(0.02))


def test_ddsketch_collapses_low_bins_when_over_budget():
    d = DDSketch(0.01, max_bins=50)
    for v in range(1, 100_000, 37):
        d.record(v)
    assert len(d.bins) <= 50 and d.collapsed > 0
    assert d.value_at_quantile(0.99) == pytest.approx(99_000, rel=0.02)


def test_prometheus_histogram_quantile_interpolates_inside_the_bucket():
    p = PrometheusBuckets((0.1, 0.2))
    for v in (150_000,) * 10:  # every sample at 150 ms: all in the (0.1, 0.2] bucket
        p.record(v)
    assert p.value_at_quantile(0.5) == pytest.approx(150_000)  # halfway through the bucket, by chance right
    assert p.value_at_quantile(0.99) == pytest.approx(199_000)  # interpolation says 199 ms; the truth is 150 ms
    p.record(10_000_000)
    assert p.value_at_quantile(1.0) == 200_000  # the +Inf bucket answers the last finite bound

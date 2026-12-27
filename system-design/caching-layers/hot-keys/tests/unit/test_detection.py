"""Unit tests for hot-key detection: Count-Min Sketch, Space-Saving and the sliding-window detector.

Author: Animesh Kumar Dubey
"""

import math
import os
import random
import subprocess
import sys

import pytest

from hotkeys.clock import FakeClock
from hotkeys.detection import CountMinSketch, HotKeyDetector, SpaceSaving, hash_pair

pytestmark = pytest.mark.unit


def _stream(n=20_000, keys=2_000, seed=1):
    rng = random.Random(seed)
    weights = [1 / (r ** 0.9) for r in range(1, keys + 1)]
    return rng.choices([f"k{i}" for i in range(keys)], weights, k=n)


def test_hash_pair_is_stable_across_processes():
    # A fixed value: Python's hash() would change on every run and break the goldens.
    code = "from hotkeys.detection import hash_pair; print(*hash_pair('celebrity', 0))"
    for salt in ("1", "2"):  # two processes in which hash("celebrity") differs
        out = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, check=True,
                             env={**os.environ, "PYTHONHASHSEED": salt, "PYTHONPATH": os.pathsep.join(sys.path)})
        assert tuple(map(int, out.stdout.split())) == hash_pair("celebrity", 0)
    assert hash_pair("celebrity", 0) != hash_pair("celebrity", 1)
    assert hash_pair("a")[1] % 2 == 1  # the second hash is odd, so double hashing visits every column


def test_count_min_never_under_counts_and_stays_within_its_bound():
    stream = _stream()
    cms = CountMinSketch(512, 4, seed=3)
    exact = {}
    for key in stream:
        cms.add(key)
        exact[key] = exact.get(key, 0) + 1
    over = [cms.estimate(k) - v for k, v in exact.items()]
    assert min(over) >= 0
    bound = math.e / cms.width * len(stream)
    assert sum(1 for o in over if o > bound) / len(over) < math.exp(-cms.depth) * 2
    assert cms.total == len(stream) and cms.memory_bytes == 512 * 4 * 4


def test_count_min_for_error_sizes_width_and_depth():
    cms = CountMinSketch.for_error(epsilon=0.001, delta=0.01)
    assert cms.width == math.ceil(math.e / 0.001) and cms.depth == math.ceil(math.log(100))
    with pytest.raises(ValueError):
        CountMinSketch(0, 4)


def test_count_min_clear_resets_everything():
    cms = CountMinSketch(64, 2)
    cms.add("x", 5)
    cms.clear()
    assert cms.estimate("x") == 0 and cms.total == 0


def test_space_saving_monitors_every_key_above_total_over_k():
    stream = _stream(n=30_000, keys=5_000, seed=5)
    exact = {}
    ss = SpaceSaving(50)
    for key in stream:
        ss.offer(key)
        exact[key] = exact.get(key, 0) + 1
    for key, count in exact.items():
        if count > len(stream) / ss.k:
            assert key in ss.counts
    for key, count, error in ss.top():
        assert count - error <= exact.get(key, 0) <= count  # an over-estimate by at most error
        assert error <= len(stream) / ss.k


def test_space_saving_matches_brute_force_on_a_small_stream():
    ss = SpaceSaving(2)
    for key in "aabcbbd":
        ss.offer(key)
    # a a -> a:2; b -> b:1; c evicts b (1) -> c:2 (error 1); b evicts a (2, older) -> b:3 (error 2);
    # b -> b:4; d evicts c (2) -> d:3 (error 2).
    assert ss.top() == [("b", 4, 2), ("d", 3, 2)]
    assert sum(c for _, c, _ in ss.top()) == 7  # the counts always add up to the stream length


def test_space_saving_guaranteed_and_clear():
    ss = SpaceSaving(4)
    for _ in range(100):
        ss.offer("hot")
    for i in range(20):
        ss.offer(f"cold{i}")
    assert ss.guaranteed(1) == ["hot"]
    ss.clear()
    assert ss.top() == [] and ss.total == 0
    with pytest.raises(ValueError):
        SpaceSaving(0)


def _feed(det, clock, rate_per_s, ms, key="hot", step_ms=None):
    step = step_ms or 1000 / rate_per_s
    for _ in range(int(ms / step)):
        clock.advance(step)
        det.record(key)


def test_detector_flags_a_key_above_its_share_of_node_capacity():
    clock = FakeClock(0)
    det = HotKeyDetector(1_000, clock, threshold=0.2, sample_rate=1.0, window_ms=1_000)
    _feed(det, clock, 150, 1_000)  # 150/s: below 200/s
    assert det.evaluate() == ([], []) and det.hot == {}
    _feed(det, clock, 300, 1_000)
    newly, _ = det.evaluate()
    assert [h.key for h in newly] == ["hot"] and det.estimate_rate("hot") >= 200


def test_detector_hysteresis_keeps_a_key_hot_until_it_falls_below_the_cool_line():
    clock = FakeClock(0)
    det = HotKeyDetector(1_000, clock, threshold=0.2, sample_rate=1.0, cool_ratio=0.5)
    _feed(det, clock, 300, 1_000)
    det.evaluate()
    _feed(det, clock, 150, 1_000)  # between 100/s (cool line) and 200/s (hot line): stays hot
    assert det.evaluate() == ([], []) and "hot" in det.hot
    _feed(det, clock, 50, 1_000)
    assert det.evaluate()[1] == ["hot"] and det.hot == {}


def test_detector_window_slides_old_counts_out():
    clock = FakeClock(0)
    det = HotKeyDetector(1_000, clock, sample_rate=1.0, window_ms=1_000, buckets=5)
    _feed(det, clock, 1_000, 500)
    assert det.estimate_rate("hot") == pytest.approx(500, abs=2)
    clock.advance(1_200)
    assert det.estimate_rate("hot") == 0 and det.candidates() == []


def test_detector_sampling_is_seeded_and_scales_the_estimate():
    def run():
        clock = FakeClock(0)
        det = HotKeyDetector(1_000, clock, sample_rate=0.1, seed=4)
        _feed(det, clock, 2_000, 1_000)
        return det.sampled, det.estimate_rate("hot")

    (sampled, rate), again = run(), run()
    assert (sampled, rate) == again
    # At t = 1,000 ms the first 200 ms bucket has left the window and the new one is empty:
    # the window holds 800 ms of requests, so the estimate reads one bucket low (by design).
    assert 150 < sampled < 250 and rate == pytest.approx(2_000 * 0.8, rel=0.15)


def test_detector_rejects_bad_parameters():
    with pytest.raises(ValueError):
        HotKeyDetector(1_000, FakeClock(0), sample_rate=0)
    with pytest.raises(ValueError):
        HotKeyDetector(1_000, FakeClock(0), cool_ratio=1.5)


def test_detector_top_lists_candidates_by_rate():
    clock = FakeClock(0)
    det = HotKeyDetector(1_000, clock, sample_rate=1.0)
    for i in range(400):
        clock.advance(1)
        det.record("a" if i % 4 else "b")
    top = det.top(2)
    assert [k for k, _ in top] == ["a", "b"] and top[0][1] > top[1][1]
    assert det.memory_bytes > 0 and det.hot_rate == 200

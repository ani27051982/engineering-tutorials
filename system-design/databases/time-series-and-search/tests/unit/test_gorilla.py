"""Unit tests for the Gorilla (delta-of-delta + XOR) chunk encoding.

Author: Animesh Kumar Dubey
"""

import math
import random

import pytest

from stores.gorilla import (RAW_SAMPLE_BYTES, SAMPLES_PER_CHUNK, XORChunk, bits_float, chunk_from, decode,
                            encode_series, encoding_breakdown, float_bits)

pytestmark = pytest.mark.unit


def test_float_bits_round_trip():
    for v in (0.0, -0.0, 1.5, -2.25, 1e300, 5e-324, math.inf):
        assert bits_float(float_bits(v)) == v or (v == 0 and bits_float(float_bits(v)) == 0)


@pytest.mark.parametrize("seed", range(5))
def test_round_trip_is_lossless_for_any_timestamps_and_values(seed):
    rng = random.Random(seed)
    t, samples = 1_700_000_000_000, []
    for _ in range(SAMPLES_PER_CHUNK):
        t += rng.choice((1, 999, 10_000, 10_001, 9_998, 3_600_000, 2**31))
        v = rng.choice((0.0, 1.0, rng.random(), -rng.random() * 1e9, float(rng.randrange(10**6)), math.inf))
        samples.append((t, v))
    c = chunk_from(samples)
    assert c.samples() == samples
    assert decode(c._bits, c.nbits, c.count) == samples


def test_nan_survives_the_round_trip():
    c = chunk_from([(1, 1.0), (2, float("nan")), (3, 2.0)])
    out = c.samples()
    assert out[0] == (1, 1.0) and math.isnan(out[1][1]) and out[2] == (3, 2.0)


def test_regular_constant_series_costs_about_two_bits_a_sample():
    """dod 0 is one bit, an unchanged value is one bit: 720 samples of `up` fit in a few hundred bytes."""
    samples = [(i * 10_000, 1.0) for i in range(720)]
    b = encoding_breakdown(samples)
    assert b["cases"]["dod_0"] == 720 - 6 * 2  # the first two samples of each of the 6 chunks are not dods
    assert b["cases"]["value_same"] == 720 - 6
    assert b["bytes_per_sample"] < 0.5 and b["ratio"] > 30


def test_jitter_costs_bits_because_dod_stops_being_zero():
    rng = random.Random(1)
    regular = [(i * 10_000, float(i)) for i in range(720)]
    jitter = [(i * 10_000 + rng.randint(-2, 2), float(i)) for i in range(720)]
    assert encoding_breakdown(jitter)["bytes"] > encoding_breakdown(regular)["bytes"] * 1.3


def test_random_floats_compress_badly():
    rng = random.Random(2)
    b = encoding_breakdown([(i * 10_000, rng.random()) for i in range(720)])
    assert 1.5 < b["ratio"] < 3


def test_chunks_are_cut_every_120_samples_and_size_grows_monotonically():
    samples = [(i * 1000, float(i % 7)) for i in range(300)]
    chunks = encode_series(samples)
    assert [c.count for c in chunks] == [120, 120, 60]
    c = XORChunk()
    sizes = []
    for t, v in samples[:120]:
        c.append(t, v)
        sizes.append(c.size_bytes)
    assert sizes == sorted(sizes) and c.full
    assert len(c.to_bytes()) == c.size_bytes


def test_ratio_is_against_16_raw_bytes_a_sample():
    samples = [(i * 10_000, float(i)) for i in range(120)]
    b = encoding_breakdown(samples)
    assert b["ratio"] == round(RAW_SAMPLE_BYTES * 120 / b["bytes"], 2)


def test_appending_out_of_order_to_a_chunk_is_refused():
    c = XORChunk()
    c.append(10, 1.0)
    with pytest.raises(ValueError):
        c.append(5, 1.0)

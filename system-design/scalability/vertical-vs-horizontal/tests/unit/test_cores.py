"""Unit tests for the simulated many-core box: the global lock against striped locks.

Author: Animesh Kumar Dubey
"""

import pytest

from scaling.cores import CoreModel, fitted, measure, scaling_curve, slowdown, zipf_cumulative

pytestmark = pytest.mark.unit


def test_measure_is_deterministic_for_a_seed():
    assert measure(4, 1, window_ms=200) == measure(4, 1, window_ms=200)
    assert measure(4, 1, window_ms=200, seed=1) != measure(4, 1, window_ms=200, seed=2)


def test_one_core_does_not_care_about_the_lock():
    one = measure(1, 1, window_ms=300)["throughput_per_s"]
    many = measure(1, 64, window_ms=300)["throughput_per_s"]
    assert one == pytest.approx(many, rel=0.02)


def test_global_lock_curve_has_a_retrograde_region_and_striped_does_not():
    glob = scaling_curve(1)
    striped = scaling_curve(64)
    g = {r["cores"]: r["throughput_per_s"] for r in glob["rows"]}
    s = {r["cores"]: r["throughput_per_s"] for r in striped["rows"]}
    assert glob["best_cores"] == 8 and glob["retrograde_from"] == 16
    assert g[32] < g[16] < g[8]
    assert striped["retrograde_from"] is None
    assert all(s[b] > s[a] for a, b in zip(sorted(s), sorted(s)[1:]))
    assert s[32] > 4 * g[32]
    assert glob["usl"]["kappa"] > 0 and glob["usl"]["r2"] > 0.95
    assert striped["usl"]["kappa"] == 0


def test_hot_product_brings_back_some_contention_even_with_stripes():
    flash = scaling_curve(64, CoreModel(hot_share=0.3))
    assert flash["usl"]["kappa"] > 0
    assert flash["retrograde_from"] == 32


def test_slowdown_is_one_at_one_core_and_grows_with_contention():
    fit = fitted(1)
    assert slowdown(fit, 1) == pytest.approx(1.0)
    assert slowdown(fit, 16) > slowdown(fitted(64), 16) > 1.0


def test_zipf_cumulative_is_a_distribution():
    cum = zipf_cumulative(1000, 0.9)
    assert len(cum) == 1000 and cum[0] == 1.0  # cumulative weights 1/k**s, not normalised
    assert all(b > a for a, b in zip(cum, cum[1:]))
    assert cum[0] / cum[-1] > 10 / 1000  # the first product is much hotter than average

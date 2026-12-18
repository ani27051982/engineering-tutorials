"""Unit tests for Amdahl's law, the Universal Scalability Law and their least squares fits.

Author: Animesh Kumar Dubey
"""

import math

import pytest

from scaling.usl import amdahl, fit_amdahl, fit_usl, usl

pytestmark = pytest.mark.unit

CORES = [1, 2, 4, 8, 16, 32]


def test_one_core_is_lambda_and_perfect_scaling_is_linear():
    assert usl(1, 1000, 0.3, 0.01) == 1000
    assert amdahl(1, 1000, 0.3) == 1000
    assert usl(16, 1000, 0.0, 0.0) == 16_000


def test_amdahl_never_goes_down_but_usl_does():
    xs = [amdahl(n, 1000, 0.05) for n in range(1, 200)]
    assert all(b >= a for a, b in zip(xs, xs[1:]))
    assert xs[-1] < 1000 / 0.05  # the ceiling lambda / sigma
    ys = [usl(n, 1000, 0.02, 0.001) for n in range(1, 200)]
    peak = ys.index(max(ys)) + 1
    assert peak == round(math.sqrt((1 - 0.02) / 0.001))
    assert ys[-1] < ys[peak - 1]


def test_usl_fit_recovers_known_parameters_exactly():
    xs = [usl(n, 1200, 0.03, 0.002) for n in CORES]
    fit = fit_usl(CORES, xs)
    assert fit.lam == pytest.approx(1200)
    assert fit.sigma == pytest.approx(0.03, abs=1e-9)
    assert fit.kappa == pytest.approx(0.002, abs=1e-9)
    assert fit.r2 == pytest.approx(1.0)
    assert fit.peak_n == pytest.approx(math.sqrt(0.97 / 0.002))
    assert fit.ceiling == pytest.approx(fit.predict(fit.peak_n))


def test_usl_fit_falls_back_to_amdahl_when_there_is_no_coherence_cost():
    xs = [amdahl(n, 1000, 0.05) for n in CORES]
    fit = fit_usl(CORES, xs)
    assert fit.kappa == 0.0
    assert fit.sigma == pytest.approx(0.05, abs=1e-9)
    assert math.isinf(fit.peak_n)
    assert fit.ceiling == pytest.approx(1000 / 0.05)
    d = fit.as_dict()
    assert d["peak_n"] is None and d["ceiling"] == 20_000.0


def test_fits_reject_bad_input():
    with pytest.raises(ValueError):
        fit_usl([2, 4, 8], [1, 2, 3])  # no N = 1
    with pytest.raises(ValueError):
        fit_usl([1, 2], [1, 2])  # too few points
    with pytest.raises(ValueError):
        fit_amdahl([1, 2, 4], [1, 0, 3])  # zero throughput

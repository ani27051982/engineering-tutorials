"""Unit: capacity on paper, checked by hand and against the servers.

Author: Animesh Kumar Dubey
"""

import pytest

from serving import formulas
from serving.formulas import Mix
from serving.settings import LARGE, Batching
from tests.helpers import drawn, lone, send

pytestmark = pytest.mark.unit


def test_one_step_and_one_request():
    assert formulas.step(LARGE, 1_000, 30) == pytest.approx(0.020 + 0.2 + 0.030)
    assert formulas.alone(LARGE, 1_000, 100) == (pytest.approx(0.221), pytest.approx(0.221 + 99 * 0.021))
    assert formulas.alone(LARGE, 1_000, 1, piece=300, cached=100)[0] == pytest.approx(3 * 0.02 + 0.18 + 0.001)


def test_a_full_batch_against_a_server():
    loop, server = lone(Batching(step=None, most=30), LARGE)
    for n in range(30):
        send(loop, server, drawn(10, 1_000, n, largest=1_000))
    loop.run_until(1.0)
    begin = server.report() and server.count.written
    loop.run_until(21.0)
    assert (server.report() and server.count.written) - begin == pytest.approx(20 * formulas.words_per_second(LARGE, 30), rel=0.01)


def test_the_average_place_in_a_batch_is_not_the_average_request():
    alike, mixed = [(100, 0, 200)] * 2, [(100, 0, 20), (100, 0, 380)]
    assert Mix.of(alike) == Mix.naive(alike) == Mix(100, 200, 200)
    assert Mix.naive(mixed).held == 200
    assert Mix.of(mixed).held == pytest.approx((100 * 400 + (400 + 144_400) / 2) / 400)  # 281: the long one is there for longer
    assert Mix.of([(1_000, 600, 10)]).read == 400


def test_a_server_at_a_rate():
    mix = Mix(1_000, 250, 1_250)
    load = formulas.at_rate(LARGE, mix, 1.0)
    assert load.work == pytest.approx(0.45) and load.step == pytest.approx(0.020 / 0.55)
    assert load.batch == pytest.approx(250 * load.step) and load.memory == pytest.approx(load.batch * 1_250)
    assert formulas.at_rate(LARGE, mix, 2.3) is None


def test_the_highest_rate_brings_exactly_the_step_the_batch_and_the_memory_that_were_allowed():
    mix = Mix(1_000, 250, 1_250)
    found = formulas.capacity(LARGE, mix, 0.1, 40, 0.9)
    assert formulas.at_rate(LARGE, mix, found.by_words).step == pytest.approx(0.1)
    assert formulas.at_rate(LARGE, mix, found.by_batch).batch == pytest.approx(40)
    assert formulas.at_rate(LARGE, mix, found.by_memory).memory == pytest.approx(54_000)
    assert found.rate == min(found.by_words, found.by_batch, found.by_memory)
    assert formulas.capacity(LARGE, mix, 0.015, 40).rate == 0  # one empty step takes longer than that


def test_servers_and_spare_ones():
    assert formulas.servers(10, 1.5) == 7 and formulas.servers(9, 1.5) == 6
    assert formulas.servers(9, 1.5, target=0.8, spare=2) == 10
    assert formulas.spare(0.01, 240, 1.5) == 3 and formulas.spare(0.01, 240, 1.5, losses=0) == 2 and formulas.spare(0.0, 240, 1.5) == 1

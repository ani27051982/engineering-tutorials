"""Unit tests for the virtual-clock simulation (small runs; the full run is a golden file).

Author: Animesh Kumar Dubey
"""

import pytest

from sqlnosql.cost import Cost
from sqlnosql.simulation import replay, run_stream, workload

pytestmark = pytest.mark.unit


def test_workload_is_seeded_and_has_the_flash_sale():
    a, b = workload(duration_ms=2_500), workload(duration_ms=2_500)
    assert a == b and workload(seed=1, duration_ms=2_500) != a
    assert [t for t, _, _ in a] == sorted(t for t, _, _ in a)
    sale = [op for t, op, _ in a if t >= 2_000]
    assert sale.count("place_order") / len(sale) > 0.7  # mostly orders during the sale
    assert all(t < 2_500 for t, _, _ in a)


def test_more_nodes_carry_more_load():
    stream = workload(duration_ms=1_000)
    costs = run_stream("document", {}, stream)
    one, four = replay(costs, 1, duration_ms=1_000), replay(costs, 4, duration_ms=1_000)
    assert four["capacity_ops_per_s"] > 2 * one["capacity_ops_per_s"]
    assert four["error_rate"] <= one["error_rate"]
    assert replay(costs, 4, duration_ms=1_000) == four  # deterministic


def test_replay_sheds_when_a_queue_is_too_long():
    big = Cost("m", "op")
    big.trip()
    big.read("k", 10_000)  # 200 ms of work on one node
    costs = [(0.0, "op", big), (1.0, "op", big)]
    row = replay(costs, 1, duration_ms=1_000)
    assert row["errors"] == 1 and row["errors_by_op"] == {"op": 1}


def test_partition_write_limit_throttles_a_hot_key():
    costs = []
    for i in range(10):
        c = Cost("wide", "place_order")
        c.trip()
        c.write("DAY#1")
        costs.append((i * 10.0, "place_order", c))
    row = replay(costs, 4, partition_limit=5, duration_ms=1_000)
    assert row["throttled"] == 5 and row["hottest_partition"] == "DAY#1"


def test_partition_limit_is_in_write_units():
    costs = []
    for i in range(10):
        c = Cost("wide", "place_order", txn=True)  # a transactional write takes two units
        c.trip()
        c.write("DAY#1")
        costs.append((i * 10.0, "place_order", c))
    assert replay(costs, 4, partition_limit=6, duration_ms=1_000)["throttled"] == 7


def test_store_errors_are_counted_as_errors():
    stream = [(0.0, "place_order", ("u0001", [("p9999", 1)], "n1", None, None))]
    costs = run_stream("sql", {}, stream)
    assert costs[0][2] is None

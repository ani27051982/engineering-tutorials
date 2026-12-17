"""Integration: the key-movement report across mod-N and consistent hashing.

Run with ``make report`` to see the table printed (pytest ``-s``).

Author: Animesh Kumar Dubey
"""

import pytest

from sharding.report import format_table, key_movement_table

pytestmark = pytest.mark.integration


@pytest.fixture(scope="module")
def rows():
    return key_movement_table()


def test_print_key_movement_report(rows):
    table = format_table(rows)
    print("\n\nKey movement when one node is added (10,000 keys)\n" + table + "\n")
    assert table.count("\n") == len(rows) + 1


def test_mod_n_moves_almost_everything(rows):
    for row in rows:
        if row["strategy"] == "hash mod N":
            n = row["nodes_before"]
            expected = 100 * n / (n + 1)
            assert abs(row["percent_moved"] - expected) < 3, row


def test_ring_with_enough_vnodes_moves_about_one_over_n_plus_one(rows):
    for row in rows:
        if row["strategy"] == "ring, 100 vnodes":
            assert abs(row["percent_moved"] - row["ideal_percent"]) < 3, row
            assert row["imbalance"] < 1.3, row


def test_ring_always_moves_far_less_than_mod_n(rows):
    by_n = {}
    for row in rows:
        by_n.setdefault(row["nodes_before"], {})[row["strategy"]] = row["percent_moved"]
    for n, strategies in by_n.items():
        mod = strategies.pop("hash mod N")
        assert all(moved < mod / 2 for moved in strategies.values()), (n, strategies)


def test_one_vnode_per_node_is_badly_unbalanced(rows):
    one = [r["imbalance"] for r in rows if r["strategy"] == "ring, 1 vnodes"]
    many = [r["imbalance"] for r in rows if r["strategy"] == "ring, 100 vnodes"]
    assert min(one) > max(many)

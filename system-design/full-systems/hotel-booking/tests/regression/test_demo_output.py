"""Regression: the demo (``python -m hotel.demo``, run by ``make run-all``) prints the golden data.

The six worked examples are pinned as JSON in ``golden/``; this checks that the demo shows
all six sections in order and that the figures it prints are those golden figures, so the
printed walkthrough in the README cannot drift from the tested numbers.

Author: Animesh Kumar Dubey
"""

import ast
import json
from pathlib import Path

import pytest

from hotel import demo

pytestmark = pytest.mark.regression

GOLDEN_DIR = Path(__file__).parent / "golden"


def golden(name: str) -> dict:
    return json.loads((GOLDEN_DIR / f"{name}.json").read_text())


@pytest.fixture(scope="module")
def printed() -> list[str]:
    import contextlib
    import io

    buffer = io.StringIO()
    with contextlib.redirect_stdout(buffer):
        demo.main()
    return buffer.getvalue().splitlines()


def test_the_six_sections_are_printed_in_order(printed):
    headers = [line for line in printed if line[:2] in {f"{n}." for n in range(1, 10)}]
    assert [h.split(".")[0] for h in headers] == ["1", "2", "3", "4", "5", "6"]
    assert headers[0] == "1. Inventory model: one row per hotel, room type and night"
    assert headers[5] == "6. Booking flow: hold, pay, confirm, idempotency, cancellation, date changes"


def test_inventory_model_lists_every_table_and_query_plan(printed):
    g = golden("inventory_model")
    for name, table in g["tables"].items():
        assert f"   {name:<15} key ({', '.join(table['primary_key'])}); {len(table['columns'])} columns" in printed
    assert f"   indexes: {', '.join(g['indexes'])}" in printed
    assert sum(line.startswith("   CHECK total_reserved") for line in printed) == 1


def test_last_room_prints_one_row_per_strategy_under_contention(printed):
    g = golden("last_room")
    for name, run in g["two_guests_last_room"].items():
        assert any(line.startswith(f"   {name:<12} booked {run['booked']}, oversold {run['oversold']}")
                   for line in printed)
    for x in g["under_contention"]:
        row = f"   {x['strategy']:<12}{x['guests']:>7}{x['rooms_left']:>6}{x['booked']:>7}{x['oversold']:>9}"
        assert any(line.startswith(row) for line in printed), row
    rows = [line for line in printed if line.startswith(tuple(f"   {s:<12}" for s in g["two_guests_last_room"]))
            and "booked" not in line]
    assert len(rows) == len(g["under_contention"])


def test_overbooking_prints_the_curve_and_the_best_allowance(printed):
    g = golden("overbooking")
    best = g["best"]
    assert (f"   best allowance {best['allowance']}: net {best['net_cents'] / 100:,.2f}, "
            f"{best['expected_walks']} walks per night, P(any walk) {best['p_any_walk']:.1%}") in printed
    curve = [line for line in printed if line.split()[:1] in ([str(x["allowance"])] for x in g["curve"])
             and len(line.split()) == 7]
    assert len(curve) == len(g["curve"])
    for x in g["sensitivity"]:
        assert any(line.startswith(f"     no-show {x['no_show_rate']:.0%}") and line.endswith(
            f"allowance {x['best_allowance']}, walks {x['expected_walks']}") for line in printed)
    assert sum(line.startswith("     no-show ") for line in printed) == len(g["sensitivity"])


def test_search_and_channels_print_one_line_per_golden_run(printed):
    search = golden("search_cache")
    for x in search["stale_cache"]:
        assert any(line.startswith(f"   {x['name']:<26}") for line in printed)
    assert sum("reordered events" in line for line in printed) == len(search["reordered_events"])
    channels = golden("channels")
    for x in channels["runs"]:
        assert any(line.startswith(f"   {x['name']:<42}{x['confirmed']:>10}") for line in printed)


def test_booking_flow_ends_with_the_golden_audit(printed):
    g = golden("booking_flow")
    assert sum(line.startswith("   cancel on ") for line in printed) == len(g["cancellation_policy"])
    audit_line = printed[-1]
    assert audit_line.startswith("   audit: ")
    assert ast.literal_eval(audit_line.removeprefix("   audit: ")) == g["audit"]

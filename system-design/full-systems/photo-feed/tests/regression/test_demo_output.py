"""Regression: the demo (``python -m photofeed.demo``, part 1 of ``make run-all``) prints the golden data.

The six worked examples and the capacity plan are pinned as JSON in ``golden/``; this
checks that the demo prints every section in order, exits 0, and shows the golden
figures, so the walkthrough in the README cannot drift from the tested numbers.

Author: Animesh Kumar Dubey
"""

import ast
import contextlib
import io
import json
from pathlib import Path

import pytest

from photofeed import demo

pytestmark = pytest.mark.regression

GOLDEN_DIR = Path(__file__).parent / "golden"


def golden(name: str) -> dict:
    return json.loads((GOLDEN_DIR / f"{name}.json").read_text())


@pytest.fixture(scope="module")
def printed() -> list[str]:
    buffer = io.StringIO()
    with contextlib.redirect_stdout(buffer):
        assert demo.main() == 0
    return buffer.getvalue().splitlines()


def test_every_section_is_printed_in_order(printed):
    headers = [line for line in printed if not line.startswith(" ")]
    assert headers == ["1. Upload pipeline", "2. Fan-out strategies (1,200-follower star, threshold 1,000)",
                       "3. Ranking and pagination", "4. Likes at scale", "5. Privacy and delivery",
                       "6. Partitioning", "Capacity plan"]


def test_upload_pipeline_shows_the_refusals_and_variants(printed):
    g = golden("upload_pipeline")
    refused = next(line for line in printed if line.startswith("   refused: "))
    assert ast.literal_eval(refused.removeprefix("   refused: ")) == g["refused"]
    variants = next(line for line in printed if line.startswith("   variants: "))
    for name, v in g["variants"].items():
        assert f"{name} {v['width']}x{v['height']} {v['bytes']:,} B" in variants


def test_fanout_shows_one_row_per_strategy(printed):
    g = golden("fanout_strategies")
    for s in ("push", "pull", "hybrid"):
        row = next(line for line in printed if line.startswith(f"   {s:<6} writes per post"))
        assert f"star post {g[s]['writes_for_star_post']:>5}" in row
        assert f"cache entries {g[s]['feed_cache_entries']:,}" in row
    assert f"same feeds under all three: {g['same_feeds']}" in "\n".join(printed)


def test_partitioning_and_capacity_plan_match_the_golden_files(printed):
    p = golden("partitioning")
    assert any(line.startswith(f"   add a 5th node: {p['add_node']['moved_shards']} of {p['logical_shards']} "
                               f"logical shards, {p['add_node']['moved_rows_fraction']:.1%} of rows move")
               for line in printed)
    rows = golden("capacity_plan")["rows"]
    assert printed[-len(rows):] == [f"   {row['step']:<15} {row['value']}" for row in rows]

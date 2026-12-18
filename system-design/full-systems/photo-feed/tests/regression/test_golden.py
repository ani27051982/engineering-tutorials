"""Regression: every scenario must still produce exactly its golden JSON file.

Author: Animesh Kumar Dubey
"""

import json
from pathlib import Path

import pytest

from tests.regression.scenarios import SCENARIOS

pytestmark = pytest.mark.regression

GOLDEN_DIR = Path(__file__).parent / "golden"


@pytest.mark.parametrize("name", sorted(SCENARIOS))
def test_scenario_matches_golden_file(name):
    golden = json.loads((GOLDEN_DIR / f"{name}.json").read_text())
    # Round-trip through JSON so tuples/lists and int/float compare the same way.
    actual = json.loads(json.dumps(SCENARIOS[name]()))
    assert actual == golden, f"{name} changed; if intended, run `make golden` and review the diff"


def test_every_golden_file_has_a_scenario():
    """A deleted scenario must not leave a stale golden file behind."""
    assert {p.stem for p in GOLDEN_DIR.glob("*.json")} == set(SCENARIOS)

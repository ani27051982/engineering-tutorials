"""Regression: every scenario must still produce exactly its golden JSON file, and the golden files say what is claimed.

Author: Animesh Kumar Dubey
"""

import json
import re

import pytest

from serving import sample
from serving.demo import CLAIMS
from serving.scenarios import SCENARIOS
from serving.tables import TABLES
from tests.conftest import GOLDEN_DIR
from tests.regression import generate_golden

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("name", list(SCENARIOS))
def test_scenario_matches_golden_file(name, golden):
    # Round-trip through JSON so tuples/lists and int/float compare the same way.
    actual = json.loads(json.dumps(SCENARIOS[name]()))
    assert actual == golden(name), f"{name} changed; if intended, run `make golden` and review the diff"


def test_every_golden_file_has_a_scenario_with_claims_and_tables():
    """A deleted scenario must not leave a stale golden file behind."""
    assert {p.stem for p in GOLDEN_DIR.glob("*.json")} == set(SCENARIOS) == set(CLAIMS) == set(TABLES)


def test_the_generator_writes_what_the_test_compares(tmp_path, monkeypatch, golden, capsys):
    monkeypatch.setattr(generate_golden, "GOLDEN_DIR", tmp_path)
    generate_golden.main(["front_door"])
    assert json.loads((tmp_path / "front_door.json").read_text()) == golden("front_door")
    assert capsys.readouterr().out == "wrote front_door.json\n"


@pytest.mark.parametrize("name, claim", [(name, claim) for name in CLAIMS for claim, _ in CLAIMS[name]])
def test_the_golden_file_says_what_is_claimed(name, claim, golden):
    assert dict(CLAIMS[name])[claim](golden(name))


@pytest.mark.parametrize("name", list(TABLES))
def test_the_tables_are_whole(name, golden):
    tables = TABLES[name](golden(name))
    assert tables
    for head, rule, *rows in tables:
        assert rows and set(rule) == {"|", "-"}
        assert {line.count("|") for line in (head, rule, *rows)} == {head.count("|")}, "a row with too few or too many cells"
        assert not re.search(r"\bNone\b|\bnan\b|\d\.\d{4}", "\n".join(rows))


def without_numbers(value):
    """The same result for a crowd that got nothing, or a rate that no server can do."""
    if isinstance(value, dict):
        gone = ("first_p", "book_first", "minute_first", "gap_p", "step_ms_formula", "writers_formula", "dollars_a_million", "bot_first", "person_first")
        return {key: None if key.startswith(gone) else without_numbers(v) for key, v in value.items()}
    return [without_numbers(v) for v in value] if isinstance(value, list) else value


@pytest.mark.parametrize("name", [name for name in TABLES if name not in ("one_request", "front_door")])
def test_the_tables_are_whole_for_other_settings_too(name, golden):
    """With a model that is half as fast some examples have nothing to show in a cell. They crashed there."""
    text = "\n".join(line for table in TABLES[name](without_numbers(golden(name))) for line in table)
    assert not re.search(r"\bNone\b", text)


def test_the_sample_program_runs(capsys):
    sample.main()
    assert capsys.readouterr().out == "23 words from large-1-1, the other 37 from large-1-2\n"

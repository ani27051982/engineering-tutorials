"""Regression: the tables, the code sample, the links and the test names in the README must match what is there.

Author: Animesh Kumar Dubey
"""

import re
from pathlib import Path

import pytest

from metastable.scenarios import SCENARIOS
from metastable.tables import TABLES

pytestmark = pytest.mark.regression

LESSON = Path(__file__).parents[2]
README = (LESSON / "README.md").read_text()


@pytest.mark.parametrize("name", SCENARIOS)
def test_every_table_is_in_the_readme(name, golden):
    tables = TABLES[name](golden(name))
    if name == "danger_map":
        tables = tables[3:]  # the maps of the single loops are only in the image
    assert tables
    for table in tables:
        assert len(table) > 2 and "\n".join(table) in README


def test_the_python_sample_runs():
    [sample] = re.findall(r"```python\n(.*?)```", README, re.DOTALL)
    exec(compile(sample, "README.md", "exec"), {})  # its own asserts are the check


def test_every_test_the_readme_names_exists():
    named = set(re.findall(r"`(test_\w+)`", README))
    code = "\n".join(path.read_text() for path in (LESSON / "tests").rglob("test_*.py"))
    assert len(named) > 30 and [name for name in sorted(named) if f"def {name}(" not in code] == []


def test_every_named_bug_is_in_the_readme():
    bugs = re.findall(r"def (test_bug_\w+)\(", (LESSON / "tests/regression/test_bugs.py").read_text())
    assert len(bugs) == 37 and [name for name in bugs if f"`{name}`" not in README] == []


def test_every_file_of_the_lesson_that_the_readme_links_to_exists():
    text = re.sub(r"```.*?```", "", README, flags=re.DOTALL)
    # Only what is in this folder: the lesson has to pass its tests without its neighbours.
    paths = {link.partition("#")[0] for link in re.findall(r"\]\((?!https?:|\.\./)([^)\s]+)\)", text)} - {""}
    assert len(paths) > 30 and [path for path in sorted(paths) if not (LESSON / path).exists()] == []


def test_every_metric_the_readme_names_exists():
    code = (LESSON / "metastable/metrics.py").read_text()
    section = README[README.index("### 4. Observability"):README.index("### 5. Load test")]
    names = set(re.findall(r"^\| `([a-z]+_[a-z_]+)[{`]", section, re.MULTILINE))
    assert [name for name in sorted(names) if f'"{name}"' not in code] == []
    # Every metric is named in this section, in the table or before it, and none is counted twice.
    families = set(re.findall(r'^        \("([a-z_]+)", "(?:gauge|counter)"', code, re.MULTILINE))
    assert f"has {len(families)} metrics" in section and [name for name in sorted(families) if f"`{name}" not in section] == []

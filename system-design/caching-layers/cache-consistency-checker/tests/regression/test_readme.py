"""Regression: the tables and the code sample in the README must match what the code does.

Author: Animesh Kumar Dubey
"""

import re
from pathlib import Path

import pytest

from cachecheck import demo, loadtest

pytestmark = pytest.mark.regression

LESSON = Path(__file__).parents[2]
README = (LESSON / "README.md").read_text()


def test_every_printed_table_line_is_in_the_readme(monkeypatch, capsys, golden):
    for name in ("core_check", "slow_vs_wrong", "cheap_checks", "planted_bugs", "finding_cause", "blind_checker"):
        monkeypatch.setattr(demo, name, lambda name=name: golden(name))
    demo.main()
    loadtest.print_simulation(golden("load_simulation"))
    printed = [line for line in capsys.readouterr().out.splitlines() if line.strip()]
    readme = set(README.splitlines())
    assert len(printed) > 60 and [line for line in printed if line not in readme] == []


def test_every_table_line_in_the_readme_is_printed(monkeypatch, capsys, golden):
    """The other way round: a line that no command prints any more must not stay in the README."""
    for name in ("core_check", "slow_vs_wrong", "cheap_checks", "planted_bugs", "finding_cause", "blind_checker"):
        monkeypatch.setattr(demo, name, lambda name=name: golden(name))
    demo.main()
    loadtest.print_simulation(golden("load_simulation"))
    printed = set(capsys.readouterr().out.splitlines())
    blocks = re.findall(r"^```\n((?:\d\. |Simulation ).*?)^```$", README, re.DOTALL | re.MULTILINE)
    assert len(blocks) == 7 and [line for block in blocks for line in block.splitlines() if line not in printed] == []


def test_the_python_sample_runs():
    [sample] = re.findall(r"```python\n(.*?)```", README, re.DOTALL)
    exec(compile(sample, "README.md", "exec"), {})  # its own asserts are the check


def test_every_test_the_readme_names_exists():
    named = set(re.findall(r"`(test_\w+)`", README))
    code = "\n".join(path.read_text() for path in (LESSON / "tests").rglob("test_*.py"))
    assert len(named) > 10 and [name for name in sorted(named) if f"def {name}(" not in code] == []

"""Suite hygiene shared by every test.

Each test must carry exactly one suite marker (``unit``, ``integration`` or
``regression``) and that marker must match the folder it lives in. This keeps
``make test-unit`` and friends honest: a forgotten ``pytestmark`` fails loudly
instead of silently dropping the file from its suite.
"""

from __future__ import annotations

from pathlib import Path

import pytest

SUITES = ("unit", "integration", "regression")


def pytest_collection_modifyitems(config: pytest.Config, items: list[pytest.Item]) -> None:
    """Reject tests whose suite marker is missing, duplicated or in the wrong folder."""
    problems: list[str] = []
    for item in items:
        marks = [m.name for m in item.iter_markers() if m.name in SUITES]
        folder = Path(str(item.fspath)).parent.name
        if len(marks) != 1 or marks[0] != folder:
            problems.append(f"{item.nodeid}: markers {marks}, folder {folder!r}")
    if problems:
        raise pytest.UsageError("bad suite markers:\n" + "\n".join(problems))

"""Shared helpers for the database tutorial tests.

Author: Animesh Kumar Dubey

Which databases the integration and regression suites use comes from the ``DBS``
environment variable, a comma-separated list such as ``postgresql,redis``. CI runs one
workflow per database and sets ``DBS`` to that one; ``make test`` uses every database
in docker-compose.yml. A lesson for a database that is not in ``DBS`` is skipped, never failed.
"""

from __future__ import annotations

import importlib.util
import io
import os
import sys
from pathlib import Path

import pytest

DATABASES_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(DATABASES_DIR / "tools"))

import sqlrun  # noqa: E402

ALL_DBS = ("postgresql", "mysql", "oracle", "sqlserver", "mongodb", "redis")
GOLDEN_DIR = DATABASES_DIR / "tests" / "regression" / "golden"


def selected_dbs() -> list[str]:
    """The databases this run may connect to (``DBS``), default all of them."""
    raw = os.environ.get("DBS", ",".join(ALL_DBS))
    return [d.strip() for d in raw.split(",") if d.strip()]


def sql_lessons() -> list[Path]:
    """Every folder that holds a SQL lesson (at least one ``<dialect>.sql``), seed excluded."""
    found = set()
    for d in sqlrun.DIALECTS:
        for script in DATABASES_DIR.glob(f"*/*/{d}.sql"):
            if script.parent.name != "seed" and "connect" not in script.parts:
                found.add(script.parent)
    return sorted(found)


def sql_cases() -> list:
    """(lesson, dialect) pairs as pytest params, skipped when the dialect is not in DBS."""
    dbs = selected_dbs()
    cases = []
    for lesson in sql_lessons():
        for dialect in sqlrun.lesson_dialects(lesson):
            marks = [] if dialect in dbs else [pytest.mark.skip(reason=f"{dialect} not in DBS")]
            rel = lesson.relative_to(DATABASES_DIR).as_posix()
            cases.append(pytest.param(lesson, dialect, id=f"{rel}[{dialect}]", marks=marks))
    return cases


def load_lesson(path: Path):
    """Import a lesson file (``mongodb/crud/crud.py``) as a module without a package."""
    name = "lesson_" + "_".join(path.relative_to(DATABASES_DIR).with_suffix("").parts)
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


def capture(fn, *args) -> str:
    """Run ``fn(*args, out)`` and return what it printed."""
    buf = io.StringIO()
    fn(*args, buf)
    return buf.getvalue()


def assert_golden(name: str, actual: str) -> None:
    """Compare with ``tests/regression/golden/<name>.txt``; ``GOLDEN_UPDATE=1`` rewrites it."""
    path = GOLDEN_DIR / f"{name}.txt"
    if os.environ.get("GOLDEN_UPDATE") == "1":
        GOLDEN_DIR.mkdir(parents=True, exist_ok=True)
        path.write_text(actual)
        return
    assert path.exists(), f"missing golden file {path} (run `make golden`)"
    assert actual == path.read_text(), f"output drifted from {path} (run `make golden` if intended)"


def require(db: str) -> None:
    """Skip the calling test unless ``db`` is in DBS."""
    if db not in selected_dbs():
        pytest.skip(f"{db} not in DBS")

"""Suite hygiene and shared fixtures for the LangChain lessons.

Every test must carry exactly one suite marker (``unit``, ``integration`` or ``regression``)
and it must match the folder it lives in (``tests/<suite>/...``). A forgotten ``pytestmark``
fails collection instead of silently dropping the test from ``make test-<suite>``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import asyncio
import os
import uuid
from collections.abc import Iterator
from pathlib import Path

import pytest
from langchain_core.globals import get_llm_cache, set_llm_cache

SUITES = ("unit", "integration", "regression")
TESTS_DIR = Path(__file__).resolve().parent


def pytest_collection_modifyitems(config: pytest.Config, items: list[pytest.Item]) -> None:
    problems: list[str] = []
    for item in items:
        marks = [m.name for m in item.iter_markers() if m.name in SUITES]
        path = Path(str(item.fspath)).resolve()
        suite = path.relative_to(TESTS_DIR).parts[0]
        if len(marks) != 1 or marks[0] != suite:
            problems.append(f"{item.nodeid}: markers {marks}, suite folder {suite!r}")
    if problems:
        raise pytest.UsageError("bad suite markers:\n" + "\n".join(problems))


@pytest.fixture(autouse=True)
def no_global_llm_cache() -> Iterator[None]:
    """``set_llm_cache`` is process-global: start every test without one and restore afterwards."""
    previous = get_llm_cache()
    set_llm_cache(None)
    yield
    set_llm_cache(previous)


@pytest.fixture(autouse=True)
def no_earlier_refunds() -> Iterator[None]:
    """Lesson 04 remembers refunds per order in the process; every test starts from none."""
    from lc_tools.tools import REFUNDED

    REFUNDED.clear()
    yield
    REFUNDED.clear()


@pytest.fixture
def pgvector_url() -> str:
    """The pgvector database. Tests that use it skip only when ``PGVECTOR_URL`` is unset."""
    url = os.environ.get("PGVECTOR_URL")
    if not url:
        pytest.skip("PGVECTOR_URL is not set")
    return url


@pytest.fixture
def pg_table(pgvector_url: str) -> Iterator[tuple[object, str]]:
    """A ``PGEngine`` and a unique ``langchain_test_*`` table name; the table is dropped afterwards."""
    from lc_rag.indexing import TABLE_PREFIX, pg_engine

    engine = pg_engine(pgvector_url)
    table = f"{TABLE_PREFIX}test_{uuid.uuid4().hex[:10]}"
    try:
        yield engine, table
    finally:
        engine.drop_table(table)
        asyncio.run(engine.close())

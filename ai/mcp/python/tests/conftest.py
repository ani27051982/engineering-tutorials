"""Shared fixtures for every suite.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest


@pytest.fixture
def anyio_backend() -> str:
    # The SDK supports trio too; one backend keeps the suite fast and deterministic.
    return "asyncio"

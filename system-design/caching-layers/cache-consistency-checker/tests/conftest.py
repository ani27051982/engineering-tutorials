"""The golden files as a fixture, for every suite.

Author: Animesh Kumar Dubey
"""

import json
from pathlib import Path

import pytest

GOLDEN_DIR = Path(__file__).parent / "regression" / "golden"


@pytest.fixture
def golden():
    """``golden("planted_bugs")`` returns the recorded result of that scenario."""
    return lambda name: json.loads((GOLDEN_DIR / f"{name}.json").read_text())

"""Named regression: jump search must return the leftmost duplicate.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.searching.jumpsearch import jump_search
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_jump_search_returns_non_leftmost_duplicate() -> None:
    """Jumping while the NEXT block's first element is < target lands past the leftmost copy."""
    for name in ("long block of duplicates", "duplicates straddle a jump block"):
        case = core_named_case("searching", "sorted_search", name)
        assert jump_search(case["array"], case["target"]) == case["expected"], name

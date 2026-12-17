"""Named regressions for backtracking subsets.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.backtracking.subsets import subsets

pytestmark = pytest.mark.regression


def test_subsets_emit_at_every_node_not_only_at_leaves() -> None:
    """An include/exclude tree that emits at leaves gives [1,2,3],[1,2],[1,3],[1],... instead."""
    assert subsets([1, 2, 3]) == [[], [1], [1, 2], [1, 2, 3], [1, 3], [2], [2, 3], [3]]


def test_subsets_store_copies_not_the_live_list() -> None:
    """Appending `current` itself makes every entry the same (finally empty) list."""
    result = subsets([1, 2])
    assert result == [[], [1], [1, 2], [2]]
    assert len({id(s) for s in result}) == len(result)

"""Named regression: bucket sort's bucket index must stay inside ``[0, n - 1]``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.sorting.bucketsort import bucket_sort
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_bucket_sort_maximum_lands_in_bucket_n() -> None:
    """Dividing by ``max - min`` instead of ``max - min + 1`` maps the maximum to bucket n (IndexError)."""
    case = core_named_case("sorting", "extra_cases", "bucket: maximum appears twice")
    assert bucket_sort(case["input"]) == case["expected"]
    assert bucket_sort([0, 1]) == [0, 1]  # smallest case where the maximum hits the edge

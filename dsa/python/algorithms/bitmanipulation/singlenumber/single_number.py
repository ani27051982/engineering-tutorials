"""Single number: the one value without a partner, by XOR.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def single_number(nums: Sequence[int]) -> int:
    """Return the value that appears once when every other value appears exactly twice.

    XOR is associative and commutative, ``x ^ x = 0`` and ``x ^ 0 = x``, so XOR-ing the
    whole list cancels every pair and leaves the lonely value, whatever the order.
    Negative numbers work too (Python XORs two's-complement values).

    The precondition (each other value exactly twice) is not checked; on other inputs the
    result is simply the XOR of everything.

    Raises:
        ValueError: if ``nums`` is empty.

    Complexity: O(n) time, O(1) extra space (a set or counter would need O(n)).
    """
    if not nums:
        raise ValueError("nums must not be empty")
    acc = 0  # start at 0, the XOR identity, not at nums[0] (that would XOR it in twice)
    for x in nums:
        acc ^= x
    return acc

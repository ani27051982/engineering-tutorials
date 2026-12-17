"""Huffman coding with a canonical tie-break, so the codes are unique.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
from collections.abc import Sequence
from dataclasses import dataclass


@dataclass(frozen=True)
class _Node:
    """A Huffman tree node: a leaf holds a symbol, an internal node holds two children."""

    symbol: str | None
    left: _Node | None = None
    right: _Node | None = None


def _validate(freqs: Sequence[tuple[str, int]]) -> None:
    """Raise ``ValueError`` for an empty list, a non-positive frequency or a repeated symbol."""
    if not freqs:
        raise ValueError("need at least one symbol")
    if any(f <= 0 for _, f in freqs):
        raise ValueError("frequencies must be positive")
    symbols = [s for s, _ in freqs]
    if len(set(symbols)) != len(symbols):
        raise ValueError("duplicate symbol")


def huffman_codes(freqs: Sequence[tuple[str, int]]) -> list[tuple[str, str]]:
    """Return ``(symbol, code)`` for every input symbol, in input order; codes are strings of ``'0'``/``'1'``.

    Huffman's greedy rule: repeatedly merge the two least frequent trees. The two rarest
    symbols can always be siblings at the deepest level of an optimal tree (exchange
    argument), so merging them first never hurts. The result is an optimal prefix-free
    code: no code is a prefix of another, and ``sum(freq * len(code))`` is minimal.

    Canonical tie-break (many trees are optimal; this picks exactly one):

    * every node has a *creation number*: leaves 0..n-1 in input order, internal nodes
      n, n+1, ... in the order they are made;
    * the min-heap is ordered by ``(frequency, creation number)``, a total order, so the
      result does not depend on how a heap library breaks ties;
    * the first node popped becomes the LEFT child (bit ``'0'``), the second the RIGHT (``'1'``).

    A single symbol gets the code ``"0"`` (an empty code could not be written down).
    Pairs may be tuples or two-element lists.

    Raises:
        ValueError: for an empty list, a frequency ``<= 0`` or a duplicate symbol.

    Complexity: O(n log n) time, O(n) space.
    """
    _validate(freqs)
    if len(freqs) == 1:
        return [(freqs[0][0], "0")]
    heap: list[tuple[int, int, _Node]] = [(f, i, _Node(s)) for i, (s, f) in enumerate(freqs)]
    heapq.heapify(heap)
    next_creation = len(freqs)
    while len(heap) > 1:
        freq_x, _, x = heapq.heappop(heap)
        freq_y, _, y = heapq.heappop(heap)
        heapq.heappush(heap, (freq_x + freq_y, next_creation, _Node(None, x, y)))
        next_creation += 1

    # Walk the tree with an explicit stack: a skewed tree can be n levels deep.
    codes: dict[str, str] = {}
    stack: list[tuple[_Node, str]] = [(heap[0][2], "")]
    while stack:
        node, prefix = stack.pop()
        if node.symbol is not None:
            codes[node.symbol] = prefix
            continue
        assert node.left is not None and node.right is not None  # internal nodes have two children
        stack.append((node.right, prefix + "1"))
        stack.append((node.left, prefix + "0"))
    return [(symbol, codes[symbol]) for symbol, _ in freqs]


def huffman_total_bits(freqs: Sequence[tuple[str, int]]) -> int:
    """Return the length in bits of the encoded message: ``sum(freq * len(code))``.

    This is the quantity Huffman's code minimises; every optimal code (whatever its
    tie-break) has the same total.

    Raises:
        ValueError: same conditions as :func:`huffman_codes`.

    Complexity: O(n log n) time, O(n) space.
    """
    lengths = {symbol: len(code) for symbol, code in huffman_codes(freqs)}
    return sum(freq * lengths[symbol] for symbol, freq in freqs)


def main() -> None:
    """Build an optimal prefix-free code from symbol frequencies, then a duplicate symbol.

    Run from ``dsa/python``::

        python3 -m algorithms.greedy.huffmancoding.huffman_coding
    """
    print("== Huffman coding ==")
    freqs = [("a", 45), ("b", 13), ("c", 12), ("d", 16), ("e", 9), ("f", 5)]
    # Frequent symbols get short codes, rare ones long codes; no code is a prefix of another.
    for symbol, code in huffman_codes(freqs):
        print(f"  {symbol} (freq {dict(freqs)[symbol]}) -> {code}")
    print(
        f"huffman_total_bits(freqs) -> {huffman_total_bits(freqs)} "
        f"(fixed 3-bit codes would need {3 * sum(f for _, f in freqs)})"
    )
    print(f"huffman_codes([('x', 7)]) -> {huffman_codes([('x', 7)])} (one symbol still needs one bit)")
    try:
        huffman_codes([("a", 1), ("a", 2)])
    except ValueError as error:
        print(f"huffman_codes([('a', 1), ('a', 2)]) -> error: {error}")


if __name__ == "__main__":
    main()

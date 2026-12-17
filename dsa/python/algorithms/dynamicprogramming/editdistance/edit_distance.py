"""Levenshtein edit distance, bottom-up with two rows.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def edit_distance(a: str, b: str) -> int:
    """Return the minimum number of single-character edits that turn ``a`` into ``b``.

    Edits are insert, delete and substitute, each costing 1 (no transpositions).
    Characters are compared exactly, so ``"A"`` and ``"a"`` differ.

    ``dist[i][j]`` = distance between the prefixes ``a[:i]`` and ``b[:j]``:

    * ``dist[0][j] = j`` (insert ``j`` characters) and ``dist[i][0] = i`` (delete ``i``);
    * otherwise the last step was one of
      delete ``a[i-1]`` (``dist[i-1][j] + 1``), insert ``b[j-1]`` (``dist[i][j-1] + 1``),
      or substitute/keep (``dist[i-1][j-1] + (0 if a[i-1] == b[j-1] else 1)``).

    Row ``i`` only reads row ``i - 1``, so two rows of length ``len(b) + 1`` suffice.

    Complexity: O(len(a) * len(b)) time, O(len(b)) space.
    """
    previous = list(range(len(b) + 1))  # row 0: turn "" into b[:j] with j inserts
    for i in range(1, len(a) + 1):
        current = [i] + [0] * len(b)  # column 0: delete all i characters of a[:i]
        for j in range(1, len(b) + 1):
            substitute = 0 if a[i - 1] == b[j - 1] else 1
            current[j] = min(
                previous[j] + 1,  # delete a[i-1]
                current[j - 1] + 1,  # insert b[j-1]
                previous[j - 1] + substitute,  # replace (or keep) the last character
            )
        previous = current
    return previous[len(b)]


def main() -> None:
    """Count the insert/delete/replace edits between word pairs, then a non-string input.

    Run from ``dsa/python``::

        python3 -m algorithms.dynamicprogramming.editdistance.edit_distance
    """
    print("== Edit distance (Levenshtein) ==")
    # kitten -> sitten (replace) -> sittin (replace) -> sitting (insert)
    print(f"edit_distance('kitten', 'sitting') -> {edit_distance('kitten', 'sitting')}")
    print(f"edit_distance('horse', 'ros') -> {edit_distance('horse', 'ros')}")
    # Edge cases: turning "" into a word takes one insert per character; equal words take none.
    print(
        f"edit_distance('', 'abc') -> {edit_distance('', 'abc')}, "
        f"edit_distance('same', 'same') -> {edit_distance('same', 'same')}"
    )
    try:
        edit_distance("abc", None)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"edit_distance('abc', None) -> error: {error}")


if __name__ == "__main__":
    main()

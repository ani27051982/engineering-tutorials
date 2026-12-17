"""Example 4: typo tolerance, at most one edit on the typed prefix.

``"amzon"`` has no completions, but it is one edit away from ``"amazon"``.
Typo-tolerant autocomplete looks for stored prefixes within edit distance 1 of
what was typed and suggests *their* completions.

The naive way generates every string one edit away (for a prefix of length
``n`` over an alphabet of 26 that is about ``54n + 25`` strings, most of which
spell nothing) and looks each one up. Walking the trie instead explores only
branches that exist: at each node the walk either matches the next typed
character or, if it has not spent its one edit yet, tries

* a **substitution** (``amezon`` -> ``amazon``): follow another child, consume the character;
* an **extra character** typed by the user (``amaazon``): skip the character, stay on the node;
* a **missing character** (``amzon``): follow a child without consuming anything;
* a **transposition** of two neighbours (``amzaon``): follow ``b`` then ``a`` for typed ``ab``.

Transpositions are one edit here (the "optimal string alignment" distance),
because swapped neighbours are among the most common typing errors and plain
Levenshtein distance would count them as two.

Only prefixes of at least ``min_length`` characters are corrected: one edit
on a one- or two-letter prefix matches almost everything and helps nobody.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from autocomplete.trie import Trie, _Node

#: Shorter prefixes are not corrected.
DEFAULT_MIN_LENGTH = 3


def prefixes_within_one_edit(trie: Trie, prefix: str, transpositions: bool = True) -> tuple[dict[str, int], int]:
    """Stored prefixes within one edit of ``prefix``, as ``{prefix: edits}`` (0 or 1), plus nodes visited.

    Only prefixes that have completions are returned. A prefix that extends
    the typed one by a final character is not listed separately: its
    completions are already completions of the typed prefix.
    """
    found: dict[str, int] = {}
    visited = 0
    # Iterative DFS over (node, spelled so far, position in prefix, edits used).
    stack: list[tuple[_Node, str, int, int]] = [(trie._root, "", 0, 0)]  # noqa: SLF001 - same package
    seen: set[tuple[int, int, int]] = set()
    while stack:
        node, spelled, i, edits = stack.pop()
        key = (id(node), i, edits)
        if key in seen:  # the same node reached the same way twice (e.g. "aa" typed for "a")
            continue
        seen.add(key)
        visited += 1
        if i == len(prefix):
            if node.top and edits < found.get(spelled, 2):
                found[spelled] = edits
            continue
        ch = prefix[i]
        child = node.children.get(ch)
        if child is not None:
            stack.append((child, spelled + ch, i + 1, edits))
        if edits:
            continue
        stack.append((node, spelled, i + 1, 1))  # the user typed an extra character
        for other, grandchild in node.children.items():
            if other != ch:
                stack.append((grandchild, spelled + other, i + 1, 1))  # substitution
            stack.append((grandchild, spelled + other, i, 1))  # the user missed a character
        if transpositions and i + 1 < len(prefix) and prefix[i + 1] != ch:
            first = node.children.get(prefix[i + 1])
            second = first.children.get(ch) if first is not None else None
            if second is not None:
                stack.append((second, spelled + prefix[i + 1] + ch, i + 2, 1))
    return dict(sorted(found.items())), visited


def edit_distance(a: str, b: str, transpositions: bool = True) -> int:
    """Edit distance with insertions, deletions, substitutions and (optionally) adjacent swaps.

    The dynamic-programming definition; used by the tests to check the trie walk.
    """
    rows = [list(range(len(b) + 1))]
    for i in range(1, len(a) + 1):
        row = [i] + [0] * len(b)
        for j in range(1, len(b) + 1):
            cost = 0 if a[i - 1] == b[j - 1] else 1
            row[j] = min(rows[-1][j] + 1, row[j - 1] + 1, rows[-1][j - 1] + cost)
            if transpositions and i > 1 and j > 1 and a[i - 1] == b[j - 2] and a[i - 2] == b[j - 1]:
                row[j] = min(row[j], rows[-2][j - 2] + 1)
        rows.append(row)
    return rows[-1][len(b)]


def one_edit_variants(prefix: str, alphabet: str = "abcdefghijklmnopqrstuvwxyz ") -> set[str]:
    """Every string one edit from ``prefix``: the naive candidate set the trie walk avoids."""
    out = set()
    for i in range(len(prefix) + 1):
        for c in alphabet:
            out.add(prefix[:i] + c + prefix[i:])  # insertion
        if i < len(prefix):
            out.add(prefix[:i] + prefix[i + 1:])  # deletion
            for c in alphabet:
                out.add(prefix[:i] + c + prefix[i + 1:])  # substitution
        if i + 1 < len(prefix):
            out.add(prefix[:i] + prefix[i + 1] + prefix[i] + prefix[i + 2:])  # transposition
    out.discard(prefix)
    return out

"""Trie (prefix tree): words stored character by character along shared paths.

Every node stands for one prefix; the root is the empty prefix. A word is a
path from the root plus an "end of word" flag on its last node, so words that
share a prefix share the nodes for it ("car", "cart" and "care" share c-a-r).
That makes every prefix question cost O(length of the prefix), no matter how
many words are stored: the reason tries power autocomplete and spell checkers.

Children are a ``dict`` keyed by character, so any character works (uppercase,
digits, punctuation); a fixed array of 26 would only handle ``a``-``z``.

Each node also counts the stored words in its subtree, so ``count_prefix`` is
O(L) instead of a subtree walk. ``delete`` *prunes*: nodes that no longer lie
on the path of any stored word are removed, so the trie never keeps dead
branches (otherwise ``starts_with`` would still find deleted words' prefixes
if it only checked that the nodes exist).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field


@dataclass(eq=False)
class _TrieNode:
    """One prefix: children by next character, end-of-word flag, words in this subtree."""

    children: dict[str, _TrieNode] = field(default_factory=dict)
    is_word: bool = False
    words_below: int = 0  # stored words whose path passes through (or ends at) this node


class Trie:
    """A set of strings supporting fast prefix queries.

    Invariants:

    * ``node.words_below`` equals the number of stored words with that prefix;
    * every non-root node lies on the path of at least one stored word
      (``words_below > 0``), so ``node_count() == 1 + distinct non-empty prefixes``.

    Complexity (L = length of the word or prefix): ``insert``, ``search``,
    ``starts_with``, ``count_prefix``, ``delete`` O(L); ``autocomplete`` O(L + size
    of the subtree, times the sort of each node's children); ``size``,
    ``node_count`` O(1).
    """

    def __init__(self) -> None:
        """Create an empty trie (just the root, the empty prefix)."""
        self._root = _TrieNode()
        self._size = 0
        self._nodes = 1

    def insert(self, word: str) -> bool:
        """Store ``word`` (the empty string is a valid word, stored at the root). O(L).

        Returns:
            ``True`` if the word is new, ``False`` if it was already stored.
        """
        if self.search(word):
            return False  # check first, so the counters are only touched for new words
        node = self._root
        node.words_below += 1
        for char in word:
            child = node.children.get(char)
            if child is None:
                child = node.children[char] = _TrieNode()
                self._nodes += 1
            child.words_below += 1
            node = child
        node.is_word = True
        self._size += 1
        return True

    def search(self, word: str) -> bool:
        """Return ``True`` if ``word`` itself is stored (not merely a prefix). O(L)."""
        node = self._find(word)
        return node is not None and node.is_word

    def starts_with(self, prefix: str) -> bool:
        """Return ``True`` if SOME stored word starts with ``prefix``. O(L).

        On an empty trie even ``""`` gives ``False``: there is no word at all.
        """
        return self.count_prefix(prefix) > 0

    def count_prefix(self, prefix: str) -> int:
        """Return how many stored words start with ``prefix`` (``""`` gives ``size()``). O(L)."""
        node = self._find(prefix)
        return 0 if node is None else node.words_below

    def autocomplete(self, prefix: str) -> list[str]:
        """Return every stored word starting with ``prefix``, sorted by character code.

        A preorder walk that visits children in sorted character order yields
        the words already sorted: a word comes before its extensions, and
        ``"Band" < "b" < "ban"`` because ``"B" < "b"`` in ASCII.
        O(L + subtree size, plus sorting each node's children).
        """
        start = self._find(prefix)
        if start is None:
            return []
        out: list[str] = []
        stack: list[tuple[_TrieNode, str]] = [(start, prefix)]
        while stack:
            node, text = stack.pop()
            if node.is_word:
                out.append(text)
            # Push in REVERSE order so the smallest character is popped first.
            for char in sorted(node.children, reverse=True):
                stack.append((node.children[char], text + char))
        return out

    def delete(self, word: str) -> bool:
        """Remove ``word`` and prune every node no longer on a stored word's path. O(L).

        Deleting ``"an"`` keeps ``"ant"`` (the nodes are still on its path);
        deleting ``"apply"`` from ``{"app", "apply"}`` removes the ``l`` and
        ``y`` nodes. The root is never removed.

        Returns:
            ``True`` if the word was stored, ``False`` otherwise.
        """
        if not self.search(word):
            return False
        node = self._root
        node.words_below -= 1
        for char in word:
            child = node.children[char]
            child.words_below -= 1
            if child.words_below == 0:
                # No stored word passes through `child` any more: cut the
                # whole branch here. Every node below it had count 1 (this
                # word) and is removed with it.
                del node.children[char]
                self._nodes -= self._branch_size(child)
                break
            node = child
        else:
            node.is_word = False
        self._size -= 1
        return True

    def size(self) -> int:
        """Return the number of stored words. O(1)."""
        return self._size

    def node_count(self) -> int:
        """Return the number of nodes, root included: ``1 + distinct non-empty prefixes``. O(1)."""
        return self._nodes

    def __len__(self) -> int:
        """Support ``len(trie)``."""
        return self._size

    def __contains__(self, word: object) -> bool:
        """Support ``word in trie``."""
        return isinstance(word, str) and self.search(word)

    def __repr__(self) -> str:
        """Debug view: every stored word, sorted."""
        return f"Trie({self.autocomplete('')!r})"

    def _find(self, prefix: str) -> _TrieNode | None:
        """Return the node for ``prefix``, or ``None`` if no stored word has it. O(L)."""
        node = self._root
        for char in prefix:
            child = node.children.get(char)
            if child is None:
                return None
            node = child
        return node

    @staticmethod
    def _branch_size(node: _TrieNode) -> int:
        """Count the nodes in the branch rooted at ``node`` (a chain when pruning)."""
        count = 0
        stack = [node]
        while stack:
            current = stack.pop()
            count += 1
            stack.extend(current.children.values())
        return count


def main() -> None:
    """Show inserts, prefix queries, autocomplete and pruning delete, then a non-string word.

    Run from ``dsa/python``::

        python3 -m datastructures.trie.trie
    """
    print("== Trie ==")
    trie = Trie()
    words = ["car", "cart", "care", "cat", "dog"]
    for word in words:
        trie.insert(word)
    # "car", "cart", "care" and "cat" share the c-a nodes, so far fewer nodes than letters.
    print(f"insert {words} -> size {trie.size()}, node_count() {trie.node_count()}")
    print(f"insert('car') again -> {trie.insert('car')} (already stored)")
    print(
        f"search('car') -> {trie.search('car')}, search('ca') -> {trie.search('ca')} (a prefix, not a word)"
    )
    print(
        f"starts_with('ca') -> {trie.starts_with('ca')}, count_prefix('car') -> {trie.count_prefix('car')}"
    )
    print(f"autocomplete('car') -> {trie.autocomplete('car')}")
    print(f"delete('cart') -> {trie.delete('cart')}, autocomplete('car') -> {trie.autocomplete('car')}")
    print(
        f"delete('dog') -> {trie.delete('dog')}, starts_with('d') -> {trie.starts_with('d')} "
        "(branch pruned)"
    )
    # Edge case: the empty prefix matches every stored word.
    print(f"autocomplete('') -> {trie.autocomplete('')}")
    print(f"delete('zebra') -> {trie.delete('zebra')} (absent words are not an error)")
    try:
        trie.insert(None)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"insert(None) -> error: {error} (words must be strings)")


if __name__ == "__main__":
    main()

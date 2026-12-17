"""Named regressions for the trie.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.trie import Trie

pytestmark = pytest.mark.regression


def test_trie_delete_prunes_dead_branches() -> None:
    """After deleting "apply", no stored word starts with "appl" and its nodes are gone."""
    trie = Trie()
    trie.insert("app")
    trie.insert("apply")
    assert trie.node_count() == 6
    assert trie.delete("apply")
    assert trie.starts_with("appl") is False
    assert trie.count_prefix("appl") == 0
    assert trie.node_count() == 4  # root, a, ap, app
    assert trie.search("app")


def test_trie_delete_prefix_word_keeps_longer_words() -> None:
    """Deleting "an" only clears its end-of-word flag: "ant" still needs those nodes."""
    trie = Trie()
    trie.insert("an")
    trie.insert("ant")
    assert trie.delete("an")
    assert not trie.search("an") and trie.search("ant")
    assert trie.starts_with("an") and trie.autocomplete("a") == ["ant"]
    assert trie.node_count() == 4


def test_trie_empty_string_word() -> None:
    """The empty string is a word stored at the root; an empty trie has no prefix at all."""
    trie = Trie()
    assert trie.starts_with("") is False
    assert trie.insert("") is True and trie.insert("") is False
    assert trie.search("") and trie.starts_with("") and trie.size() == 1
    assert trie.node_count() == 1
    trie.insert("a")
    assert trie.autocomplete("") == ["", "a"]
    assert trie.delete("") and trie.autocomplete("") == ["a"] and trie.node_count() == 2

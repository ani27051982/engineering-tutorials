"""Unit tests for topic matching: the trie, the naive regex matcher, and that they always agree.

Author: Animesh Kumar Dubey
"""

import random
import sys

import pytest

from amqp_broker.matching import RegexTopicMatcher, TopicTrie, binding_regex, compare, make_bindings, make_keys

pytestmark = pytest.mark.unit

CASES = [
    ("orders.eu.*", "orders.eu.created", True),
    ("orders.eu.*", "orders.eu", False),
    ("orders.eu.*", "orders.eu.created.late", False),
    ("orders.#", "orders", True),  # # matches zero words
    ("orders.#", "orders.eu.created", True),
    ("#.failed", "failed", True),
    ("#.failed", "payments.card.failed", True),
    ("#.failed", "payments.failed.retry", False),
    ("#", "", True),
    ("#", "anything.at.all", True),
    ("*", "", True),  # "" is one empty word
    ("*", "a.b", False),
    ("a.#.b", "a.b", True),
    ("a.#.b", "a.x.y.b", True),
    ("a.#.#.b", "a.b", True),
    ("*.*", "a.", True),
    ("a.*.#", "a", False),
    ("a.*.#", "a.b", True),
    ("orders.eu", "orders.eu", True),
    ("orders.eu", "orders.EU", False),
]


@pytest.mark.parametrize("binding,key,expected", CASES)
def test_trie_and_regex_agree_on_hand_written_cases(binding, key, expected):
    trie, rx = TopicTrie(), RegexTopicMatcher()
    trie.add(binding, "q")
    rx.add(binding, "q")
    assert (trie.match(key) == ["q"]) is expected
    assert (rx.match(key) == ["q"]) is expected
    assert bool(binding_regex(binding).fullmatch("." + key)) is expected


def test_random_bindings_and_keys_never_disagree():
    rng = random.Random(5)
    words = ["a", "b", "c", "*", "#"]
    trie, rx = TopicTrie(), RegexTopicMatcher()
    for i in range(300):
        key = ".".join(rng.choice(words) for _ in range(rng.randint(1, 4)))
        trie.add(key, f"q{i % 40}")
        rx.add(key, f"q{i % 40}")
    for _ in range(2_000):
        k = ".".join(rng.choice("abcd") for _ in range(rng.randint(0, 5)))
        assert trie.match(k) == rx.match(k), k


def test_a_queue_bound_twice_is_matched_once_in_first_bind_order():
    trie = TopicTrie()
    trie.add("orders.#", "all")
    trie.add("orders.eu.*", "eu")
    trie.add("#.created", "all")
    assert trie.match("orders.eu.created") == ["all", "eu"]


def test_remove_drops_only_that_binding_and_prunes_nodes():
    trie = TopicTrie()
    trie.add("a.b.c", "q1")
    trie.add("a.b.*", "q2")
    before = trie.node_count()
    assert trie.remove("a.b.c", "q1") is True
    assert trie.remove("a.b.c", "q1") is False
    assert trie.match("a.b.c") == ["q2"]
    assert trie.node_count() < before


def test_wildcards_must_be_whole_words():
    with pytest.raises(ValueError):
        TopicTrie().add("orders.eu*", "q")
    with pytest.raises(ValueError):
        binding_regex("a.#b")


def test_hash_hash_does_not_blow_up_the_walk():
    trie = TopicTrie()
    trie.add("#.#.#.#.#.#.x", "q")
    assert trie.match(".".join(["a"] * 30) + ".x") == ["q"]
    assert trie.visits < 2_000  # memoised (node, position) pairs, not the C(35, 5) = 324,632 ways to split


def test_work_per_visit_stays_bounded_on_a_long_key():
    """Each '#' used to try every later word at every visit: 40 '#' and 2,000 words took over 10 s."""
    trie = TopicTrie()
    trie.add(".".join(["#"] * 20) + ".x", "q")
    calls = 0

    def count(frame, event, arg):
        nonlocal calls
        calls += event in ("call", "c_call")

    before = sys.getprofile()
    sys.setprofile(count)
    try:
        matched = trie.match(".".join(["a"] * 400))
    finally:
        sys.setprofile(before)
    assert matched == [] and trie.visits <= trie.node_count() * 401
    assert calls < 20 * trie.visits


def test_a_key_may_have_more_words_than_python_nests_calls():
    trie = TopicTrie()
    key = ".".join(["a"] * 5_000)
    trie.add(key, "q")
    assert trie.match(key) == ["q"]


def test_trie_work_grows_slowly_while_regex_work_grows_with_bindings():
    rows = compare((100, 1_000), messages=100)
    assert all(r["mismatches"] == 0 for r in rows)
    small, big = rows
    assert big["regex_evaluations_per_message"] == 10 * small["regex_evaluations_per_message"]
    assert big["trie_visits_per_message_mean"] < 2 * small["trie_visits_per_message_mean"]
    assert big["work_ratio"] > 5 * small["work_ratio"]


def test_generators_are_deterministic():
    assert make_bindings(50) == make_bindings(50)
    assert make_keys(20, 50) == make_keys(20, 50)

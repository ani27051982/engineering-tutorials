"""Unit tests for the analyzer: tokenising, stop words, stemming.

Author: Animesh Kumar Dubey
"""

import pytest

from stores.analysis import STOP_WORDS, analyze, stem, tokenize

pytestmark = pytest.mark.unit


def test_tokenize_lowercases_and_splits_on_punctuation():
    assert tokenize("Kafka-Partition, re-balance! v2.1") == ["kafka", "partition", "re", "balance", "v2", "1"]


def test_letters_of_every_script_belong_to_words():
    assert tokenize("Caf\u00e9 Z\u00fcrich \u6771\u4eac snake_case") == ["caf\u00e9", "z\u00fcrich", "\u6771\u4eac",
                                                                        "snake", "case"]


@pytest.mark.parametrize("word,stemmed", [
    ("queries", "query"), ("indexes", "index"), ("classes", "class"), ("stores", "stor"),
    ("indexing", "index"), ("running", "run"), ("stopped", "stop"), ("shards", "shard"),
    ("status", "status"), ("analysis", "analysis"), ("ring", "ring"), ("used", "used"), ("tree", "tree"),
])
def test_stem(word, stemmed):
    assert stem(word) == stemmed


def test_index_and_query_forms_meet_on_the_same_term():
    assert analyze("Indexing Stores") == analyze("indexed store") == ["index", "stor"]


def test_stop_words_are_dropped_and_repeats_kept():
    assert analyze("the kafka and the kafka") == ["kafka", "kafka"]
    assert "the" in STOP_WORDS and analyze("the of and") == []

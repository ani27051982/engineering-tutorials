"""Unit: query normalisation and the decaying frequency aggregator (example 2).

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete import DAY_MS, SCALE, FrequencyAggregator, normalize, normalize_prefix

pytestmark = pytest.mark.unit

T0 = 1_767_571_200_000  # 2026-01-05 00:00 UTC


def test_normalize():
    assert normalize("  Weather   RADAR ") == "weather radar"
    assert normalize("What's new?") == "what's new"
    assert normalize("e-mail") == "e mail"
    assert normalize("Ünïcode Straße") == "ünïcode straße"
    assert normalize("?!") == ""
    assert len(normalize("x" * 80)) == 50


def test_normalize_keeps_the_marks_of_a_letter_and_one_form_per_word():
    assert normalize("मौसम") == "मौसम" and normalize("வானிலை") == "வானிலை"  # vowel signs belong to the word
    assert normalize("cafe\u0301") == normalize("caf\u00e9") == "caf\u00e9"  # the accent as a separate character
    assert normalize("I \u2764\ufe0f maps") == "i maps"  # the mark after an emoji belongs to no letter
    assert normalize("'Weather' o'neil's don't") == "weather o'neil's don't"  # quotes go, apostrophes stay


@pytest.mark.parametrize("raw", ["a" * 49 + " bcd", "a" * 49 + "'s", "\u0130stanbul", "''a'' '", "\ufb01\u0301 '\u0301x"])
def test_normalizing_twice_changes_nothing(raw):
    once = normalize(raw)
    assert once and normalize(once) == once


def test_normalize_prefix_keeps_a_meaningful_trailing_space():
    assert normalize_prefix("New ") == "new "
    assert normalize_prefix("New") == "new"
    assert normalize_prefix("   ") == ""


def test_counts_and_scores_without_decay():
    agg = FrequencyAggregator(decay=(1, 1), min_count=1)
    agg.ingest([(T0, "news"), (T0 + DAY_MS, "News"), (T0 + 2 * DAY_MS, " news "), (T0, "maps")])
    as_of = T0 + 2 * DAY_MS
    assert agg.counts(as_of) == {"news": 3, "maps": 1}
    assert agg.scores(as_of) == {"maps": SCALE, "news": 3 * SCALE}


def test_half_life_of_one_period_halves_each_day():
    agg = FrequencyAggregator(min_count=1)
    agg.ingest([(T0 + d * DAY_MS, f"q{d}") for d in range(7)])
    scores = agg.scores(T0 + 6 * DAY_MS)
    assert [scores[f"q{d}"] for d in range(7)] == [15, 31, 62, 125, 250, 500, 1_000]


def test_recent_burst_overtakes_older_bigger_burst_only_with_decay():
    log = [(T0, "world cup")] * 100 + [(T0 + 5 * DAY_MS, "weather radar")] * 30
    for decay, winner in [((1, 1), "world cup"), ((1, 2), "weather radar")]:
        agg = FrequencyAggregator(decay=decay)
        agg.ingest(log)
        assert agg.top(T0 + 5 * DAY_MS, 1)[0][0] == winner


def test_min_count_drops_rare_queries():
    agg = FrequencyAggregator(min_count=3)
    agg.ingest([(T0, "weather")] * 3 + [(T0, "wether")] * 2)
    assert set(agg.scores(T0)) == {"weather"}


def test_window_and_expire():
    agg = FrequencyAggregator(window_periods=2, min_count=1)
    agg.ingest([(T0, "old"), (T0 + DAY_MS, "mid"), (T0 + 2 * DAY_MS, "new")])
    as_of = T0 + 2 * DAY_MS
    assert set(agg.scores(as_of)) == {"mid", "new"}
    assert agg.history("mid", as_of) == [1, 0]
    assert agg.expire(as_of) == 1 and agg.expire(as_of) == 0


def test_future_lines_are_ignored_not_amplified():
    agg = FrequencyAggregator(min_count=1)
    agg.ingest([(T0 + 3 * DAY_MS, "later"), (T0, "now")])
    assert agg.scores(T0) == {"now": SCALE}


def test_record_returns_normalized_or_none():
    agg = FrequencyAggregator()
    assert agg.record(T0, "  Hello  World") == "hello world"
    assert agg.record(T0, "!!!") is None
    assert agg.ingested == 1 and agg.dropped == 1


def test_validation():
    for kwargs in [{"period_ms": 0}, {"window_periods": 0}, {"min_count": 0}, {"decay": (0, 2)},
                   {"decay": (3, 2)}]:
        with pytest.raises(ValueError):
            FrequencyAggregator(**kwargs)

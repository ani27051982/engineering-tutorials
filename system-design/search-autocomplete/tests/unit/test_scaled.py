"""Unit tests for ScaledAutocomplete: the read path through edge, cluster, trending, blocklist, history.

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete.aggregation import DAY_MS
from autocomplete.clock import FakeClock
from autocomplete.metrics import parse_prometheus_text
from autocomplete.scaled import ScaledAutocomplete
from autocomplete.service import AutocompleteService
from autocomplete.workload import DAY0_MS, query_log

pytestmark = pytest.mark.unit

START = DAY0_MS + 7 * DAY_MS - 3_600_000


@pytest.fixture
def svc():
    s = ScaledAutocomplete(FakeClock(START), shards=4, replicas_per_shard=2,
                           trending_kwargs={"bucket_ms": 10_000, "window_buckets": 6, "min_users": 3})
    s.ingest(query_log())
    s.rebuild()
    return s


def metrics(s):
    return parse_prometheus_text(s.registry.expose())


def test_nothing_is_served_before_the_first_build():
    s = ScaledAutocomplete(FakeClock(START))
    r = s.suggest("w")
    assert r["suggestions"] == [] and r["version"] is None


def test_suggest_matches_the_single_node_service_and_labels_the_source(svc):
    single = AutocompleteService(FakeClock(START))
    single.ingest(query_log())
    single.rebuild()
    for prefix in ("w", "how to", "pizz", "amzon", "zzzz"):
        want = [(x["query"], x["score"]) for x in single.suggest(prefix, 5)["suggestions"]]
        assert [(x["query"], x["score"]) for x in svc.suggest(prefix, 5)["suggestions"]] == want, prefix
    r = svc.suggest("w", 3)
    assert [(x["query"], x["score"], x["source"]) for x in r["suggestions"]] == [
        ("weather", 794_014, "index"), ("weather radar", 687_000, "index"), ("weather tomorrow", 96_233, "index")]
    assert r["version"] == 1 and r["shards"] and r["cache_control"] == "public, max-age=300"
    with pytest.raises(ValueError):
        svc.suggest("w", 11)


def test_short_prefixes_are_cached_at_the_edge_long_ones_are_not(svc):
    assert svc.suggest("we")["cache"] == "miss"
    assert svc.suggest("we")["cache"] == "hit"
    assert svc.suggest("weather r")["cache"] == "bypass"  # 9 characters: never stored at the edge
    svc.clock.advance(120_000)
    assert svc.suggest("we")["cache"] == "miss"  # the 2-character TTL ran out
    m = metrics(svc)
    assert m['suggest_requests_total{cache="hit"}'] == 1 and m['suggest_requests_total{cache="miss"}'] == 2


def test_a_user_with_history_gets_a_private_answer_with_their_searches_first(svc):
    svc.record("world cup tickets", user="ana")
    mine = svc.suggest("wo", 5, user="ana")
    assert mine["suggestions"][0]["query"] == "world cup tickets"
    assert mine["suggestions"][0]["source"] == "history"
    assert mine["cache_control"] == "private, max-age=0" and mine["cache"] == "bypass"
    shared = svc.suggest("wo", 5)
    assert "world cup tickets" not in [s["query"] for s in shared["suggestions"]]
    assert svc.edge.stats.bypassed == 1


def test_trending_reaches_answers_after_the_bucket_closes(svc):
    for u in ("a", "b", "c"):
        svc.record("Comet Atlas", user=u)
    assert svc.suggest("comet", user="x")["suggestions"] == []
    svc.clock.advance(10_000)
    got = svc.suggest("comet")["suggestions"]
    assert [(s["query"], s["source"]) for s in got] == [("comet atlas", "trending")]
    assert metrics(svc)["trending_suggestions_total"] == 1


def test_block_filters_at_once_and_purges_cached_answers(svc):
    before = svc.suggest("ne")
    assert "netflix" in [s["query"] for s in before["suggestions"]]
    out = svc.block("netflix")
    assert out == {"blocked": "netflix", "added": True, "purged": 1, "blocklist_version": 4}
    after = svc.suggest("ne")
    assert after["cache"] == "miss" and "netflix" not in [s["query"] for s in after["suggestions"]]
    assert metrics(svc)['blocked_suggestions_total{stage="query"}'] == 1


def test_rebuild_rollback_and_gauges(svc):
    svc.record("brand new query", user="u")
    for _ in range(5):
        svc.record("brand new query")
    svc.rebuild()
    assert svc.describe()["version"] == 2 and svc.describe()["previous"] == 1
    svc.suggest("w")
    rolled = svc.rollback()
    assert rolled["version"] == 1 and len(svc.edge) == 0  # rollback purges the edge
    m = metrics(svc)
    assert m["index_version"] == 1 and m["index_rollbacks_total"] == 1
    assert m['index_deploys_total{result="serving"}'] == 2 and m["index_queries"] == 72
    assert svc.stats()["published"] == [1, 2]

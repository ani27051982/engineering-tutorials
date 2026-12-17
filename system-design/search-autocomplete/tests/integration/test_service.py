"""Integration: log -> aggregation -> sharded tries -> ranked, typo-tolerant suggestions.

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete import DAY_MS, AutocompleteService, FakeClock, FrequencyAggregator, Suggester, Trie
from autocomplete.workload import DAY0_MS, keystrokes, query_log

pytestmark = pytest.mark.integration

AS_OF = DAY0_MS + 7 * DAY_MS - 1


@pytest.fixture(scope="module")
def log():
    return query_log()


@pytest.fixture
def service(log):
    svc = AutocompleteService(FakeClock(AS_OF), shards=4)
    svc.ingest(log)
    svc.rebuild()
    return svc


def test_sharded_service_answers_exactly_like_one_unsharded_trie(service, log):
    agg = FrequencyAggregator()
    agg.ingest(log)
    single = Suggester(Trie.from_scores(agg.scores(AS_OF), k=10))
    for query in ["weather radar", "world news", "how to cook rice", "stock market", "zoom", "amazon prime"]:
        for prefix in ["", *keystrokes(query)]:
            for typo in ("", "x"):
                got = service.suggest(prefix + typo, 5)["suggestions"]
                want = [s.as_dict() for s in single.suggest(prefix + typo, 5)]
                assert got == want, prefix + typo


def test_trending_query_appears_after_the_next_rebuild(service):
    clock = service.clock
    assert "solar eclipse" not in [s["query"] for s in service.suggest("so")["suggestions"]]
    for _ in range(400):
        service.record("Solar Eclipse")
    assert "solar eclipse" not in [s["query"] for s in service.suggest("so")["suggestions"]]  # not built yet
    clock.advance(1)
    v = service.rebuild()["version"]
    top = service.suggest("so")
    assert top["suggestions"][0]["query"] == "solar eclipse" and top["version"] == v == 2


def test_old_trends_fade_as_days_pass(service):
    first = [s["query"] for s in service.suggest("w", 5)["suggestions"]]
    assert "world cup final" in first
    service.clock.advance(7 * DAY_MS)  # a week with no searches: the whole window has expired
    service.rebuild()
    assert service.suggest("w")["suggestions"] == [] and service.stats()["queries"] == 0


def test_boundaries_are_rebalanced_on_rebuild_and_every_query_has_one_home(service):
    info = service.describe()
    assert info["boundaries"][0] == "" and len(info["boundaries"]) == 4
    assert sum(s["queries"] for s in info["shards"]) == info["queries"] == 72


def test_fixed_boundaries_and_routing_reported(log):
    svc = AutocompleteService(FakeClock(AS_OF), boundaries=["", "n"])
    svc.ingest(log)
    svc.rebuild()
    assert svc.suggest("w")["shards"] == ["shard-1"]
    assert svc.suggest("")["shards"] == ["shard-0", "shard-1"]
    assert svc.suggest("wetaher")["suggestions"][0]["query"] == "weather"


def test_empty_service_and_validation():
    svc = AutocompleteService(FakeClock(0))
    assert svc.suggest("a")["suggestions"] == [] and svc.suggest("a")["version"] == 0
    assert svc.rebuild()["queries"] == 0
    with pytest.raises(ValueError):
        svc.suggest("a", 0)
    with pytest.raises(ValueError):
        svc.suggest("a", 11)
    with pytest.raises(ValueError):
        AutocompleteService(shards=0)

"""Integration: the index lifecycle (``python -m autocomplete.lifecycle``) does what the README says.

The golden file pins every number; these tests name the claims.

Author: Animesh Kumar Dubey
"""

import pytest

from autocomplete.lifecycle import BOT_QUERY, run_lifecycle

pytestmark = pytest.mark.integration


@pytest.fixture(scope="module")
def life():
    return run_lifecycle()


def queries(answer):
    return [q for q, _, _ in answer["suggestions"]]


def test_breaking_news_trends_within_a_minute_and_bots_do_not(life):
    burst = life["burst"]
    assert queries(burst["sol_halfway"]) == []  # the minute is still open
    after = burst["sol_after_bucket_closed"]
    assert after["version"] == 1 and after["suggestions"][0][0] == "solar eclipse"
    assert after["suggestions"][0][2] == "trending"
    assert [t["query"] for t in burst["trending"]] == ["solar eclipse"]  # 300 bot searches, 3 users


def test_the_build_counts_searches_so_the_bots_get_in_until_blocked(life):
    assert queries(life["v2"]["fre"])[0] == BOT_QUERY
    assert life["block_at_query_time"]["purged_edge_answers"] >= 1
    assert BOT_QUERY not in queries(life["block_at_query_time"]["fre"])
    assert life["v6"]["removed_at_build"] == [BOT_QUERY]


def test_a_deploy_does_not_purge_the_edge_so_answers_are_stale_for_one_ttl(life):
    edge = life["v2"]["sol_from_edge"]
    assert edge["cache"] == "hit" and edge["version"] == 1


def test_bad_builds_are_refused_and_the_serving_version_stays(life):
    shrunk, older = life["rejected"]
    assert shrunk["result"] == older["result"] == "rejected"
    assert "shrank" in shrunk["problems"][0] and "older logs" in older["problems"][0]
    assert life["still_serving"] == 2


def test_rollback_restores_the_ranking_a_forced_bad_build_broke(life):
    assert queries(life["forced"]["w"])[0] == "washing machine"  # every score equal: alphabetical
    assert life["rollback"]["serving"] == 2 and queries(life["rollback"]["w"])[0] == "weather"
    results = [d["result"] for d in life["deploys"]]
    assert results == ["serving", "serving", "rejected", "rejected", "serving", "rolled_back_to", "serving"]


def test_metrics_saw_every_deploy_rollback_and_block(life):
    m = life["metrics"]
    assert m['index_deploys_total{result="serving"}'] == 4 and m['index_deploys_total{result="rejected"}'] == 2
    assert m["index_rollbacks_total"] == 1 and m["index_version"] == 6
    assert m['blocked_suggestions_total{stage="build"}'] == 1
    assert m['blocked_suggestions_total{stage="query"}'] >= 1


def test_rolling_restart_mixes_versions_and_pinning_does_not(life):
    rp = life["rolling_vs_pinned"]
    assert rp["old_boundaries"] != rp["new_boundaries"]
    assert rp["rolling_half_restarted"]["mixed_answers"] > 0
    assert rp["pinned"] == {"mixed_while_loading": 0, "mixed_after_flip": 0}
    ex = rp["rolling_half_restarted"]["example"]
    assert ex["got"] not in (ex["old"], ex["new"])

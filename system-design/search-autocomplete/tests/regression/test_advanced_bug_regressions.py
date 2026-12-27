"""Named regressions for the scaled design: each test is a bug that is easy to (re)introduce at scale.

Author: Animesh Kumar Dubey
"""

import json
from pathlib import Path

import pytest

from autocomplete.aggregation import DAY_MS, FrequencyAggregator
from autocomplete.client import ClientPolicy, requests_for_session
from autocomplete.clock import FakeClock
from autocomplete.cluster import DeployRejected, HedgePolicy, ServingCluster, direct_transport
from autocomplete.edge import EdgeCache
from autocomplete.lifecycle import rolling_vs_pinned
from autocomplete.safety import Blocklist
from autocomplete.scaled import ScaledAutocomplete
from autocomplete.snapshot import IndexBuilder
from autocomplete.trending import TrendingLayer
from autocomplete.workload import DAY0_MS, query_log

pytestmark = pytest.mark.regression

START = DAY0_MS + 7 * DAY_MS - 3_600_000
SCORES = {"car": 40, "card": 25, "care": 55, "cart": 70, "cat": 90, "dog": 60, "door": 30, "zebra": 5}
GOLDEN = Path(__file__).parent / "golden"


def service(**kw):
    s = ScaledAutocomplete(FakeClock(START), shards=4, replicas_per_shard=2, **kw)
    s.ingest(query_log())
    s.rebuild()
    return s


def test_rolling_flip_without_version_pinning_loses_a_query_that_moved_shard():
    """Bug: replicas were restarted one by one on a build with new shard ranges,
    and the router switched to the new ranges at once. A prefix whose queries
    moved shard went to a replica still on the old build, which had none of
    them: 'n' briefly suggested nothing. Requests are now pinned to one
    version and replicas flip together (blue-green)."""
    agg = FrequencyAggregator()
    agg.ingest(query_log())
    rp = rolling_vs_pinned(agg.scores(START), shards=4)
    assert rp["rolling_half_restarted"]["mixed_answers"] > 0
    assert rp["rolling_half_restarted"]["example"]["got"] == []  # 'n': nothing at all
    assert rp["pinned"] == {"mixed_while_loading": 0, "mixed_after_flip": 0}


def test_request_pinned_to_an_evicted_version_retries_on_the_new_version():
    """Bug: two deploys in quick succession evicted the version a request was
    pinned to; the replica answered "version not loaded" and the user got an
    error. The router now starts the request again on the serving version."""
    builder = IndexBuilder(2, k=5, boundaries=["", "d"])
    c = None
    fired = []

    def deploy_mid_request(replica, version, prefix, k, fuzzy, send_ms):
        if not fired:
            fired.append(True)
            c.deploy(builder.build(SCORES, 2, 2, 2))
            c.deploy(builder.build({**SCORES, "cat": 1}, 3, 3, 3))  # version 1 leaves every slot
        return direct_transport(replica, version, prefix, k, fuzzy, send_ms)

    c = ServingCluster(2, 2, transport=deploy_mid_request)
    c.deploy(builder.build(SCORES, 1, 1, 1))
    r = c.suggest("ca", 2)
    assert r.version == 3 and [s.query for s in r.suggestions] == ["cart", "care"]
    assert c.stats.version_retries == 1


def test_corrupt_replica_download_is_refused_and_old_version_keeps_serving():
    """Bug: a truncated snapshot download was loaded as is; one replica served
    an index with half its queries and nothing noticed. Every shard now carries
    a checksum that the replica checks before loading."""
    builder = IndexBuilder(2, k=5, boundaries=["", "d"])
    c = ServingCluster(2, 2)
    c.deploy(builder.build(SCORES, 1, 1, 1))
    good = builder.build({**SCORES, "cow": 10}, 2, 2, 2)
    c.transfer = lambda replica, trie: builder.build({"cat": 90}, 0, 0, 0).shards[0] if replica.name == \
        "shard-0/r1" else trie
    with pytest.raises(DeployRejected, match="checksum mismatch"):
        c.deploy(good)
    assert c.serving.version == 1 and all(c.suggest("c", 5).version == 1 for _ in range(4))


def test_out_of_order_build_with_older_watermark_is_rejected():
    """Bug: a delayed build job finished after a newer one and its deploy
    silently replaced fresher data with older data. Validation now compares
    log watermarks."""
    s = service()
    older = s.builder.build_from_log(s.aggregator, START - DAY_MS, s.store.next_version())
    s.store.publish(older)
    with pytest.raises(DeployRejected, match="older logs"):
        s.deploy(older.version)
    assert s.cluster.serving.version == 1


def test_personalized_response_is_never_cached_at_the_shared_edge():
    """Bug: the edge cache keyed answers by prefix only, so one user's history
    ('wo' -> 'world cup tickets for ana') was served to everyone. Requests that
    carry a user now skip the shared cache and answers are marked private."""
    s = service()
    s.record("world cup tickets for ana", user="ana")
    mine = s.suggest("wo", user="ana")
    assert mine["suggestions"][0]["query"] == "world cup tickets for ana"
    assert mine["cache_control"].startswith("private")
    for _ in range(2):
        shared = s.suggest("wo")
        assert "world cup tickets for ana" not in [r["query"] for r in shared["suggestions"]]
    assert all("for ana" not in r["query"] for v in s.edge._data.values() for r in v[1]["rows"])


def test_term_blocked_after_build_is_filtered_at_query_time_and_purged_from_edge():
    """Bug: a term blocked by the safety team stayed in suggestions until the
    next nightly build, and cached answers kept it for their whole TTL."""
    s = service()
    assert "netflix" in [r["query"] for r in s.suggest("n")["suggestions"]]
    s.block("netflix")
    for prefix in ("n", "ne", "netf"):
        assert "netflix" not in [r["query"] for r in s.suggest(prefix)["suggestions"]]
    s.rebuild()
    assert "netflix" not in s.cluster.serving.scores


def test_blocklist_matches_whole_words_so_scampi_is_not_scam():
    """Bug: substring matching blocked 'scampi recipe' and 'classic cars' (for
    'ass'). Terms now match whole words only."""
    bl = Blocklist(["scam", "ass"])
    assert not bl.blocks("scampi recipe") and not bl.blocks("classic cars")
    assert bl.blocks("crypto scam")


def test_one_account_searching_many_times_does_not_trend():
    """Bug: trending counted searches, so one script sending a query 500 times
    a minute put it on every user's screen. It now counts distinct users."""
    clock = FakeClock(0)
    t = TrendingLayer(clock, bucket_ms=60_000, min_users=20)
    for _ in range(500):
        t.record("buy followers cheap", "bot-1")
    clock.advance(60_000)
    assert t.trending() == []


def test_rollback_purges_edge_answers_from_the_bad_version():
    """Bug: after rolling back a bad build, the edge kept serving its answers
    for up to five minutes. Rollback now purges the edge (a deploy does not:
    the new answers are good, and a purge would send every cached prefix to the
    origin at once)."""
    s = service()
    flat = s.builder.build({q: 1 for q in s.cluster.serving.scores}, s.store.next_version(), START, START,
                           boundaries=list(s.cluster.serving.boundaries))
    s.store.publish(flat)
    s.deploy(flat.version, check=False)
    assert s.suggest("w")["suggestions"][0]["query"] != "weather"
    s.rollback()
    r = s.suggest("w")
    assert r["cache"] == "miss" and r["suggestions"][0]["query"] == "weather"


@pytest.mark.parametrize("purge", ["block", "rollback"])
def test_answer_computed_before_a_purge_is_not_stored_after_it(purge):
    """Bug: a cache fill that had read the index before a takedown (or a
    rollback) was stored after the purge, and the edge served the blocked query
    (or the bad build) for up to five more minutes."""
    s = service()
    flat = s.builder.build({q: 1 for q in s.cluster.serving.scores}, s.store.next_version(), START, START,
                           boundaries=list(s.cluster.serving.boundaries))
    s.store.publish(flat)
    s.deploy(flat.version, check=False)
    filter_, fired = s.blocklist.filter, []

    def purge_after_the_filter(rows, key):
        out = filter_(rows, key)
        if not fired:  # the answer is ready, but not stored yet
            fired.append(s.block("netflix") if purge == "block" else s.rollback())
        return out

    s.blocklist.filter = purge_after_the_filter
    assert s.suggest("ne")["cache_control"] == "no-store"  # no browser or CDN may keep it either
    after = s.suggest("ne")
    assert after["cache"] == "miss"
    if purge == "block":
        assert "netflix" not in [r["query"] for r in after["suggestions"]]
    else:
        assert after["version"] == 1
    assert s.suggest("ne")["cache"] == "hit"


def test_partial_answer_is_not_cached():
    """Bug: a shard that was out for one second left its empty answer at the
    edge (and in browsers) for the whole TTL after it had recovered."""
    s = service()
    replicas = s.cluster.replicas
    for r in replicas:
        r.up = False
    out = s.suggest("w")
    assert out["partial"] and out["suggestions"] == [] and out["cache_control"] == "no-store"
    for r in replicas:
        r.up = True
    after = s.suggest("w")
    assert after["cache"] == "miss" and after["suggestions"][0]["query"] == "weather"


def test_second_rollback_does_not_bring_the_bad_build_back():
    """Bug: a rollback made the bad build the new "previous" one, so a second
    POST /rollback (two people on call, a retry) put it back into service."""
    s = service()
    s.rebuild()
    assert s.rollback()["version"] == 1
    with pytest.raises(RuntimeError, match="no previous version"):
        s.rollback()
    assert s.cluster.serving.version == 1
    s.rebuild()
    assert s.rollback()["version"] == 1  # the next deploy makes a rollback possible again


def test_failed_deploy_does_not_take_the_rollback_away():
    """Bug: when one replica refused a corrupt download, the others had already
    overwritten the previous version, and until the next good deploy a rollback
    was refused."""
    s = service()
    s.rebuild()
    good = s.cluster.transfer
    s.cluster.transfer = lambda replica, trie: IndexBuilder(1).build({"x": 1}, 0, 0, 0).shards[0] \
        if replica.name == "shard-3/r1" else trie
    with pytest.raises(DeployRejected, match="checksum mismatch"):
        s.rebuild()
    s.cluster.transfer = good
    assert s.cluster.serving.version == 2 and s.rollback()["version"] == 1


def test_refused_builds_do_not_push_the_serving_build_out_of_the_store():
    """Bug: builds are published before they are validated, so five refused
    ones in a row deleted the serving build from the store."""
    s = service()
    s.rebuild()
    s.builder.shard_count = 3  # a misconfigured build job
    for _ in range(6):
        with pytest.raises(DeployRejected):
            s.rebuild()
    assert s.store.versions() == [1, 2, 4, 5, 6, 7, 8]  # previous, serving, and the newest five


def test_quotes_and_possessives_do_not_get_a_blocked_word_past_the_filter():
    """Bug: "'scam'" and "scam's" were other words than "scam", so they passed
    the blocklist at build time and at query time."""
    s = service()
    for q in ("crypto 'scam' alert", "crypto scam's victims", "crypto sc\u200dam",
              "crypto scam\ufe0f", "crypto sc\u034fam", "crypto scam\u3164"):
        for _ in range(5):
            s.record(q)
    s.rebuild()
    assert s.suggest("crypto")["suggestions"] == []


def test_dead_prefix_is_not_sent_again_for_every_extra_letter():
    """Bug: typing a 20-letter query nobody else searches sent 20 requests
    that all came back empty (and each one fanned out to every shard for
    typo corrections). The client now stops asking once a 3+ letter prefix
    came back empty, until the text stops extending it."""
    typed = "qwertyuiopasdfgh"
    session = [(i * 300, typed[: i + 1]) for i in range(len(typed))]
    got = requests_for_session(session, ClientPolicy(debounce_ms=0),
                               came_back_empty=lambda text: len(text) >= 3)
    assert [p for _, p in got] == ["q", "qw", "qwe"]


def test_hedging_never_spends_more_than_its_budget_even_when_everything_is_slow():
    """Bug: when a whole shard slowed down, every request crossed the p95 and
    was hedged, doubling the load on an already slow shard. Hedges now come
    from a budget of 5% of shard requests."""
    calls = [0]

    def degrading(replica, version, prefix, k, fuzzy, send_ms):
        calls[0] += 1
        return replica.suggest(version, prefix, k, fuzzy), 2.0 if calls[0] < 300 else 2.0 + calls[0] / 10

    hedge = HedgePolicy(min_samples=50, refresh_every=10)
    c = ServingCluster(1, 2, transport=degrading, hedge=hedge)
    c.deploy(IndexBuilder(1, k=5).build(SCORES, 1, 1, 1))
    for i in range(2_000):
        c.suggest("ca", 1)
    assert hedge.hedges * 100 <= 5 * hedge.shard_requests + 100
    assert c.stats.shard_requests <= 2_000 * 1.06


def test_edge_entry_expires_exactly_at_its_ttl():
    """Bug: TTLs were compared with >= on read, so an entry lived one tick
    past its TTL and two layers of caches added up to longer staleness than
    the README promised."""
    clock = FakeClock(0)
    c = EdgeCache(clock)
    c.put("w", 1, 300_000)
    clock.advance(299_999)
    assert c.get("w") == 1
    clock.advance(1)
    assert c.get("w") is None


def test_load_simulation_headline_numbers_hold():
    """The README's load-test claims, read from the golden file (no rerun)."""
    sim = json.loads((GOLDEN / "load_simulation.json").read_text())
    by = {r["config"]["name"]: r for r in sim["latency"]}
    for r in sim["latency"]:  # the pause is on the shard that really is the busiest
        assert r["slow_replica"] == [f"shard-{r['shard_qps'].index(r['shard_qps_max'])}/r1"]
    assert by["4 shards, edge cache"]["origin_per_s"] < 0.6 * by["4 shards, no edge cache"]["origin_per_s"]
    assert by["16 shards, edge cache, hedging"]["latency_ms"]["p999"] < \
        0.5 * by["16 shards, edge cache"]["latency_ms"]["p999"]
    assert by["4 shards, edge cache, hedging"]["hedged_pct"] <= 6
    fresh = {r["config"]["name"]: r for r in sim["freshness"]}
    assert fresh["+ trending layer, no edge cache"]["first_seen_s"]["4+"] < 90
    assert fresh["rebuild every 30 min only, edge cache"]["first_seen_s"]["4+"] > 1_000

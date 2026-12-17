"""The life of an index, step by step: build, trend, block, reject, roll back, roll out.

Run ``python -m autocomplete.lifecycle``. Everything runs on a fake clock, so
the output is the same on every machine; the regression suite stores it as
``golden/index_lifecycle.json``.

1. **Build v1** from seven days of query log (offline, decayed counts) and
   deploy it blue-green.
2. **Breaking news**: 60 people search "Solar Eclipse" in one minute while 3
   bot accounts send "free gift card" 100 times each. The trending layer
   counts *distinct users*, so the eclipse shows up a minute later (before any
   rebuild) and the bots do not.
3. **Rebuild v2**: the offline build counts *searches*, so the bots' query
   gets in. Blocking it at query time takes effect on the next request and
   purges the edge answers that showed it.
4. **Bad builds are refused**: a build that lost half its input (v3) and one
   built from older logs (v4) fail validation; v2 keeps serving.
5. **Rollback**: a broken build deployed without checks (v5) ranks everything
   equally; one flip brings v2 back, still loaded in the other slot.
6. **Build-time filter**: v6 leaves the blocked query out of the index.
7. **Why versions are pinned**: a rolling restart with moved shard ranges
   answers some prefixes from neither the old nor the new version.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from autocomplete.aggregation import DAY_MS
from autocomplete.clock import FakeClock
from autocomplete.cluster import DeployRejected, ServingCluster
from autocomplete.scaled import ScaledAutocomplete
from autocomplete.sharding import equal_letter_boundaries
from autocomplete.snapshot import IndexBuilder
from autocomplete.text import normalize_prefix
from autocomplete.workload import DAY0_MS, query_log

#: One hour before the end of day 7: every step stays inside the same decay period.
START_MS = DAY0_MS + 7 * DAY_MS - 3_600_000
NEWS_QUERY = "Solar Eclipse"
BOT_QUERY = "free gift card"
NEWS_USERS = 60
BOTS = 3
BOT_SEARCHES = 100


def _top(svc: ScaledAutocomplete, prefix: str, k: int = 5, user: str | None = None) -> dict:
    r = svc.suggest(prefix, k, user=user)
    return {"version": r["version"], "cache": r["cache"],
            "suggestions": [[s["query"], s["score"], s["source"]] for s in r["suggestions"]]}


def _try_deploy(svc: ScaledAutocomplete, version: int, check: bool = True) -> dict:
    try:
        svc.deploy(version, check=check)
        return {"version": version, "result": "serving", "problems": []}
    except DeployRejected as err:
        return {"version": version, "result": "rejected", "problems": err.problems}


def rolling_vs_pinned(scores: dict[str, int], shards: int = 4) -> dict:
    """Move the shard ranges between two versions; restart half the shards on the new one.

    Every prefix of every indexed query is asked three ways: from the old
    version alone, from the new version alone, and from the half-rolled
    cluster. An answer that equals neither is a mixed-version answer: the
    router already uses the new ranges, the replica still holds the old shard.
    With version pinning there is no half-rolled state to observe, because the
    new version loads into the idle slot and one pointer flip switches every
    request at once.
    """
    builder = IndexBuilder(shards, 10)
    old = builder.build(scores, 1, START_MS, START_MS)
    new = builder.build(scores, 2, START_MS, START_MS, boundaries=equal_letter_boundaries(shards))
    prefixes = sorted({q[:i] for q in scores for i in range(1, len(q) + 1)})

    def answers(cluster: ServingCluster) -> dict[str, list[str]]:
        return {p: [s.query for s in cluster.suggest(p, 5).suggestions] for p in prefixes}

    reference = {}
    for snap in (old, new):
        c = ServingCluster(shards, 2)
        c.deploy(snap)
        reference[snap.version] = answers(c)

    def mixed(got: dict[str, list[str]]) -> list[str]:
        return [p for p in prefixes if got[p] not in (reference[1][p], reference[2][p])]

    rolling = ServingCluster(shards, 2, pin_version=False)
    rolling.deploy(old)
    rolling.start_rolling(new)
    rolling.flip_replicas([r for g in rolling.groups[: shards // 2] for r in g], new.version)
    rolled = mixed(answers(rolling))

    pinned = ServingCluster(shards, 2)
    pinned.deploy(old)
    pinned.load_standby(new)  # loaded everywhere, not yet serving
    during = mixed(answers(pinned))
    pinned.flip(new)
    after = mixed(answers(pinned))

    example = rolled[0] if rolled else None
    return {
        "old_boundaries": list(old.boundaries),
        "new_boundaries": list(new.boundaries),
        "prefixes_checked": len(prefixes),
        "rolling_half_restarted": {"mixed_answers": len(rolled), "example": example and {
            "prefix": example, "old": reference[1][example], "new": reference[2][example],
            "got": answers(rolling)[example]}},
        "pinned": {"mixed_while_loading": len(during), "mixed_after_flip": len(after)},
    }


def run_lifecycle() -> dict:
    """Run every step; return what each one showed (deterministic)."""
    clock = FakeClock(START_MS)
    svc = ScaledAutocomplete(clock, shards=4, replicas_per_shard=2)
    svc.ingest(query_log())
    out: dict = {}

    # 1. offline build + blue-green deploy
    svc.rebuild()
    out["v1"] = {"queries": svc.cluster.serving.queries, "boundaries": list(svc.cluster.serving.boundaries),
                 "sol": _top(svc, "sol"), "fre": _top(svc, "fre")}

    # 2. breaking news and a bot farm, in the same minute
    clock.advance(60_000 - clock.now_ms() % 60_000)  # start of a trending bucket
    halfway = None
    for i in range(NEWS_USERS):
        if i == NEWS_USERS // 2:
            # 30 people so far, the bucket is still open. Asked with a user (no history),
            # so the request skips the edge and does not cache an empty answer for 60 s.
            halfway = _top(svc, "sol", user="reader")
        svc.record(NEWS_QUERY, user=f"user-{i}")
        for b in range(BOTS):
            for _ in range(BOT_SEARCHES // NEWS_USERS + (i < BOT_SEARCHES % NEWS_USERS)):
                svc.record(BOT_QUERY, user=f"bot-{b}")
        clock.advance(1_000)
    out["burst"] = {"news_searches": NEWS_USERS, "bot_searches": BOTS * BOT_SEARCHES, "bot_accounts": BOTS,
                    "sol_halfway": halfway}
    out["burst"]["sol_after_bucket_closed"] = _top(svc, "sol")  # cached at the edge for 60 s
    out["burst"]["trending"] = svc.trending.trending()

    # 3. rebuild: the build counts searches, so the bots' query is now in the index
    svc.rebuild()
    out["v2"] = {"queries": svc.cluster.serving.queries, "fre": _top(svc, "fre"),
                 "sol_from_edge": _top(svc, "sol")}  # deploys do not purge: still the v1 answer
    blocked = svc.block(BOT_QUERY)
    out["block_at_query_time"] = {"purged_edge_answers": blocked["purged"], "fre": _top(svc, "fre")}

    # 4. validation refuses bad builds; v2 keeps serving
    v2 = svc.cluster.serving
    half = dict(sorted(v2.scores.items())[: len(v2.scores) // 2])
    shrunk = svc.builder.build(half, svc.store.next_version(), clock.now_ms(), clock.now_ms())
    svc.store.publish(shrunk)
    older = svc.builder.build_from_log(svc.aggregator, START_MS - DAY_MS, svc.store.next_version())
    svc.store.publish(older)
    out["rejected"] = [_try_deploy(svc, shrunk.version), _try_deploy(svc, older.version)]
    out["still_serving"] = svc.cluster.serving.version

    # 5. a broken build forced through, then rolled back
    flat = svc.builder.build({q: 1_000 for q in v2.scores}, svc.store.next_version(), clock.now_ms(),
                             clock.now_ms(), boundaries=list(v2.boundaries))
    svc.store.publish(flat)
    out["forced"] = _try_deploy(svc, flat.version, check=False)
    out["forced"]["w"] = _top(svc, "w")
    rolled = svc.rollback()
    out["rollback"] = {"serving": rolled["version"], "w": _top(svc, "w")}

    # 6. the next build leaves the blocked query out
    clock.advance(60_000)
    svc.rebuild()
    snap = svc.cluster.serving
    out["v6"] = {"version": snap.version, "queries": snap.queries, "removed_at_build": list(snap.removed),
                 "previous": svc.cluster.previous.version}

    out["deploys"] = list(svc.cluster.deploys)
    out["metrics"] = {k: v for k, v in sorted(_metric_values(svc).items())
                      if k.startswith(("index_", "blocked_", "edge_", "trending_"))}

    # 7. rolling restart vs pinned versions
    out["rolling_vs_pinned"] = rolling_vs_pinned(dict(v2.scores))
    return out


def _metric_values(svc: ScaledAutocomplete) -> dict[str, float]:
    from autocomplete.metrics import parse_prometheus_text

    return parse_prometheus_text(svc.registry.expose())


def _fmt(rows: list[list]) -> str:
    return ", ".join(f"{q} ({src})" for q, _, src in rows) or "(nothing)"


def main() -> None:
    """Print each step of the lifecycle."""
    r = run_lifecycle()
    print("1. v1 built from the 7-day log:", r["v1"]["queries"], "queries, shard ranges", r["v1"]["boundaries"])
    print("   sol ->", _fmt(r["v1"]["sol"]["suggestions"]), "| fre ->", _fmt(r["v1"]["fre"]["suggestions"]))
    b = r["burst"]
    print(f"2. {b['news_searches']} people search {NEWS_QUERY!r}; {b['bot_accounts']} bots send "
          f"{BOT_QUERY!r} {b['bot_searches']} times")
    print("   sol, 30 s in (bucket still open) ->", _fmt(b["sol_halfway"]["suggestions"]))
    print("   sol, after the minute closed     ->", _fmt(b["sol_after_bucket_closed"]["suggestions"]))
    print("   trending:", [(t["query"], t["users"]) for t in b["trending"]] or "(nothing yet)")
    print("3. v2 rebuilt:", r["v2"]["queries"], "queries; fre ->", _fmt(r["v2"]["fre"]["suggestions"]))
    e = r["v2"]["sol_from_edge"]
    print(f"   sol -> edge {e['cache']}, version {e['version']} (an answer may be one TTL old after a deploy)")
    print(f"   block {BOT_QUERY!r}: purged {r['block_at_query_time']['purged_edge_answers']} edge answers; fre ->",
          _fmt(r["block_at_query_time"]["fre"]["suggestions"]))
    print("4. refused builds:")
    for d in r["rejected"]:
        print(f"   v{d['version']}: {'; '.join(d['problems'])}")
    print("   still serving v" + str(r["still_serving"]))
    print(f"5. v{r['forced']['version']} forced through without checks; w ->",
          _fmt(r["forced"]["w"]["suggestions"]))
    print(f"   rollback to v{r['rollback']['serving']}; w ->", _fmt(r["rollback"]["w"]["suggestions"]))
    print(f"6. v{r['v6']['version']}: {r['v6']['queries']} queries, removed at build: {r['v6']['removed_at_build']}")
    rp = r["rolling_vs_pinned"]
    print(f"7. shard ranges {rp['old_boundaries']} -> {rp['new_boundaries']}, {rp['prefixes_checked']} prefixes:")
    print(f"   rolling restart, half the shards on the new version: "
          f"{rp['rolling_half_restarted']['mixed_answers']} answers match neither version")
    ex = rp["rolling_half_restarted"]["example"]
    if ex:
        print(f"   e.g. {ex['prefix']!r}: old {ex['old']}, new {ex['new']}, got {ex['got']}")
    print(f"   pinned blue-green: {rp['pinned']['mixed_while_loading']} while loading, "
          f"{rp['pinned']['mixed_after_flip']} after the flip")


if __name__ == "__main__":
    main()

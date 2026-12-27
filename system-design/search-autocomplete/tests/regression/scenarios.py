"""Deterministic scenarios shared by the golden-file generator and its test.

``generate_golden.py`` writes each scenario to ``golden/<name>.json`` and
``test_golden.py`` recomputes and compares. A change to the ranking, the decay
arithmetic, the typo search or the shard boundaries shows up as a JSON diff:
exactly the changes that would silently reshuffle what millions of users see.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from autocomplete import (
    DAY_MS,
    AutocompleteService,
    FakeClock,
    FrequencyAggregator,
    PrefixRangeRouter,
    Suggester,
    Trie,
    balanced_boundaries,
    equal_letter_boundaries,
    normalize,
    one_edit_variants,
    prefixes_within_one_edit,
    shard_loads,
)
from autocomplete.lifecycle import run_lifecycle
from autocomplete.simulation import run_all
from autocomplete.workload import DAY0_MS, keystroke_stream, query_log

#: The moment every scenario looks at the log: the last millisecond of day 7.
AS_OF = DAY0_MS + 7 * DAY_MS - 1

SMALL = {"car": 40, "card": 25, "care": 55, "cart": 70, "cat": 90, "dog": 60, "door": 30}


def _suggestions(results) -> list[list]:
    return [[s.query, s.score, s.fuzzy] for s in results]


def _scores(decay=(1, 2)) -> tuple[FrequencyAggregator, dict[str, int]]:
    agg = FrequencyAggregator(decay=decay)
    agg.ingest(query_log())
    return agg, agg.scores(AS_OF)


def trie_topk():
    """A small trie with k=3: the cached list on every node of one path, before and after a demotion;
    then the cost of cached lookups vs a full subtree scan on the whole vocabulary."""
    trie = Trie.from_scores(SMALL, k=3)
    path = ["", "c", "ca", "car"]
    before = {p or "(root)": [[q, s] for q, s in trie.top(p)] for p in path}
    trie.set_score("cat", 10)
    after = {p or "(root)": [[q, s] for q, s in trie.top(p)] for p in path}
    _, scores = _scores()
    big = Trie.from_scores(scores, k=10)
    costs = []
    for prefix in ["", "w", "we", "wea", "s", "st", "how to", "zo"]:
        cached, cached_nodes = big.top_with_cost(prefix, 5)
        scanned, scan_nodes = big.scan(prefix, 5)
        assert cached == scanned
        costs.append({"prefix": prefix, "cached_nodes": cached_nodes, "scan_nodes": scan_nodes,
                      "top": [q for q, _ in cached]})
    return {"small": {"scores": SMALL, "k": 3, "path_before": before, "set_cat_to": 10, "path_after": after,
                      "stats": trie.stats()},
            "vocabulary": {"stats": big.stats(), "costs": costs}}


def decay_scores():
    """Seven days of log: what normalisation and min_count keep, and decayed vs plain ranking."""
    log = query_log()
    _, plain = _scores(decay=(1, 1))
    agg, decayed = _scores()
    distinct = len({normalize(q) for _, q in log} - {""})
    rank = lambda s: [[q, v] for q, v in sorted(s.items(), key=lambda kv: (-kv[1], kv[0]))]  # noqa: E731
    w_only = lambda s: rank({q: v for q, v in s.items() if q.startswith("w")})[:5]  # noqa: E731
    return {
        "log": {"lines": len(log), "days": 7, "distinct_raw": len({q for _, q in log}),
                "distinct_normalized": distinct, "kept_min_count_5": len(decayed)},
        "one_search_weight_by_age_days": [1_000 * 1 // 2 ** age for age in range(7)],
        "plain_top10": rank(plain)[:10],
        "decayed_top10": rank(decayed)[:10],
        "prefix_w": {"plain": w_only(plain), "decayed": w_only(decayed)},
        "per_day_counts": {q: agg.history(q, AS_OF) for q in ("world cup final", "weather radar", "weather",
                                                              "world news")},
    }


def ranked_suggestions():
    """The full service (4 balanced shards, rebuilt from the log) answering a set of keystrokes."""
    svc = AutocompleteService(FakeClock(AS_OF))
    svc.ingest(query_log())
    built = svc.rebuild()
    out = {}
    for prefix in ["", "w", "we", "wea", "weather ", "s", "sp", "how to", "pizz", "Pizza  N", "zo", "nw", "amzon"]:
        r = svc.suggest(prefix, 5)
        out[prefix] = {"normalized": r["prefix"], "shards": r["shards"],
                       "suggestions": [[s["query"], s["score"], s["fuzzy"]] for s in r["suggestions"]]}
    return {"boundaries": built["boundaries"], "queries": built["queries"], "suggest": out}


def typo_tolerance():
    """Prefixes with one typo: what the trie walk finds, its cost vs generating every variant."""
    _, scores = _scores()
    trie = Trie.from_scores(scores, k=10)
    suggester = Suggester(trie)
    out = {}
    for typed in ["amzon", "wetaher", "veather", "yotube", "netflx", "pyhton", "calcu", "weatherr", "nw", "qqqq"]:
        near, visited = prefixes_within_one_edit(trie, typed)
        out[typed] = {
            "exact": [q for q, _ in trie.top(typed, 5)],
            "within_one_edit": near,
            "trie_nodes_visited": visited,
            "naive_variants": len(one_edit_variants(typed)),
            "suggestions": _suggestions(suggester.suggest(typed, 5)),
        }
    return {"fuzzy_penalty": suggester.fuzzy_penalty, "min_length": suggester.min_fuzzy_length, "cases": out}


def shard_routing():
    """Equal letter ranges vs ranges balanced by score: queries and keystroke load per shard."""
    _, scores = _scores()
    stream = keystroke_stream()
    out = {}
    for name, boundaries in [("equal_letters", equal_letter_boundaries(4)),
                             ("balanced", balanced_boundaries(scores, 4))]:
        router = PrefixRangeRouter(boundaries, k=10)
        router.load(scores)
        load = shard_loads(router, stream)
        out[name] = {
            "boundaries": boundaries,
            "queries_per_shard": [len(s.trie) for s in router.shards],
            "score_per_shard_x1000": [sum(scores[q] for q, _ in s.trie.items()) // 1_000 for s in router.shards],
            "keystroke_load": load,
            # The same keystrokes with typo search on (the default): 3+ characters ask every shard.
            "keystroke_load_with_typo_search": shard_loads(router, stream, fuzzy=True),
            "routes": {p: router.shards_for_prefix(p) for p in ["", "a", "m", "mi", "s", "t", "w", "weather", "z"]},
        }
    return {"keystrokes": len(stream), "layouts": out}


def index_lifecycle():
    """Build, trending, blocklist, refused builds, rollback, build-time filter, rolling vs pinned."""
    return run_lifecycle()


def load_simulation():
    """Every table ``make load-test`` prints (virtual clock, seeded): latency per config, client
    policies, shard layouts and trending freshness. The README and docs/scaling.png use these numbers."""
    return run_all()


#: name -> function; one golden file per entry.
SCENARIOS = {
    "trie_topk": trie_topk,
    "decay_scores": decay_scores,
    "ranked_suggestions": ranked_suggestions,
    "typo_tolerance": typo_tolerance,
    "shard_routing": shard_routing,
    "index_lifecycle": index_lifecycle,
    "load_simulation": load_simulation,
}

"""``python -m stores.demo``: print the six worked examples (``make run-all`` runs it).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from stores.examples import cardinality, compression, distributed_search, ooo_and_rollups, search_segments, \
    tsdb_sharding


def main() -> None:
    """Print each example as a small table."""
    c = compression()
    print(f"1. Gorilla compression: {c['samples_per_series']} samples (one 2 h block at a 10 s scrape), raw "
          f"{c['raw_bytes_per_sample']} bytes a sample")
    print(f"   {'series':<34}{'bytes':>7}{'B/sample':>9}{'ratio':>7}  how the samples were encoded")
    for r in c["kinds"]:
        cases = ", ".join(f"{k} {v}" for k, v in r["cases"].items())
        print(f"   {r['series']:<34}{r['bytes']:>7,}{r['bytes_per_sample']:>9.3f}{r['ratio']:>7.2f}  {cases}")
    print(f"   mix of the five: {c['mix']['bytes_per_sample']} bytes a sample, {c['mix']['ratio']}x")
    for r in c["jitter"]:
        print(f"   slow counter, {r['timestamps']:<40} {r['bytes_per_sample']:.3f} B/sample "
              f"(dod 0: {r['cases'].get('dod_0', 0)}, 14-bit dod: {r['cases'].get('dod_14bit', 0)})")
    print("   samples per chunk: " + ", ".join(f"{r['samples_per_chunk']} -> {r['bytes_per_sample']} B"
                                               for r in c["chunk_length"]))

    k = cardinality()
    print(f"\n2. Cardinality: {k['scrapes']} scrapes at {k['interval_s']} s")
    print(f"   {'case':<48}{'series':>8}{'memory':>12}{'B/series':>9}{'B/sample':>9}{'postings':>9}"
          f"{'refused':>8}{'5xx query reads':>16}")
    for r in k["cases"]:
        print(f"   {r['case']:<48}{r['series']:>8,}{r['memory_bytes']['total']:>12,}{r['bytes_per_series']:>9,}"
              f"{r['chunk_bytes_per_sample']:>9.2f}{r['postings_lists']:>9,}{r['rejected_series_limit']:>8,}"
              f"{r['query_checkout_5xx']['postings']:>9,} postings")

    o = ooo_and_rollups()
    print("\n3. Late writes, duplicates, rollups and tiers")
    for case in o["ooo"]:
        print(f"   out-of-order window {case['ooo_window_min']} min:")
        for name, res in case["results"].items():
            print(f"     {name:<70} {res}")
    ri = o["rollup_input"]
    print(f"   {ri['days']} days at {ri['interval_s']} s: {ri['blocks']} blocks, {ri['rows_1m']:,} 1m rows, "
          f"{ri['rows_1h']} 1h rows")
    print(f"   {'query':<50}{'raw':>12}{'1m':>12}{'1h':>12}")
    for q in o["queries"]:
        def f(v):
            return "-" if v is None else (v if isinstance(v, str) else f"{v:,.4f}")
        print(f"   {q['query']:<50}{f(q['raw']):>12}{f(q['1m']):>12}{f(q['1h']):>12}")
    for s in o["storage"]:
        print(f"   {s['tier']:<22} {s['rows_per_day_per_series']:>5} rows, {s['bytes_per_day_per_series']:>6,} bytes "
              "a day per series")
    print("   tier: " + "; ".join(f"{t['query']} -> {t['tier']}" for t in o["tier_choice"]))

    t = tsdb_sharding()
    print(f"\n4. Sharding a TSDB: {t['series']:,} series on {t['shards']} shards")
    for r in t["strategies"]:
        fan = ", ".join(f"{k} {v}" for k, v in r["query_fanout"].items())
        print(f"   by {r['strategy']:<7} appends {r['appends_per_shard']} (max/mean {r['appends_max_over_mean']}, "
              f"right now {r['writes_now_max_over_mean']}); shards asked: {fan}")
    for m in t["add_shard"]:
        print(f"   {m['from']} -> {m['to']} shards: jump hash moves {m['jump_hash']:.1%}, hash mod n moves "
              f"{m['hash_mod_n']:.1%}")

    s = search_segments()
    n = s["nrt"]
    print(f"\n5. One search shard. Near real time (indexed at {n['indexed_at_ms']} ms, refresh every "
          f"{n['refresh_interval_ms']} ms): " + ", ".join(f"t={x['t_ms']} search {x['search_hits']} get "
                                                         f"{'yes' if x['realtime_get'] else 'no'}"
                                                         for x in n["timeline"]))
    for r in s["segments"]:
        print(f"   refresh {r['refresh_interval_ms']:>6,} ms: {r['segments_created']} segments, {r['merges']} merges "
              f"(write amplification {r['write_amplification']}), {r['segments_per_search_avg']} segments a search, "
              f"lag mean {r['freshness_lag_ms']['mean']:,} ms, max {r['freshness_lag_ms']['max']:,} ms")
    for r in s["tombstones"]["rows"]:
        print(f"   {r['state']:<44} docs in stats {r['docs_in_stats']:>5,}, df(kafka) {r['df_kafka']:>4}, live "
              f"matches {r['live_matches']:>4}, score of {s['tombstones']['probe']} {r['score_of_probe']}")
    for r in s["crash"]:
        print(f"   translog {r['durability']:<8} {r['acknowledged']:,} acknowledged, crash: {r['replayed']} replayed, "
              f"{r['lost']} lost, {r['documents_after_recovery']:,} documents after recovery")

    d = distributed_search()
    sk = d["idf_skew"]
    print(f"\n6. Distributed search. '{sk['query']}' over {sk['docs']:,} documents routed by tenant to 4 shards "
          "(docs, df of kafka): " + ", ".join(f"s{x['shard']} {x['docs']}/{x['df_kafka']}"
                                             for x in sk["kafka_docs_per_shard"]))
    print(f"   one shard (reference) top 3: {sk['reference_top10'][:3]}")
    for m in sk["modes"]:
        print(f"   {m['mode']:<22} top 3 {[x['id'] for x in m['top3']]}, overlap with the reference "
              f"{m['overlap_with_reference']}/10, {m['shard_requests']} shard requests")
    print("   top 10 from 8 shards: " + ", ".join(f"each shard returns {r['per_shard_k']} -> correct "
                                                  f"{r['correct_top10']} (missing {r['missing_from_top10']})"
                                                  for r in d["topk_merge"]["rows"]))
    rp = d["replicas"]
    for r in rp["searches"]:
        print(f"   between the replica's and the primary's refresh, preference {r['preference']:<11}: found "
              f"{r['found']}/20, result changed {r['result_changed_between_searches']} times")
    wf = rp["wait_for"]
    print(f"   refresh=wait_for: written at {wf['written_at_ms']} ms, returned at {wf['returned_at_ms']:,.0f} ms, "
          f"found in {wf['found_in_10_searches']}/10 searches")
    for r in d["failures"]["rows"]:
        print(f"   {r['case']:<36} hits {r['hits_total']:>5,}, shards failed {r['shards_failed']:>2}, retries "
              f"{r['retries']:>2}, took p50 {r['took_ms_p50']} ms, max {r['took_ms_max']} ms")
    for r in d["routing"]["rows"]:
        print(f"   routing {r['routing']:<38} docs per shard {r['docs_per_shard']} (max/mean {r['max_over_mean']})")
    sp = d["split"]
    print(f"   split 4 -> 8 shards: {sp['before']} -> {sp['after']}, new shard i is fed by old shards "
          f"{sp['old_shards_feeding_each_new_shard']}, same top 20 {sp['same_top20']}; hash mod n from 4 to 5 "
          f"would move {sp['docs_moving_shard_if_4_became_5']:.1%}")


if __name__ == "__main__":
    main()

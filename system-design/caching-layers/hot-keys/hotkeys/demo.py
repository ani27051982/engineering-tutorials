"""``python -m hotkeys.demo``: print the five worked examples (``make run-all`` runs it).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from hotkeys.examples import consistency, counters, detection, partitioning, rate_limiting


def _ms(v) -> str:
    return "never" if v is None else f"{v:,.1f} ms"


def main() -> None:
    """Print each example as a small table."""
    d = detection()
    a = d["accuracy"]
    print(f"1. Detection: {a['requests']:,} requests over {a['distinct_keys']:,} keys, 30% to one celebrity")
    print(f"   {'key':<12}{'exact':>8}{'count-min':>11}{'space-saving k=256':>20}")
    for r in a["top"]:
        print(f"   {r['key']:<12}{r['exact']:>8,}{r['count_min']:>11,}{r['space_saving_256']:>13,} "
              f"(+{r['space_saving_error']})")
    cm = a["count_min"]
    print(f"   count-min {cm['depth']}x{cm['width']} ({cm['memory_bytes']:,} bytes): mean over-count "
          f"{cm['mean_overcount']}, max {cm['max_overcount']} (bound e/width x N = {cm['bound_e_over_width_times_n']});"
          f" exact counters would take about {a['exact_memory_bytes']:,} bytes")
    for s in a["space_saving"]:
        print(f"   space-saving k={s['k']:<4} keys above N/k={s['guarantee_above']:,}: {s['keys_above']}, all monitored "
              f"{s['all_above_monitored']}; true top 10 monitored: {s['true_top10_monitored']}")
    print(f"   detection on one node (threshold {d['threshold_per_s']:.0f}/s = 20% of 1,000 ops/s):")
    for r in d["latency"]:
        print(f"   key at {r['key_rate_per_s']:>5,}/s, sample {r['sample_rate']:>5.0%}, window {r['window_ms']:>5,} ms: "
              f"detected after {_ms(r['detected_after_ms']):>9}, false alarms {r['false_alarms']}")

    p = partitioning()
    print(f"\n2. Partitioning: 6,000 reads/s Zipf over 20,000 keys, celebrity {p['celebrity_rate_per_s']:,.0f}/s "
          f"(50 x the top key's {p['top_normal_key_per_s']}/s), 16 nodes of 1,000 ops/s")
    for r in p["rings"]:
        print(f"   vnodes {r['vnodes']:>3}: keys max/mean {r['keys_max_over_mean']:.2f}, load max/mean "
              f"{r['load_max_over_mean_background']:.2f} without and {r['load_max_over_mean_with_celebrity']:.2f} "
              f"with the celebrity (busiest node at {r['busiest_utilisation']:.2f} of capacity)")
    for r in p["placements"]:
        print(f"   {r['placement']:<34} max/mean {r['max_over_mean']:>5.2f}, busiest {r['busiest_utilisation']:.2f}, "
              f"nodes holding the celebrity {r['shards_with_celebrity']}")
    s = p["add_shard"]
    print(f"   adding a 17th node moves {s['share_moved']:.1%} of keys (ideal {s['ideal_share']:.1%}); the celebrity "
          f"moves whole: {s['celebrity_owner_before']} -> {s['celebrity_owner_after']}")
    for r in p["resplit"]:
        copies = " ".join(str(x["copies"]) for x in r["timeline"])
        print(f"   re-splitting {'with' if r['hysteresis'] else 'without'} hysteresis: {r['changes']} changes; "
              f"copies each second: {copies}")

    c = consistency()
    print("\n3. What each read mitigation costs in freshness")
    n = c["near_cache"]
    print(f"   near cache (TTL {n['near_ttl_ms']} ms), reads after a write: "
          + ", ".join(f"+{r['ms_after_write']} ms v{r['version']} ({r['source']})" for r in n["reads"]))
    for r in c["split_copies"]:
        print(f"   {r['copies']} copies, update shed on {r['update_failed_on']}, session min version "
              f"{r['session_min_version']}: versions {''.join(str(v) for v in r['versions_seen'])}, "
              f"went back in time {r['went_back_in_time']} times")
    g = c["version_guard"]
    print(f"   late update v2 after v3 on a copy: plain set keeps v{g['plain_set']}, set-if-newer keeps "
          f"v{g['set_if_newer']}")
    rl = c["replica_lag"]
    print(f"   {rl['replicas']} replicas, lag {rl['lag_ms']} ms: "
          + ", ".join(f"+{r['ms_after_write']} ms old on {len(r['nodes_with_old_version'])}" for r in rl["reads"]))
    for mode, r in c["coalescing"].items():
        print(f"   100 simultaneous misses, coalescing {mode:<3}: {r['shard_operations']} node operations, "
              f"{r['ok']} ok, {r['shed']} shed")

    k = counters()
    lu = k["lost_updates"]
    print(f"\n4. A hot write key: {lu['read_modify_write']['likes_sent']:,} likes from two servers, "
          f"{lu['overlapping_pairs']} overlapping pairs")
    for mode in ("read_modify_write", "atomic_incr"):
        print(f"   {mode:<18} counted {lu[mode]['counted']:,}, lost {lu[mode]['lost']}")
    sh = k["sharded"]
    print(f"   {sh['likes']:,} likes on {sh['sub_counters']} sub-counters over {sh['nodes_used']} nodes: "
          f"{min(sh['per_sub_counter'])} to {max(sh['per_sub_counter'])} each, sum {sh['sum']:,}")
    for r in k["aggregation"]:
        print(f"   aggregate every {r['aggregate_every_ms']:>6,.0f} ms: count behind by {r['mean_behind']:,.0f} on "
              f"average (max {r['max_behind']:,}), {r['aggregation_reads_per_s']} aggregation reads/s")

    rl5 = rate_limiting()
    print(f"\n5. One client reads one key 3,000 times a second (limits: per key "
          f"{rl5['per_key_limit_per_s']:.0f}/s, per client and key {rl5['per_client_key_limit_per_s']:.0f}/s)")
    for r in rl5["runs"]:
        print(f"   limit {r['limit']:<15} abuser served {r['abuser_served']:>5,} of {r['abuser_sent']:,}, celebrity "
              f"fans served {r['celebrity_served']:>5,} of {r['celebrity_sent']:,}, hot keys {r['hot_keys']}, "
              f"copies of the abused key {r['copies_of_abused_key']}")


if __name__ == "__main__":
    main()

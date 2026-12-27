"""``python -m scaling.demo``: print the five worked examples (``make run-all`` runs it).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from scaling.examples import consistency, cost_and_availability, horizontal_scaling, partitioning, vertical_scaling


def main() -> None:
    """Print each example as a small table."""
    v = vertical_scaling()
    print("1. One box, more cores (requests/s; global lock, striped locks, striped in a flash sale)")
    rows = zip(*(v["curves"][k]["rows"] for k in ("global_lock", "striped_64", "striped_64_flash_sale")))
    for g, s, f in rows:
        print(f"   {g['cores']:>3} cores {g['throughput_per_s']:>9,.0f} {s['throughput_per_s']:>9,.0f} "
              f"{f['throughput_per_s']:>9,.0f}   lock wait per request {g['lock_wait_ms_per_request']:>7.3f} ms "
              f"(global)")
    for key in ("global_lock", "striped_64", "striped_64_flash_sale"):
        u = v["curves"][key]["usl"]
        print(f"   {key:<22} USL sigma {u['sigma']:.4f}, kappa {u['kappa']:.5f}, R^2 {u['r2']:.3f}, "
              f"peak {u['peak_n'] or '-'} cores")
    print("   box            vCPU  hit  global  striped     disk  network  bottleneck  write-heavy")
    for m in v["machines"]:
        print(f"   {m['box']:<14}{m['vcpus']:>5}{m['cache_hit_rate']:>5.2f}{m['global_lock_cores_per_s']:>8,.0f}"
              f"{m['striped_cores_per_s']:>9,.0f}{m['disk_per_s']:>9,.0f}{m['network_per_s']:>9,.0f}  "
              f"{m['read_heavy_bottleneck']:<11} {m['write_heavy_capacity_per_s']:,.0f} ({m['write_heavy_bottleneck']})")

    h = horizontal_scaling()
    print("\n2. Scaling out: cache hit rate per node (10,000 entries each) and where the bottleneck moves")
    for w in h["cache_walks"]:
        print(f"   {w['nodes']:>2} nodes {w['routing']:<16} hit {w['hit_rate']:.2f}, database reads per 1k requests "
              f"{w['db_reads_per_1k_requests']:>5.0f}, invalidations per order {w['invalidations_per_write']:>4.0f}, "
              f"copies of the hottest product {w['copies_of_hottest_product']}")
    for s in h["stages"]:
        limits = ", ".join(f"{k} {v:,.0f}" for k, v in s["limits_per_s"].items())
        print(f"   {s['stage']:<46} capacity {s['capacity_per_s']:>7,.0f}/s ({s['bottleneck']}; {limits})")
    for c in h["two_product_orders"]:
        print(f"   {c['shards']:>2} shards: {c['cross_shard_share']:.0%} of two-product orders span shards, "
              f"{c['messages_per_order']:.1f} messages per order")

    p = partitioning()
    print("\n3. From 4 to 5 nodes")
    for r in p["rebalance_4_to_5"]:
        print(f"   {r['scheme']:<42} moved {r['moved_share']:>6.1%}  busiest/mean {r['max_over_mean_after']:.2f}  "
              f"data moved at 100M products {r['moved_gb_at_100m_products']:>6.1f} GB")
    hp = p["hot_product"]
    print(f"   slots moved {p['slots_moved']} ({p['slots_moved_from']}); hot product: normal day busiest shard "
          f"{hp['normal_day_busiest_over_mean']:.2f}x mean, flash sale {hp['flash_sale_busiest_over_mean']:.2f}x, "
          f"stock split in 5 buckets {hp['stock_split_in_5_buckets_busiest_over_mean']:.2f}x")

    c = consistency()
    print("\n4. One primary against replicas 50 and 200 ms behind (1,000 sessions write, then read)")
    for r in c["read_after_write"]:
        print(f"   read {r['read_after_ms']:>5.0f} ms later, {r['policy']:<17} stale {r['stale_share']:>6.1%}, "
              f"served by the primary {r['reads_on_primary_share']:>6.1%}")
    print(f"   sessions that saw the price go back in time: {c['monotonic_reads']}")
    for f in c["failover"]:
        print(f"   failover to a replica {f['replica_lag_ms']:.0f} ms behind at {f['writes_per_s']:,} writes/s: "
              f"{f['acknowledged_writes_lost']} acknowledged writes lost")
    for lu in c["lost_update"]:
        print(f"   two orders for 2 of the last 3 units, {lu['nodes']} node(s), stripes={lu['stripes']}, "
              f"{'conditional' if lu['conditional_writes'] else 'plain'} write: {lu['orders_accepted']} accepted, "
              f"oversold {lu['oversold_units']}")

    e = cost_and_availability()
    print("\n5. Cost (illustrative prices) and availability")
    for plan in e["plans"]:
        v_, h_ = plan["vertical"], plan["horizontal"]
        vcost = f"${v_['usd_per_month']:,.0f}" if v_["possible"] else "impossible"
        hcost = f"${h_['usd_per_month']:,.0f}" if h_["possible"] else "impossible"
        print(f"   {plan['rps']:>7,}/s: vertical {vcost:<11} horizontal {hcost:<11} -> {plan['choice']}")
    for a in e["availability"]:
        print(f"   {a['setup']:<58} {a['nines']:>5.2f} nines, {a['downtime_min_per_year']:>7.1f} min/year")


if __name__ == "__main__":
    main()

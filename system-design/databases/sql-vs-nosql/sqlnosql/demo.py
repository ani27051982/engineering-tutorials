"""``python -m sqlnosql.demo``: print the five worked examples (``make run-all`` runs it).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from sqlnosql.examples import access_patterns, consistency, failures, scaling, schema_changes
from sqlnosql.models import MODELS


def _cell(c: dict) -> str:
    """``trips/reads/writes`` plus markers: ``s`` scatter, ``2p`` two-phase write."""
    mark = ("s" if c["scatter"] else "") + ("2p" if c["two_phase_write"] else "")
    return f"{c['round_trips']}/{c['reads']}/{c['writes']}{' ' + mark if mark else ''} {c['model_latency_ms']:.1f}ms"


def main() -> None:
    """Print each example as a small table."""
    a = access_patterns()
    ds = a["dataset"]
    print(f"1. Access patterns: {ds['users']} users, {ds['products']} products, {ds['orders']:,} orders "
          f"({ds['order_lines']:,} lines), {ds['reviews']} reviews, loaded into all four models")
    print("   cell = round trips/items read/items written, s = scatter (no partition key), "
          "2p = multi-item transaction, modelled latency")
    print(f"   {'access pattern':<38}" + "".join(f"{m:<24}" for m in MODELS) + "same")
    for c in a["cases"]:
        print(f"   {c['case']:<38}" + "".join(f"{_cell(c['models'][m]):<24}" for m in MODELS)
              + ("yes" if c["same_answer"] else "NO"))
    print("   items written per 2-line order: "
          + ", ".join(f"{m} {n}" for m, n in a["items_written_per_order"].items())
          + "; all four agree after the writes: " + str(all(a["agree_after_writes"].values())))

    c = consistency()
    print("\n2. Consistency: what each model guarantees")
    for r in c["all_or_nothing"]:
        print(f"   {r['model']:<30} crash mid-order: order visible {r['crashed_order_visible']}, stock leaked "
              f"{r['stock_taken_by_crashed_order']}; out-of-stock order leaked {r['stock_taken_by_rejected_order']}")
    g = c["gsi_lag"]
    print(f"   wide GSI (lag {g['lag_ms']:g} ms), top sellers after an order: "
          + ", ".join(f"+{r['ms_after_write']} ms {'sees it' if r['gsi_has_it'] else 'misses it'}" for r in g["reads"])
          + f" (base table stock {g['reads'][0]['base_table_stock']} at once)")
    lr = c["last_unit_race"]
    print(f"   last unit, two buyers: read-modify-write sold {lr['read_modify_write']['units_sold']}, "
          f"conditional write sold {lr['conditional']['units_sold']}")
    lu = c["lost_update"]
    print(f"   {lu['read_modify_write']['updates']} overlapping rating updates: plain write counted "
          f"{lu['read_modify_write']['counted']}, version condition counted {lu['versioned']['counted']} "
          f"({lu['versioned']['retries']} retries)")

    s = scaling()
    print("\n3. Scaling")
    for r in s["sharded_sql"]:
        bug = r["per_shard_top_n_merge"]
        print(f"   SQL sharded by user on {r['shards']:>2} shards: orders max/mean {r['orders_per_shard_max_over_mean']}"
              f", order history contacts {r['order_history_shards_contacted_mean']} shards, top sellers "
              f"{r['top_sellers_shards_contacted']} shards ({r['top_sellers_round_trips']} trips), 2PC on "
              f"{r['two_phase_commit_share']:.0%} of orders; per-shard top-n merge gives {bug['units']} "
              f"instead of {bug['correct_units']}")
    for r in s["rebalance"]:
        print(f"   {r['from_nodes']} -> {r['to_nodes']} nodes: hash ring moves {r['ring_moved']:.1%} of keys "
              f"(ideal {r['ideal']:.1%}), hash mod N moves {r['mod_n_moved']:.1%}")
    hp = s["hot_partition"]
    print(f"   wide, flash sale of {hp['runs'][0]['orders']:,} orders in 1 s, partition limit "
          f"{hp['partition_write_units_per_s']:,} write units/s (a transactional write takes 2):")
    for r in hp["runs"]:
        print(f"     {r['design']:<48} hottest {r['hottest_partition']:<18} {r['hottest_partition_units_per_s']:>5,}/s"
              f", throttled {r['throttled_orders']:>5,} orders, report {r['report_round_trips']} trips/"
              f"{r['report_reads']:,} reads")
    d = s["document_size"]
    print(f"   document: embedding orders in the user ({d['bytes_per_embedded_order']} bytes each) hits the "
          f"{d['limit_bytes']:,}-byte limit after {d['orders_embedded_before_limit']} orders (day "
          f"{d['day_limit_reached']} for {d['user']}); {d['product']} with all {d['product_reviews']} reviews "
          f"embedded is {d['product_doc_bytes_all_reviews_embedded']:,} bytes, with the newest 5 "
          f"{d['product_doc_bytes_subset']}")

    sc = schema_changes()
    af = sc["add_field"]
    print("\n4. Schema changes and ad-hoc queries")
    print(f"   add a field: sql ALTER TABLE {af['sql']['round_trips']} trip, {af['sql']['rows_rewritten']} rows "
          f"rewritten; document {af['document']['strategy']} ({af['document']['migrated']} of 120 migrated after "
          f"{af['document']['product_page_reads']:,} reads); wide backfill {af['wide']['round_trips']} trips, "
          f"{af['wide']['writes']} writes, {af['wide']['model_latency_ms']:.0f} ms")
    rn = sc["rename_product"]
    print(f"   rename {rn['product']}: " + "; ".join(
        f"{m} {v['stored_copies_of_name']} copies, old orders show '{v['old_orders_show']}'"
        for m, v in rn["models"].items()))
    for m, v in sc["adhoc_revenue_by_city"]["models"].items():
        print(f"   revenue by city, {m:<9} {v['how']:<66} {v['round_trips']} trips, {v['reads']:,} reads")

    f = failures()
    print("\n5. Failures")
    for m, r in f["idempotent_retry"].items():
        print(f"   {m:<9} client retries a timed-out order: with key {r['orders_with_key']} order, without "
              f"{r['orders_without_key']}")
    t = f["two_phase_commit_crash"]
    print(f"   2PC coordinator crash after the decision: participants {t['participants']} in doubt, reads "
          f"{t['order_visible_while_in_doubt']}; recovery {t['recovery']}")
    sl = f["slow_shard"]
    for r in sl["runs"]:
        print(f"   top sellers on 16 shards, {r['case']:<42} {r['result']:<8} {r['elapsed_ms']:>6.1f} ms "
              f"(healthy {r['healthy_elapsed_ms']:.0f} ms), timeouts {r['timeouts']}, missing {r['missing_shards']}")


if __name__ == "__main__":
    main()

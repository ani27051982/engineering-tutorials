"""``python -m amqp_broker.demo``: print the six worked examples (``make run-all`` runs it).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from amqp_broker.examples import durability, flow_control, ordering, queue_semantics, routing, topic_matching


def main() -> None:
    """Print each example as a small table."""
    print("1. Routing through every exchange type")
    r = routing()
    for p in r["publishes"]:
        where = ", ".join(p["queues"]) or ("returned to the publisher" if p["returned"] else "dropped")
        via = " (alternate exchange)" if p["via_alternate"] else ""
        key = p["routing_key"] or str(p["headers"])
        print(f"   {p['exchange']:<10}{key:<50} -> {where}{via}")

    print("\n2. Topic matching: trie against one regex per binding")
    t = topic_matching()
    for s in t["samples"]:
        print(f"   {s['routing_key'] or '(empty)':<22}matches {', '.join(s['matches'])}")
    rc = t["random_check"]
    print(f"   {rc['bindings']} random patterns x {rc['keys']:,} keys: {rc['mismatches']} disagreements")
    for row in t["scaling"]:
        print(f"   {row['bindings']:>6,} bindings: regex {row['regex_evaluations_per_message']:>6,} evaluations, "
              f"trie {row['trie_visits_per_message_mean']:>5.1f} node visits per message ({row['work_ratio']:g}x less work)")

    print("\n3. Queue semantics")
    q = queue_semantics()
    for s in q["prefetch_and_redelivery"]["steps"]:
        print(f"   {s['step']:<26}{ {k: v for k, v in s.items() if k != 'step'} }")
    ttl = q["ttl"]
    print(f"   per-message TTL at 1.2 s: {ttl['at_1200_ms']['per_message_ready']} still queued (short expired at 1.5 s "
          f"but waits behind 'long'); after 'long' is consumed: expired {ttl['after_head_consumed_at_2000_ms']['expired']}")
    for mode, m in q["max_length"].items():
        print(f"   x-max-length 3, {mode:<15}kept {m['kept']}, dead-lettered {m['dead_lettered']}, confirms {m['confirms']}")
    print(f"   priorities sent {[s['body'] for s in q['priority']['sent']]}, delivered {q['priority']['delivered']}")
    for h in q["retry_loop"]["hops"]:
        print(f"   retry loop at {h['at_ms']:>5,.0f} ms: retries {h['retries_so_far']}, {h['action']:<15}x-death {h['x_death']}")
    for name, p in q["poison_message"].items():
        print(f"   poison message, {name:<20}{p['deliveries']} deliveries, dead-lettered: {p['dead_lettered_reason']}")
    print(f"   TTL-only dead-letter cycle a -> b -> a: dropped {q['ttl_cycle']['dropped_as_cycle']} time(s) instead of looping")

    print("\n4. Durability")
    d = durability()
    for row in d["crash_matrix"]:
        print(f"   durable queue {str(row['durable_queue']):<6}persistent {str(row['persistent']):<6}"
              f"confirms {str(row['confirms']):<6}recovered {row['recovered']:>3}, republished {row['republished']:>2}, "
              f"lost {row['lost']:>3} of 100")
    for name, a in d["auto_ack"].items():
        print(f"   consumer dies after 3 of 10, {name:<11}back in queue {a['back_in_queue']}, lost {a['lost']}")
    for name, rep in d["replicated"].items():
        print(f"   {name:<32}confirmed {rep['confirmed']}, lost {rep['lost']} {rep['lost_confirmed'][:4]}"
              f"{'...' if rep['lost'] > 4 else ''}, unavailable {rep['unavailable_ms']:,.0f} ms")
    for rule, v in d["vote_rule"].items():
        print(f"   vote rule {rule:<11}new leader {v['new_leader']}, confirmed {v['confirmed']}, lost {v['lost_confirmed']}")

    print("\n5. Ordering and partitioning")
    o = ordering()
    for name, c in o["competing_consumers"].items():
        print(f"   {name:<50}{' '.join(c['completed'])}  ({c['inversions']} inversions)")
    a = o["add_a_queue"]
    print(f"   add a 5th queue: consistent hash moves {a['share_consistent_hash']:.1%} of {a['keys']:,} keys, "
          f"hash mod n moves {a['share_modulo']:.1%}")
    for name, r in o["rebalance"].items():
        print(f"   {r['key']} moves {r['from']} -> {r['to']}, {name:<15}processed {' '.join(r['processed'])}")

    print("\n6. Flow control")
    f = flow_control()
    al = f["memory_alarm"]
    print(f"   memory alarm at {al['watermark_bytes']:,} bytes: {al['accepted']} accepted, {al['blocked']} blocked, "
          f"events {al['events']}")
    rp = f["reject_publish"]
    print(f"   reject-publish (max 5): first 8 {rp['first_8_confirms']}, retry after 2 consumed "
          f"{rp['after_consuming_2_retry_o6_o7_o8']}")


if __name__ == "__main__":
    main()

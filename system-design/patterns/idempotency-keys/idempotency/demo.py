"""``python -m idempotency.demo``: print the five worked examples (``make run-all`` runs it).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from idempotency.examples import concurrent_duplicates, consumer_dedupe, crash_recovery, key_lifecycle, sharding


def main() -> None:
    """Print each example as a small table."""
    print("1. One key, from first use to expiry")
    for s in key_lifecycle()["steps"]:
        tag = " (replay)" if s["replayed"] else ""
        print(f"   {s['step']:<44}{s['client']:<8}{s['key']:<4}{s['status']}{tag:<10}"
              f"{s['transfer'] or s['error'] or '':<24}payouts {s['payouts']}, balance {s['balance']:,}")

    print("\n2. Five requests with one key while the first is inside the rail call")
    dup = concurrent_duplicates()
    for policy in ("reject", "wait"):
        d = dup[policy]
        print(f"   {policy:<8} statuses {d['statuses']}, replays {d['replayed']}, payouts {d['payouts']}")
    race = dup["replica_race"]
    print(f"   claim on a replica {race['lag_ms']} ms behind, duplicates {race['gap_ms']} ms apart: "
          f"{race['requests_that_ran']['check_then_insert_on_replica']} ran; compare-and-set on the primary: "
          f"{race['requests_that_ran']['compare_and_set_on_primary']} ran")

    print("\n3. A crash before every step")
    rec = crash_recovery()
    for r in rec["rows"]:
        print(f"   {r['crash']:<26}left at {r['left_at']:<18}{r['finisher']:<17}retry in lease {r['retry_within_lease']}, "
              f"final {r['final_status']}{' (replay)' if r['final_replayed'] else '':<10}payouts {r['payouts']}, "
              f"rail calls {r['rail_calls']}, balance {r['balance']:,}")
    print(f"   rail without a downstream key, crash before recording its answer: {rec['rail_without_downstream_key']['payouts']} payouts")
    t = rec["transient_rail_failure"]
    print(f"   rail down once: {t['first']} (left at {t['left_at']}), retry {t['retry']}, payouts {t['payouts']}")
    f = rec["fencing"]
    print(f"   stalled request after a takeover: {f['stalled_request_on_wake']}, payouts {f['payouts']}")

    print("\n4. Partitioning: where the key lives, and a rebalance from 4 to 5 shards")
    for p in sharding()["placement"]:
        if p["crash_at"] in ("none", "after_debit"):
            print(f"   {p['strategy']:<20}crash {p['crash_at']:<12}debits {p['debits']}, transactions {p['transactions']}, "
                  f"shards {p['shards_touched']}")
    for name, r in sharding()["rebalance"].items():
        print(f"   {name:<34}{r['slots_moved']} slots, {r['clients_moved']} clients moved; {r['retries']} retries: "
              f"{r['replayed']} replayed, {r['ran_again']} ran again ({r['extra_payouts']} extra payouts)")

    print("\n5. Consumer side: one at-least-once stream through five consumers")
    c = consumer_dedupe()
    print(f"   {c['messages']:,} messages, {c['deliveries']:,} deliveries ({c['duplicates']} duplicates)")
    for r in c["consumers"]:
        print(f"   {r['consumer']:<46}double effects {r['double_effects']:>4}, rows kept {r['max_rows']:>5}, "
              f"balances {'right' if r['balances_correct'] else 'WRONG'}")


if __name__ == "__main__":
    main()

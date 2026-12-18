"""``python -m bank.demo``: print the six worked examples (``make run-all`` runs it).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from bank.examples import anti_corruption, concurrency, ports_and_adapters, sharding, testing_pyramid, transactions


def main() -> None:
    """Print each example as a small table."""
    pa = ports_and_adapters()
    print(f"1. One script ({len(pa['script'])} commands) through the CLI adapter, five adapter sets chosen at startup")
    for r in pa["runs"]:
        same = "same answers" if r["same_outcomes_as_first"] and r["same_balances_as_first"] else "DIFFERENT"
        print(f"   {r['adapters']:<50}{same:<14}balances {r['balances']}, port calls {r['port_calls']}, "
              f"SQL statements {r['sql_statements']}")
    b = pa["boundary"]
    print(f"   import boundary: {b['files']} core files, {b['violations']} violations; core imports only "
          f"{', '.join(b['imports'])}")
    print("   a core module importing " + ", ".join(v["module"] for v in pa["boundary_bad_module"])
          + ": all caught")

    print("\n2. Concurrency: two tellers, a hot account, idempotent commands")
    c = concurrency()
    for r in c["lost_update"]:
        print(f"   {r['store']:<42}both read {r['both_read'][0]:,}, final {r['final_balance']:,} "
              f"(expected {r['expected_balance']:,}){'  LOST UPDATE' if r['lost_update'] else ''}")
    for r in c["hot_account"]:
        print(f"   {r['concurrent_debits']:>2} debits at once on one account: {r['commits_tried']} commits tried, "
              f"{r['conflicts']} conflicts, {r['work_per_debit']} commits per debit")
    for s in c["idempotency"]:
        print(f"   {s['step']:<30}{s['result']:<10}{s['code'] or '':<24}{'replayed' if s['replayed'] else ''}")
    d = c["concurrent_duplicates"]
    print(f"   two copies of one command at the same moment: debits applied {d['debits_applied']}, "
          f"same transfer id {d['same_transfer_id']}")

    print("\n3. Transactions across ports: outbox, notifier outage, cross-shard commit")
    t = transactions()
    for r in t["notify"]:
        print(f"   {r['mode']:<34}notifications {r['notifications']}, about transfers that never happened "
              f"{r['about_transfers_that_never_happened']}")
    for r in t["notifier_outage"]:
        print(f"   notifier {r['notifier']:<7} down: transfer {r['transfer']}, sent during outage "
              f"{r['dispatch_during_outage']['sent']}, after {r['dispatch_after']['sent']}, resend all: "
              f"{r['delivered']} -> {r['delivered_after_resending_everything']} delivered")
    for r in t["cross_shard"]:
        print(f"   {r['backend']:<7}{r['commit']:<42}money {r['money_before']:,} -> {r['money_after']:,} "
              f"(lost {r['money_lost']:,})")

    print("\n4. Anti-corruption layer in front of the legacy payment switch")
    a = anti_corruption()
    for r in a["translations"]:
        print(f"   {r['domain']:<32}{r['legacy_request']:<42}{r['legacy_answer']:<32}{r['domain_outcome']}")
    for r in a["timeout_then_resume"]:
        print(f"   timeout then resume, status query {'on ' if r['status_query_before_retry'] else 'off'}: "
              f"PAY calls {r['pay_calls']}, paid out {r['paid_out']:,} for a debit of {r['debited']:,}"
              f"{'  DOUBLE PAYOUT' if r['double_payout'] else ''}")
    for r in a["breaker"]:
        print(f"   30 s outage, breaker {'on ' if r['breaker'] else 'off'}: {r['switch_calls_during_outage']} calls "
              f"and {r['seconds_waited_during_outage']:.0f} s waited during the outage, {r['rejected_by_breaker']} "
              f"rejected at once, all resumed later: {r['resumed_after_outage']['completed']}")

    print("\n5. Sharding by account id: 4 shards, then a 5th added while the core keeps running")
    for r in sharding()["runs"]:
        rb, h = r["add_shard"], r["hot_account"]
        print(f"   {r['backend']:<7}{r['cross_shard_transfers']}/{r['transfers']} transfers cross shards; add shard: "
              f"{rb['slots_moved']} slots, {rb['accounts_moved']} accounts, {rb['rows_moved']} rows; retries "
              f"{r['retries_after_rebalance']['replayed']}/{r['retries_after_rebalance']['retried']} replayed; "
              f"hot slot busiest share {h['busiest_share_before']} -> {h['busiest_share_after']}")

    print("\n6. The same scenario at three test layers")
    for r in testing_pyramid()["layers"]:
        print(f"   {r['layer']:<18}{r['what_runs']:<46}port calls {r['port_calls']}, SQL {r['sql_statements']}, "
              f"HTTP {r['http_round_trips']}")


if __name__ == "__main__":
    main()

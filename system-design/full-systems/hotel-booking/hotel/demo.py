"""Print the six worked examples (the same data as ``tests/regression/golden/``).

Run with ``python -m hotel.demo`` (``make run-all`` does). Every number is
deterministic: virtual clocks and fixed seeds.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from hotel import examples


def _money(cents: int | None) -> str:
    return "-" if cents is None else f"{cents / 100:,.2f}"


def show_inventory_model(r: dict) -> None:
    print("1. Inventory model: one row per hotel, room type and night")
    for name, t in r["tables"].items():
        print(f"   {name:<15} key ({', '.join(t['primary_key'])}); {len(t['columns'])} columns")
    print(f"   indexes: {', '.join(r['indexes'])}")
    for q, plan in r["query_plans"].items():
        print(f"   {q:<32} {' | '.join(plan)}")
    c = r["check_constraint"]
    print(f"   CHECK total_reserved <= total_inventory + overbook_allowance (here {c['limit']}); one more: "
          f"{c['next_increment']}")
    m = r["multi_night"]
    print(f"   {m['stay']}:")
    for k in ("one night per transaction (bug)", "every night in one transaction"):
        v = m[k]
        print(f"     {k:<34} reserved {v['reserved'] or 'nothing'}, failed on {v['failed']}, "
              f"Friday counter +{v['friday_reserved']}, nights with drift {v['drift_nights']}")


def show_last_room(r: dict) -> None:
    print("\n2. The last room: two guests, one room, four strategies")
    for name, run in r["two_guests_last_room"].items():
        print(f"   {name:<12} booked {run['booked']}, oversold {run['oversold']}, conflicts {run['conflicts']}, "
              f"round trips {run['round_trips']}")
        for ev in run["trace"]:
            print(f"      {ev['t_ms']:>5.2f} ms  {ev['guest']}: {ev['event']}")
    print("   Under contention (virtual ms):")
    print(f"   {'strategy':<12}{'guests':>7}{'rooms':>6}{'booked':>7}{'oversold':>9}{'conflicts':>10}"
          f"{'gave up':>8}{'round trips':>12}{'p50':>8}{'p99':>8}{'max wait':>9}")
    for x in r["under_contention"]:
        lat = x["latency_ms"]
        print(f"   {x['strategy']:<12}{x['guests']:>7}{x['rooms_left']:>6}{x['booked']:>7}{x['oversold']:>9}"
              f"{x['conflicts']:>10}{x['gave_up']:>8}{x['round_trips']:>12}{lat['p50']:>8.1f}{lat['p99']:>8.1f}"
              f"{x['max_lock_wait_ms']:>9.1f}")


def show_overbooking(r: dict) -> None:
    s = r["setup"]
    print(f"\n3. Overbooking: {s['capacity']} rooms, no-show rate {s['no_show_rate']:.0%}, rate "
          f"{_money(s['rate_cents'])}, a walk costs {_money(s['walk_cost_cents'])}")
    print(f"   {'allowance':>9}{'booked':>8}{'shows':>8}{'walks':>8}{'P(walk)':>9}{'empty':>7}{'net':>14}")
    for x in r["curve"]:
        print(f"   {x['allowance']:>9}{x['booked']:>8}{x['expected_shows']:>8.2f}{x['expected_walks']:>8.3f}"
              f"{x['p_any_walk']:>9.1%}{x['expected_empty_rooms']:>7.2f}{_money(x['net_cents']):>14}")
    b = r["best"]
    print(f"   best allowance {b['allowance']}: net {_money(b['net_cents'])}, {b['expected_walks']} walks per night, "
          f"P(any walk) {b['p_any_walk']:.1%}")
    mc = r["monte_carlo"]
    print(f"   Monte Carlo through the store: sold {mc['sold']}, one more refused by {mc['raw_increment_after_full_refused_by']};"
          f" {mc['nights']:,} nights, mean walks {mc['mean_walks']}, nights with a walk {mc['share_of_nights_with_walks']:.1%}")
    print("   best allowance by no-show rate and walk cost:")
    for x in r["sensitivity"]:
        print(f"     no-show {x['no_show_rate']:.0%}, walk {_money(x['walk_cost_cents']):>8}: allowance "
              f"{x['best_allowance']}, walks {x['expected_walks']}")


def show_search_cache(r: dict) -> None:
    print("\n4. Search: cache per city and night, refreshed by events")
    for x in r["search_cost"]:
        print(f"   {x['where']:<36} {x['results']} results, {x['shards_asked']} shards asked, "
              f"{x['rows_read']} rows read {x['rows_per_shard'] or ''}")
    print(f"   {'stale cache run':<26}{'bookings':>9}{'confirmed':>10}{'sold out':>9}{'stale':>7}{'share':>8}")
    for x in r["stale_cache"]:
        print(f"   {x['name']:<26}{x['reservations']:>9}{x['confirmed']:>10}{x['sold_out']:>9}"
              f"{x['sold_out_stale_cache']:>7}{x['stale_share']:>8.2%}")
    for k, v in r["reordered_events"].items():
        print(f"   reordered events, {k:<16} delivered {v['delivered']}: cache shows {v['cache_shows']}, "
              f"truth {v['truth']}")
    ryw = r["read_your_writes"]
    print(f"   my bookings after {ryw['reservation']} (replica {ryw['replica_lag_s']} s behind):")
    for x in ryw["reads"]:
        print(f"     t+{x['t_after_booking_s']:.1f} s {x['consistency']:<17} answered by {x['answered_by']:<8} "
              f"sees {x['bookings_seen']}")


def show_channels(r: dict) -> None:
    s = r["setup"]
    print(f"\n5. Channel manager: {s['capacity']} rooms for {s['night']}, {s['arrivals_per_s']} requests/s for "
          f"{s['duration_s']:g} s, direct site plus two OTAs")
    print(f"   {'setup':<42}{'confirmed':>10}{'walked':>7}{'unsold':>7}{'refused w/ rooms':>17}{'sync calls':>11}"
          f"{'oversell window':>17}")
    for x in r["runs"]:
        w = x["oversell_window_s"]
        print(f"   {x['name']:<42}{x['confirmed']:>10}{x['walked']:>7}{x['unsold_rooms']:>7}"
              f"{x['turned_away_with_rooms_left']:>17}{x['sync_calls']:>11}"
              f"{w['ota_a']:>8.1f}/{w['ota_b']:<6.1f}s")


def show_booking_flow(r: dict) -> None:
    print("\n6. Booking flow: hold, pay, confirm, idempotency, cancellation, date changes")
    for x in r["steps"]:
        print(f"   {x['step']:<42} {x['status']} {'(replayed) ' if x['replayed'] else ''}{x['result']}"
              f"{' ' + x['reservation'] if x['reservation'] else ''}, charged {_money(x['charged_cents'])}, "
              f"Friday sellable after {x['sellable_friday_after']}")
    t = r["payment_timeout"]
    a, b = t["status_query_and_same_key"], t["blind_retry_gateway_without_keys"]
    print(f"   payment timeout (charge went through): status query + same key: {a['charges']} charge, "
          f"{_money(a['charged_cents'])} charged; blind retry without keys: {b['charges']} charges, "
          f"{_money(b['charged_cents'])} for a {_money(b['amount_cents'])} stay")
    h = r["hold_expiry"]
    print(f"   hold expiry: sellable {h['sellable_before']}, {h['while_held']} while held, sweeper released "
          f"{h['swept']}, {h['sellable_after_sweep']} again; a late confirm gets {h['late_confirm']} "
          f"{h['late_confirm_error']}")
    for x in r["cancellation_policy"]:
        print(f"   cancel on {x['cancelled_on']} ({x['days_before']:>2} days before, {x['payment']:<12}): "
              f"{x['status']} {x['rule']:<12} fee {_money(x['fee_cents']):>7}, refund {_money(x['refund_cents']):>7},"
              f" kept {_money(x['net_charged_cents'])}")
    for x in r["modifications"]:
        print(f"   {x['change']:<58} {x['status']} {x['result']}; booking {x['booking_after']}")
    print(f"   audit: {r['audit']}")


def main() -> None:
    show_inventory_model(examples.inventory_model())
    show_last_room(examples.last_room())
    show_overbooking(examples.overbooking())
    show_search_cache(examples.search_cache())
    show_channels(examples.channels())
    show_booking_flow(examples.booking_flow())


if __name__ == "__main__":
    main()

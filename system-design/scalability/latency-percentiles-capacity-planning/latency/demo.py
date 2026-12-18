"""``python -m latency.demo``: print the six worked examples (``make run-all`` runs it).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from latency.examples import aggregation, capacity_plan, coordinated_omission, measuring, queueing, tail_at_scale


def _measuring() -> None:
    m = measuring()
    print("1. Measuring: why averages lie, and what each structure costs")
    print(f"   {'distribution':<52}{'mean':>8}{'p50':>8}{'p95':>8}{'p99':>8}{'max':>8}  within 20% of mean")
    for r in m["averages"]:
        print(f"   {r['name']:<52}{r['mean_ms']:>8.1f}{r['p50_ms']:>8.1f}{r['p95_ms']:>8.1f}{r['p99_ms']:>8.1f}"
              f"{r['max_ms']:>8.1f}  {r['share_within_20_percent_of_mean']:.1%}")
    d = m["dataset"]
    print(f"   {d['samples']:,} samples: {d['mix']}")
    print(f"   {'structure':<34}{'memory':>10}{'p50':>9}{'p99':>9}{'p99.9':>9}{'p99.99':>9}{'max error':>11}")
    for r in m["structures"]:
        v = r["values_ms"]
        print(f"   {r['structure']:<34}{r['memory_bytes']:>10,}{v['p50']:>9.2f}{v['p99']:>9.2f}{v['p99.9']:>9.1f}"
              f"{v['p99.99']:>9.1f}{r['max_relative_error']:>11.2%}")
    lay = m["layout"]
    print(f"   log-linear, 2 digits: {lay['buckets_by_digits']['2']:,} counters, {lay['memory_bytes_by_digits']['2']:,} "
          f"bytes with 1 sample or {d['samples']:,}; error bound {lay['relative_error_bound']:.2%}")


def _aggregation() -> None:
    a = aggregation()
    print("\n2. Aggregation: hosts, shards, windows, clocks")
    for h in a["hosts"]:
        print(f"   {h['case']}: host p99s {', '.join(f'{v:,.0f}' for v in h['host_p99_ms'].values())} ms; "
              f"average {h['average_of_host_p99_ms']:,.1f}, max {h['max_of_host_p99_ms']:,.1f}, merged "
              f"{h['merged_histogram_p99_ms']:,.1f}, exact {h['exact_pooled_p99_ms']:,.1f} ms")
    s = a["shards"]
    for label in ("before", "after"):
        r = s[label]
        utils = " ".join(f"{x['utilisation']:.2f}" for x in r["shards"])
        print(f"   shards {label:<6} utilisation {utils}; global p99 {r['global_p99_ms']:.1f} ms; hottest shard "
              f"{r['hottest_shard']} has {r['hottest_share_of_requests']:.0%} of requests and "
              f"{r['hottest_share_of_slowest_1_percent']:.0%} of the slowest 1%")
    rb = s["rebalance"]
    print(f"   rebalance to {rb['target_utilisation']:.0%}: {len(rb['moves'])} tenants moved "
          f"({rb['moved_share_of_load']:.1%} of the load)")
    w = a["windows"]
    print(f"   regression after 60 min (10% of requests at 600 ms): p99 last 60 s {w['p99_last_60s_ms']:,.0f} ms, "
          f"last 300 s {w['p99_last_300s_ms']:,.0f} ms, since start {w['p99_since_start_ms']:,.1f} ms; delta of "
          f"snapshots {w['delta_of_cumulative_snapshots']['p99_ms']:,.0f} ms")
    cr = w["counter_reset"]
    print(f"   restart at minute {cr['restart_at_min']}: {cr['buckets_that_went_down']} buckets went down, reset "
          f"detected {cr['reset_detected']}, {cr['samples_lost_between_last_scrape_and_restart']:,} samples since the "
          "last scrape are gone")
    for label in ("host clocks in sync", "host B 25 s ahead"):
        ws = a["clocks"][label]
        print(f"   {label:<20} " + "; ".join(f"{x['window']}: p99 {x['p99_ms']:,.0f} ms, {x['samples_above_500_ms']:,} "
                                             f"above 500 ms" for x in ws))
    sc = a["clocks"]["service_check"]
    print(f"   the service refuses a batch 25 s in the future ({sc['timestamp_25s_ahead']}), accepts 4 s "
          f"({sc['timestamp_4s_ahead']})")


def _co() -> None:
    c = coordinated_omission()
    print(f"\n3. Coordinated omission: {c['server']['stall']}, {c['server']['rate_per_s']:.0f} requests/s for "
          f"{c['server']['duration_s']:.0f} s")
    print(f"   {'measurement':<66}{'count':>7}{'mean':>8}{'p50':>8}{'p99':>10}{'p99.9':>10}")
    for r in c["stall"]:
        print(f"   {r['name']:<66}{r['count']:>7,}{r['mean_ms']:>8.2f}{r['p50_ms']:>8.2f}{r['p99_ms']:>10.2f}"
              f"{r['p99.9_ms']:>10.2f}")
    print("   open vs closed on one worker at 1,000/s capacity (closed: think 50 ms)")
    for r in c["open_vs_closed"]["rows"]:
        o, cl = r["open"], r["closed"]
        print(f"   offered {r['offered_per_s']:>5}/s  open: {o['throughput_per_s']:>6,.0f}/s p99 {o['p99_ms']:>8,.1f} ms "
              f"max queue {o['max_in_system']:>5,}   closed ({cl['users']} users): {cl['throughput_per_s']:>5,.0f}/s "
              f"p99 {cl['p99_ms']:>6.1f} ms max queue {cl['max_in_system']}")


def _tail() -> None:
    t = tail_at_scale()
    print("\n4. Tail at scale")
    print("   fan-out N: share of requests slower than a leaf's p99 = 1 - 0.99^N: "
          + ", ".join(f"N={r['fanout']} {r['share_of_requests_slower_than_leaf_p99']:.1%}" for r in t["math"]))
    for s in t["simulation"]:
        print(f"   simulated N={s['fanout']:<4} root p50 {s['root_p50_ms']:>7,.1f} ms, p99 {s['root_p99_ms']:>7,.1f} ms; "
              f"slow roots {s['share_of_roots_slow']:.1%} (predicted {s['predicted_share_of_roots_slow']:.1%})")
    for r in t["hedging"]:
        print(f"   {r['utilisation']:.0%} busy, {r['name']:<14} p50 {r['p50_ms']:>5.2f} p99 {r['p99_ms']:>6.1f} "
              f"p99.9 {r['p99_9_ms']:>6.1f} ms, copies {r['copies_sent_per_request']:.2f}, extra work "
              f"{r['extra_work']:.1%}")


def _queueing() -> None:
    q = queueing()
    print("\n5. Queueing (times in multiples of the mean service time)")
    for r in q["mmc"]:
        if r["utilisation"] in (0.5, 0.7, 0.8, 0.9):
            ll = r["littles_law"]
            print(f"   M/M/{r['workers']} at {r['utilisation']:.0%}: mean {r['mean_response_formula']:.2f} (sim "
                  f"{r['mean_response_simulated']:.2f}), p99 {r['p99_response_formula']:.2f} (sim "
                  f"{r['p99_response_simulated']:.2f}); L sampled {ll['items_in_system_sampled']:.2f} vs lambda x W "
                  f"{ll['arrival_rate_x_response']:.2f}")
    print("   max utilisation with p99 under 10 x service: "
          + ", ".join(f"{r['workers']} workers {r['max_utilisation_for_p99_under_10x_service']:.0%}"
                      for r in q["pooling"]))
    u = q["usl"]
    print(f"   USL fit on N <= 32: sigma {u['sigma']:.4f}, kappa {u['kappa']:.5f}, peak at N = "
          f"{u['predicted_peak_concurrency']:.1f} ({u['predicted_peak_per_s']:,.0f}/s); measured best N = "
          f"{u['measured_best_concurrency']} ({u['measured_best_per_s']:,.0f}/s)")


def _capacity() -> None:
    c = capacity_plan()
    p = c["plan"]
    i = p["per_instance"]
    print("\n6. Capacity plan and error budget")
    print(f"   forecast {p['forecast_peak_qps']:,.0f} qps, design {p['design_peak_qps']:,.0f}, per region "
          f"{p['per_region_qps']:,.0f} ({p['per_region_qps_in_failover']:,.0f} with a region down)")
    print(f"   per instance {i['capacity']:.1f}/s ({i['max_utilisation_for_slo']:.0%} of {i['throughput_at_100_percent']:.0f}"
          f"/s, limited by {i['limited_by']}); {p['instances_per_region']} per region, {p['instances_total']} in total")
    print(f"   normal peak {p['normal_peak']['utilisation']:.0%} busy, p99 {p['normal_peak']['p_latency_ms']:.0f} ms; "
          f"region and instance down {p['region_down_and_one_instance_down']['utilisation']:.0%}, p99 "
          f"{p['region_down_and_one_instance_down']['p_latency_ms']:.0f} ms; naive plan "
          f"{p['naive_plan']['instances_total']} instances, p99 {p['naive_plan']['p_latency_ms']:,.0f} ms")
    b = c["error_budget"]
    print(f"   SLO {b['slo']:.1%} over {b['days']} days: {b['bad_requests']:,.0f} bad requests or "
          f"{b['full_outage_minutes']:.1f} minutes of full outage")
    for pol in c["alerting"]["policies"]:
        parts = []
        for r in pol["incidents"]:
            name = r["incident"].split(":")[0]
            if r["paged_after_min"] is not None:
                parts.append(f"{name} paged after {r['paged_after_min']} min (page outlived it by "
                             f"{r['page_still_firing_after_end_min']} min)")
            elif r["first_alert_after_min"] is not None:
                parts.append(f"{name} {r['first_alert_severity']} after {r['first_alert_after_min']} min")
            else:
                parts.append(f"{name} no alert")
        print(f"   {pol['policy']}: alert episodes {pol['alert_episodes']}, noise {pol['noise_episodes']}")
        print(f"      {'; '.join(parts)}")


def main() -> None:
    """Print every example."""
    _measuring()
    _aggregation()
    _co()
    _tail()
    _queueing()
    _capacity()


if __name__ == "__main__":
    main()

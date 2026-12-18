"""``python -m autoscaler.demo``: print the six worked examples (all deterministic).

The same data is stored in ``tests/regression/golden/*.json`` and checked by
the regression suite; the README quotes it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from autoscaler import examples


def _lat(lat: dict) -> str:
    return f"{lat['p50']:>8,.0f}{lat['p99']:>8,.0f}"


def _run_header(label: str, width: int) -> None:
    print(f"{label:<{width}}{'inst-h':>8}{'p50':>8}{'p99':>8}{'dropped':>9}{'peak':>6}{'up/down':>9}")


def _run_row(name: str, r: dict, width: int) -> None:
    ev = r["scale_events"]
    print(f"{name:<{width}}{r['instance_hours']:>8.2f}{_lat(r['latency_ms'])}{r['dropped']:>9,}{r['peak_ready']:>6}"
          f"{ev['up']:>5}/{ev['down']:<3}")


def show_decisions() -> None:
    d = examples.decisions()
    print("1. One decision at a time: the formulas, the rules and the stabilisation windows")
    print(f"{'case':<48}{'policy':<22}{'ready/active':>13}{'->':>5}  reason")
    for c in d["target_tracking"]:
        print(f"{c['case']:<48}{c['policy']:<22}{c['ready']:>6}/{c['active']:<6}{c['recommended']:>5}  {c['reason']}")
    print("\n   10 instances, what each rule asks for:")
    print(f"   {'CPU':>6}{'threshold 70/30':>17}{'step':>7}{'target 60%':>12}")
    for r in d["rules_at_10_instances"]:
        print(f"   {r['cpu']:>6.0%}{r['threshold']:>17}{r['step']:>7}{r['target_60']:>12}")
    s = d["stabilisation"]
    print(f"\n   Recommendations every 15 s: {s['recommendations']}")
    for name, steps in s.items():
        if name != "recommendations":
            print(f"   {name:<36} desired: {[x['desired'] for x in steps]}")
    for name, trace in d["flash_traces"].items():
        print(f"\n   Flash crowd at 600 s, {name}:")
        print(f"   {'t':>6}{'metric':>9}{'recommended':>13}{'desired':>9}  action")
        for x in trace:
            print(f"   {x['t']:>6.0f}{x['value']:>9.3f}{x['recommended']:>13}{x['from']:>4} ->{x['to']:>3}  {x['action']}")


def show_metric_choice() -> None:
    m = examples.metric_choice()
    w = m["workload"]
    print(f"\n2. Which metric: an IO-bound service ({w['cpu_s']:g} s CPU and {w['io_s']:g} s waiting per request, "
          f"{w['slots']} slots, {w['cores']:g} cores); {w['shape']}. Full slots = {w['rps_per_instance_at_full_slots']:g} "
          f"req/s at only {w['cpu_at_full_slots']:.0%} CPU.")
    _run_header("policy", 44)
    for r in m["runs"]:
        _run_row(r["policy"], r, 44)


def show_stabilization() -> None:
    s = examples.stabilization()
    print(f"\n3. Flapping and slow reaction: {s['shape']}; policy {s['policy']}")
    print(f"{'configuration':<38}{'inst-h':>8}{'p99':>8}{'dropped':>9}{'up':>5}{'down':>6}{'reversals':>11}"
          f"{'launches':>10}")
    for r in s["runs"]:
        ev = r["scale_events"]
        print(f"{r['config']:<38}{r['instance_hours']:>8.2f}{r['latency_ms']['p99']:>8,.0f}{r['dropped']:>9,}"
              f"{ev['up']:>5}{ev['down']:>6}{ev['reversals']:>11}{r['launches']:>10}")


def show_predictive_scheduled() -> None:
    p = examples.predictive_scheduled()
    f = p["forecast"]
    print(f"\n4. Predictive and scheduled scaling. Seasonal forecast from {f['history_days']} earlier days, "
          f"error (MAPE) {f['mape']:.1%}:")
    print("   " + "  ".join(f"{b['actual_rps']:.0f}/{b['forecast_rps']:.0f}" for b in f["blocks"])
          + "  (actual/forecast req/s per 150 s block)")
    print(f"{'daily shape, policy':<44}{'boot':>6}{'inst-h':>8}{'p50':>8}{'p99':>8}{'dropped':>9}{'peak':>6}")
    for r in p["daily"]:
        print(f"{r['policy']:<44}{r['boot_s']:>5.0f}s{r['instance_hours']:>8.2f}{_lat(r['latency_ms'])}"
              f"{r['dropped']:>9,}{r['peak_ready']:>6}")
    k = p["flash_known_in_advance"]
    print(f"\n   A 10x flash crowd known in advance (needs {k['needed_at_peak']} instances at the peak):")
    _run_header("   policy", 50)
    for r in k["runs"]:
        _run_row("   " + r["policy"], r, 50)


def show_limits_and_scale_in() -> None:
    li = examples.limits_and_scale_in()
    print("\n5. Limits and safe scale-in")
    print("   min 2, max 40: " + ", ".join(f"asked {c['asked']} -> set {c['set']}" for c in li["clamp_min_2_max_40"]))
    print(f"   Flash crowd above the cap:\n   {'max':>5}{'queue':>7}{'queue s':>9}{'served':>9}{'shed':>8}"
          f"{'timed out':>11}{'p50':>8}{'p99':>8}{'inst-h':>8}")
    for r in li["above_max"]:
        print(f"   {r['max']:>5}{r['queue_limit']:>7,}{r['queue_seconds_at_max']:>9.1f}{r['served']:>9,}{r['shed']:>8,}"
              f"{r['timed_out']:>11,}{_lat(r['latency_ms'])}{r['instance_hours']:>8.2f}")
    print("   Scale-in with 10 s requests in flight:")
    for r in li["draining"]:
        print(f"   {r['config']:<30} lost {r['lost']:>4}  instance-hours {r['instance_hours']:.3f}")
    v = li["victims"]
    print(f"   Victims: {v['before']}: " + ", ".join(f"{k} {s}" for k, s in v["after"].items()))
    for name, x in li["lost_update"].items():
        steps = "; ".join(f"{s['writer']} read gen {s['read_generation']}, wrote {s['wrote']}: {s['result']}"
                          for s in x["steps"])
        print(f"   {name}: {steps}. Final desired {x['final_desired']}, launched {x['launched']}")


def show_partitions() -> None:
    p = examples.partitions()
    w = p["workload"]
    print(f"\n6. A partitioned consumer group: {w['base_msgs_per_s']:g} msg/s, {w['burst']}, "
          f"{w['consumer_capacity_msgs_per_s']:g} msg/s per consumer, KEDA-style target lag {w['lag_per_consumer']:,} "
          f"per consumer, rebalance pause {w['rebalance_pause_s']} s")
    print("   12 partitions, uniform load: " + ", ".join(
        f"{r['consumers']} consumers -> {r['sustainable_msgs_per_s']:g}/s ({r['idle']} idle)"
        for r in p["uniform_load_ceiling"]))
    print(f"{'configuration':<46}{'cons-h':>8}{'idle-h':>8}{'paused s':>10}{'moves':>7}{'peak lag':>10}"
          f"{'drained after':>15}")
    for r in p["runs"]:
        drained = "never" if r["lag_drained_after_burst_s"] is None else f"{r['lag_drained_after_burst_s']:.0f} s"
        print(f"{r['name']:<46}{r['consumer_hours']:>8.2f}{r['idle_consumer_hours']:>8.2f}"
              f"{r['paused_partition_s']:>10,.0f}{r['partitions_moved']:>7}{r['peak_lag']:>10,}{drained:>15}")


def main() -> None:
    show_decisions()
    show_metric_choice()
    show_stabilization()
    show_predictive_scheduled()
    show_limits_and_scale_in()
    show_partitions()


if __name__ == "__main__":
    main()

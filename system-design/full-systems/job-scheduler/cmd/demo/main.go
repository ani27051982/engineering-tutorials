// Command demo walks through every worked example of the lesson and prints
// what happens. The examples run on a virtual clock and are the same
// scripts as the golden files in tests/regression/golden, so the output
// never changes. Each example checks its own headline claim and the
// command exits with status 1 if one does not hold.
//
//	go run ./cmd/demo          # or: make demo (make run-all runs it too)
//
// Author: Animesh Kumar Dubey
package main

import (
	"encoding/json"
	"fmt"
	"os"
	"strconv"
	"strings"

	"tutorials/system-design/full-systems/job-scheduler/internal/scenarios"
)

var failures []string

func check(ok bool, what string) {
	mark := "ok  "
	if !ok {
		mark = "FAIL"
		failures = append(failures, what)
	}
	fmt.Printf("   [%s] %s\n", mark, what)
}

// view turns a scenario result into plain maps and slices.
func view(v any) any {
	b, err := json.Marshal(v)
	if err != nil {
		panic(err)
	}
	var out any
	if err := json.Unmarshal(b, &out); err != nil {
		panic(err)
	}
	return out
}

// get walks a dotted path ("a.0.b") through maps and slices.
func get(v any, path string) any {
	for _, part := range strings.Split(path, ".") {
		switch x := v.(type) {
		case map[string]any:
			v = x[part]
		case []any:
			i, err := strconv.Atoi(part)
			if err != nil || i < 0 || i >= len(x) {
				return nil
			}
			v = x[i]
		default:
			return nil
		}
	}
	return v
}

func num(v any, path string) float64 {
	f, _ := get(v, path).(float64)
	return f
}

func str(v any, path string) string {
	s, _ := get(v, path).(string)
	return s
}

func main() {
	g := scenarios.Quick()

	fmt.Println("== 1. cron parser, time zones and daylight saving")
	c := view(g["cron_and_dst"])
	for _, e := range get(c, "expressions").([]any) {
		fmt.Printf("   %-24s %-17s -> %s\n", str(e, "expr"), str(e, "zone"), str(e, "next.1"))
		fmt.Printf("   %24s %17s    (%s)\n", "", "", str(e, "note"))
	}
	for _, d := range get(c, "dst_days").([]any) {
		fmt.Printf("   %s %s (%s): %v hours, hourly job %v runs, 02:30 job at %s, 01:30 job at %s\n",
			str(d, "zone"), str(d, "date"), str(d, "change"), num(d, "hours_in_day"), num(d, "hourly_job_runs"),
			str(d, "job_0230"), str(d, "job_0130"))
	}
	check(str(c, "dst_days.0.job_0230") == "03:00 EDT", "a 02:30 job runs once, at 03:00 EDT, on the spring-forward day")
	check(str(c, "dst_days.1.job_0230") == "02:30 EST", "a 02:30 job runs once on the fall-back day")
	check(num(c, "dst_days.1.hourly_job_runs") == 25, "an hourly job runs 25 times on the 25-hour day")

	fmt.Println("\n== 2. the double fire: an expired lease and a fencing token")
	f := view(g["fencing_double_fire"])
	for _, line := range get(f, "variants.0.timeline").([]any) {
		fmt.Println("   ", line)
	}
	for _, v := range get(f, "variants").([]any) {
		fmt.Printf("   %-58s runs for 10:00: %v, effects: %v, zombie commit: %s\n", str(v, "variant"),
			num(v, "runs_for_10_00"), num(v, "effects_for_10_00"), str(v, "zombie_commit"))
	}
	check(num(f, "variants.0.runs_for_10_00") == 2 && num(f, "variants.0.effects_for_10_00") == 2, "without any guard the 10:00 run fires twice and its effect happens twice")
	check(num(f, "variants.3.runs_for_10_00") == 1 && strings.Contains(str(f, "variants.3.zombie_commit"), "fenced"), "with the fencing token the zombie's commit is rejected")

	fmt.Println("\n== 3. retries, timeouts, the dead-letter queue and exactly-once effects")
	r := view(g["retries_and_exactly_once"])
	for _, j := range get(r, "jobs").([]any) {
		var outs []string
		for _, a := range get(j, "attempts").([]any) {
			outs = append(outs, fmt.Sprintf("#%v %s-%s %s", num(a, "attempt"), str(a, "start"), str(a, "end"), str(a, "outcome")))
		}
		fmt.Printf("   %-17s -> %-9s effects %v: %s\n", str(j, "job"), str(j, "final_state"), num(j, "effects_applied"), strings.Join(outs, "; "))
	}
	fmt.Printf("   without the execution record, crash-before-ack applies its effect %v times\n", num(r, "bug_without_execution_record.effects_applied"))
	check(num(r, "jobs.2.effects_applied") == 1, "a worker that dies after the effect and before the ack: redelivered, effect applied once")
	check(str(r, "jobs.1.final_state") == "dead", "a job that always fails ends in the dead-letter queue")
	check(num(r, "bug_without_execution_record.effects_applied") == 2, "without the execution record the redelivery repeats the effect")

	fmt.Println("\n== 4. misfire policies and the catch-up storm")
	m := view(g["misfire_and_catch_up"])
	for _, p := range get(m, "policies").([]any) {
		fmt.Printf("   %-14s runs after recovery %v, missed times dropped %v\n", str(p, "policy"), get(p, "runs_after_recovery"), num(p, "missed_times_dropped"))
	}
	fmt.Printf("   fire_all with concurrency forbid, runs of 5 min: %v\n", get(m, "one_at_a_time.runs_after_recovery"))
	for _, s := range get(m, "storm").([]any) {
		fmt.Printf("   smear %-5s peak queue %5v, on-time runs p99 lateness %6.1f s\n", str(s, "smear"), num(s, "peak_queued"), num(s, "on_time_lateness_11_00_to_11_20.p99_s"))
	}
	check(str(m, "one_at_a_time.runs_after_recovery.3") == "11:00:00 (catch-up, started 11:23:00)", "fire_all with forbid runs every missed time, one after another")
	check(num(m, "storm.1.peak_queued") < num(m, "storm.0.peak_queued")/2, "smearing the catch-up over 10 minutes cuts the peak queue by more than half")

	fmt.Println("\n== 5. fairness between tenants and the midnight herd")
	fm := view(g["fairness_and_midnight"])
	for _, x := range get(fm, "fairness").([]any) {
		fmt.Printf("   %-32s small tenants p99 %5.0f s, bulk tenant p99 %5.0f s\n", str(x, "mode"), num(x, "small_tenants_lateness.p99_s"), num(x, "bulk_tenant_lateness.p99_s"))
	}
	for _, x := range get(fm, "midnight").([]any) {
		fmt.Printf("   window %-5s peak queue %5v, strict jobs p99 %4.0f s, flexible jobs p99 vs their planned time %.1f s\n",
			str(x, "flexible_jobs_window"), num(x, "peak_queued"), num(x, "strict_lateness.p99_s"), num(x, "flexible_lateness_vs_planned.p99_s"))
	}
	for _, x := range get(fm, "overlap").([]any) {
		fmt.Printf("   concurrency %-8s runs at once at most %v, %v\n", str(x, "policy"), num(x, "max_runs_at_once"), get(x, "runs_by_state"))
	}
	check(num(fm, "fairness.1.small_tenants_lateness.p99_s") < num(fm, "fairness.0.small_tenants_lateness.p99_s"), "weighted fair queuing keeps small tenants on time behind a bulk tenant")
	check(num(fm, "overlap.1.max_runs_at_once") == 1, "concurrency forbid never overlaps runs")

	fmt.Println("\n== 6. a DAG workflow")
	w := view(g["workflow_dag"])
	fmt.Println("  ", str(w, "dag"))
	for _, k := range []string{"success", "transform_b_always_fails"} {
		var steps []string
		for _, s := range get(w, k+".steps").([]any) {
			steps = append(steps, str(s, "step")+"="+str(s, "state"))
		}
		fmt.Printf("   %-25s %s: %s\n", k, str(w, k+".state"), strings.Join(steps, ", "))
	}
	check(str(w, "success.state") == "succeeded", "the DAG runs extract, both transforms in parallel, load, report")
	check(str(w, "transform_b_always_fails.steps.3.state") == "upstream_failed", "a dead step marks everything downstream upstream_failed")

	fmt.Println("\n== 7. partitioning and the stale read")
	p := view(g["partitioning_and_consistency"])
	fmt.Printf("   rendezvous hashing moves %v of 64 partitions when a node joins, modulo moves %v\n", num(p, "rendezvous.moved_when_sched_5_joins"), num(p, "modulo.moved_when_sched_5_joins"))
	fmt.Printf("   busiest partition / mean: by job id %.2f, by tenant %.2f\n", num(p, "skew_by_job_id.max_over_mean"), num(p, "skew_by_tenant.max_over_mean"))
	fmt.Printf("   pause during a fire, without the version check: %v runs created after the pause; with it: %v\n",
		num(p, "pause_race_without_version_check.runs_created_after_pause"), num(p, "pause_race_with_version_check.runs_created_after_pause"))
	check(num(p, "pause_race_with_version_check.runs_created_after_pause") == 0, "the version check stops a paused job from firing")

	fmt.Println("\n== 8. the due index: 100,000 jobs")
	d := view(g["due_index"])
	for _, x := range get(d, "results").([]any) {
		fmt.Printf("   %-34s %10.1f entries examined per tick\n", str(x, "index"), num(x, "examined_per_tick"))
	}
	check(num(d, "results.0.examined_per_tick") > 20*num(d, "results.2.examined_per_tick"), "minute buckets read more than 20 times fewer rows than a scan of every job")

	if len(failures) > 0 {
		fmt.Fprintf(os.Stderr, "\ndemo: %d checks failed\n", len(failures))
		os.Exit(1)
	}
	fmt.Println("\nOK: every example ran and every check held")
}

// Command demo walks through every worked example of the lesson and prints
// what happens, then runs the HTTP service on loopback with its workers held
// busy on purpose, so each admission decision can be shown and checked.
//
//	go run ./cmd/demo          # or: make demo (make run-all runs it too)
//
// The examples run on a virtual clock and are the same scripts as the
// golden files in tests/regression/golden, so the output never changes. The
// HTTP part checks itself and exits with status 1 if the service does not
// behave as described.
//
// Author: Animesh Kumar Dubey
package main

import (
	"encoding/json"
	"fmt"
	"os"
	"strings"

	"tutorials/system-design/scalability/load-shedding/internal/scenarios"
	"tutorials/system-design/scalability/load-shedding/internal/sim"
)

func main() {
	collapse()
	admission()
	throttling()
	tenantsAndCost()
	fleet()
	sideEffects()
	fmt.Println("\n== 7. the HTTP service, step by step")
	if err := sim.Walkthrough(os.Stdout); err != nil {
		fmt.Fprintln(os.Stderr, "demo failed:", err)
		os.Exit(1)
	}
	fmt.Println("\nOK: every example ran and the HTTP walkthrough behaved as described")
}

func view(v any) map[string]any {
	data, _ := json.Marshal(v)
	var out map[string]any
	_ = json.Unmarshal(data, &out)
	return out
}

func header(n int, title string) { fmt.Printf("\n== %d. %s\n", n, title) }

func collapse() {
	g := view(scenarios.CongestiveCollapse())
	header(1, "congestive collapse: "+g["workload"].(string))
	fmt.Println("   t | offered | attempts | goodput | queued | wasted   ||  priority: goodput | queued")
	none, prio := g["no_shedding"].([]any), g["priority"].([]any)
	for i := range none {
		a, b := none[i].(map[string]any), prio[i].(map[string]any)
		if a["t"].(float64) >= 19 {
			break
		}
		fmt.Printf("  %2.0f | %7.0f | %8.0f | %7.0f | %6.0f | %5.0f%%   ||  %17.0f | %6.0f\n", a["t"], a["offered_rps"], a["attempt_rps"],
			a["goodput_rps"], a["queued"], a["wasted_pct"], b["goodput_rps"], b["queued"])
	}
	s := g["summary"].(map[string]any)
	fmt.Printf("  goodput 5-20 s: no shedding %.0f req/s (%.0f%% of worker time wasted), priority shedding %.0f req/s\n",
		s["no_shedding_goodput_rps"], s["no_shedding_wasted_work_pct"], s["priority_goodput_rps"])
}

func admission() {
	g := view(scenarios.AdmissionDecisions())
	header(2, "admission decisions ("+g["priority_config"].(string)+")")
	for _, key := range []string{"priority_steps", "lifo_steps"} {
		if key == "lifo_steps" {
			fmt.Println("  adaptive LIFO (" + g["lifo_config"].(string) + "):")
		}
		for _, st := range g[key].([]any) {
			m := st.(map[string]any)
			extra := ""
			if r, ok := m["reason"]; ok {
				extra += " " + r.(string)
			}
			if s, ok := m["started"]; ok {
				extra += " -> starts " + s.(string)
			}
			if d, ok := m["dropped"]; ok {
				var names []string
				for _, x := range d.([]any) {
					names = append(names, x.(string))
				}
				extra += " drops " + strings.Join(names, ", ")
			}
			fmt.Printf("  %6.0f ms  %-48s %s%s (busy %v, queue %v)\n", m["at_ms"], m["action"], m["decision"], extra, m["busy"], m["queue"])
		}
	}
}

func throttling() {
	g := view(scenarios.ClientThrottling())
	header(3, "client-side adaptive throttling ("+g["throttle"].(string)+")")
	for _, r := range g["seconds"].([]any) {
		m := r.(map[string]any)
		if t := m["t"].(float64); int(t)%3 != 2 {
			continue
		}
		fmt.Printf("  t=%2.0f s %-26s sent %3.0f accepted %3.0f rejected locally %3.0f  p=%.1f%%\n", m["t"], m["phase"], m["sent"],
			m["accepted"], m["rejected_locally"], m["reject_probability_pct"])
	}
	rb := g["retry_budget"].(map[string]any)
	fmt.Printf("  retry budget 10%%: %v first attempts that all fail want %v retries, get %v\n", rb["first_attempts"], rb["retries_wanted"], rb["retries_granted"])
}

func tenantsAndCost() {
	g := view(scenarios.TenantAndCost())
	header(4, "per-tenant fairness and cost-aware shedding (2x load)")
	for _, part := range []string{"tenants", "cost"} {
		for _, r := range g[part].(map[string]any)["results"].([]any) {
			m := r.(map[string]any)
			group := m["class_success_pct"].(map[string]any)
			if part == "tenants" {
				group = m["tenant_success_pct"].(map[string]any)
			}
			fmt.Printf("  %-30s goodput %5.0f req/s, success by %s: %v\n", m["name"], m["goodput_rps"], map[string]string{"tenants": "tenant", "cost": "class"}[part], group)
		}
	}
}

func fleet() {
	g := view(scenarios.HealthVsReadiness())
	header(5, "health, readiness and the load balancer")
	for _, r := range g["results"].([]any) {
		m := r.(map[string]any)
		restarts, _ := m["restarts"].(float64)
		fmt.Printf("  %-40s success %5.1f%%, attempts to C %5.1f%%, restarts %.0f\n", m["name"], m["success_pct"],
			m["node_attempt_pct"].(map[string]any)["C"], restarts)
	}
}

func sideEffects() {
	g := view(scenarios.ShedBeforeSideEffects())
	header(6, "shed only before side effects ("+g["setup"].(string)+")")
	for _, key := range []string{"bug", "fixed"} {
		m := g[key].(map[string]any)
		fmt.Printf("  %s:\n", key)
		for _, s := range m["steps"].([]any) {
			st := s.(map[string]any)
			reason, _ := st["reason"].(string)
			if st["replayed"] == true {
				reason = "replayed"
			}
			fmt.Printf("    %-32s %v %-34s -> reserved %v, ordered %v\n", st["request"], st["status"], reason, st["reserved_units_after"], st["ordered_units_after"])
		}
		fmt.Printf("    leaked units %v, partial writes %v\n", m["leaked_units"], m["partial_writes"])
	}
}

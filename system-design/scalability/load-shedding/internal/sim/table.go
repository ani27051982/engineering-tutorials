// Plain-text tables of simulation results for make load-test.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"sort"
	"strings"
)

// Table formats results as a Markdown table (the same layout as the README).
func Table(rs []Result) string {
	var b strings.Builder
	b.WriteString("| configuration | goodput req/s | success | critical | p50 ms | p95 ms | p99 ms | wasted work | attempts/s | shed |\n")
	b.WriteString("|---|---|---|---|---|---|---|---|---|---|\n")
	for _, r := range rs {
		fmt.Fprintf(&b, "| %s | %.0f | %.1f%% | %.1f%% | %.0f | %.0f | %.0f | %.1f%% | %.0f | %.1f%% |\n",
			r.Name, r.GoodputRPS, r.SuccessPct, r.CriticalSuccessPct, r.P50Ms, r.P95Ms, r.P99Ms, r.WastedWorkPct, r.AttemptRPS, r.ShedPct)
	}
	return b.String()
}

// ClientTable formats the client-side comparison.
func ClientTable(rs []Result) string {
	var b strings.Builder
	b.WriteString("| configuration | attempts/s at the server | retries | failed locally | shed at the server | goodput req/s | success |\n")
	b.WriteString("|---|---|---|---|---|---|---|\n")
	for _, r := range rs {
		fmt.Fprintf(&b, "| %s | %.0f | %.1f%% | %.1f%% | %.1f%% | %.0f | %.1f%% |\n",
			r.Name, r.AttemptRPS, r.RetryPct, r.ThrottledPct, r.ShedPct, r.GoodputRPS, r.SuccessPct)
	}
	return b.String()
}

// FleetTable formats the load-balancer comparison.
func FleetTable(rs []Result) string {
	var b strings.Builder
	b.WriteString("| load balancer | success | goodput req/s | attempts to C | shed on C | restarts | p99 ms |\n")
	b.WriteString("|---|---|---|---|---|---|---|\n")
	for _, r := range rs {
		fmt.Fprintf(&b, "| %s | %.1f%% | %.0f | %.1f%% | %.1f%% | %d | %.0f |\n",
			r.Name, r.SuccessPct, r.GoodputRPS, r.NodeAttemptPct["C"], r.NodeShedPct["C"], r.Restarts, r.P99Ms)
	}
	return b.String()
}

// GroupTable formats per-tenant or per-class success next to goodput.
func GroupTable(rs []Result, tenants bool) string {
	var b strings.Builder
	keys := map[string]bool{}
	for _, r := range rs {
		m := r.ClassSuccessPct
		if tenants {
			m = r.TenantSuccessPct
		}
		for k := range m {
			keys[k] = true
		}
	}
	names := SortedKeys(keys)
	if !tenants {
		names = []string{"critical", "normal", "background"}
	}
	b.WriteString("| configuration | goodput req/s | work done units/s |")
	for _, k := range names {
		b.WriteString(" " + k + " |")
	}
	b.WriteString("\n|---|---|---|" + strings.Repeat("---|", len(names)) + "\n")
	for _, r := range rs {
		m := r.ClassSuccessPct
		if tenants {
			m = r.TenantSuccessPct
		}
		fmt.Fprintf(&b, "| %s | %.0f | %.0f |", r.Name, r.GoodputRPS, r.WorkGoodput)
		for _, k := range names {
			fmt.Fprintf(&b, " %.1f%% |", m[k])
		}
		b.WriteString("\n")
	}
	return b.String()
}

// SortedKeys returns the keys of a map in order.
func SortedKeys[V any](m map[string]V) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

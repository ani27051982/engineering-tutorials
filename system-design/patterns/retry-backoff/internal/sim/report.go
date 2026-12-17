// Plain-text tables for make load-test and the demo.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"strings"
)

// OutageTable formats outage results, one row per configuration.
func OutageTable(rs []OutageResult) string {
	var b strings.Builder
	fmt.Fprintf(&b, "%-38s %8s %8s %9s %8s %10s %10s %9s %9s %9s\n", "configuration", "requests", "success",
		"attempts", "per req", "peak load", "recovery", "p50 ms", "p95 ms", "p99 ms")
	for _, r := range rs {
		rec := fmt.Sprintf("%.0f s", r.RecoveryS)
		if !r.Recovered {
			rec = "never"
		}
		fmt.Fprintf(&b, "%-38s %8d %7.2f%% %9d %8.3f %9.2fx %10s %9.1f %9.1f %9.1f\n", r.Name, r.Requests, r.SuccessPct,
			r.Attempts, r.AttemptsPerRequest, r.PeakLoadX, rec, r.P50Ms, r.P95Ms, r.P99Ms)
	}
	return b.String()
}

// HerdTable formats herd results.
func HerdTable(rs []HerdResult) string {
	var b strings.Builder
	fmt.Fprintf(&b, "%-24s %9s %7s %8s %15s %10s %10s %11s\n", "policy", "succeeded", "gave up", "retries",
		"busiest 10 ms", "50% done", "99% done", "last done")
	when := func(s float64) string {
		if s < 0 {
			return "never"
		}
		return fmt.Sprintf("%.2f s", s)
	}
	for _, r := range rs {
		fmt.Fprintf(&b, "%-24s %9d %7d %8d %8d (%4.1fx) %10s %10s %9.2f s\n", r.Name, r.Succeeded, r.GaveUp, r.Attempts,
			r.PeakSlot, r.PeakSlotX, when(r.P50DoneS), when(r.P99DoneS), r.AllDoneS)
	}
	return b.String()
}

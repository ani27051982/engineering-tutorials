// Text tables for make load-test and the demo.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"strings"
)

// ViralTable prints the viral-document rows.
func ViralTable(rows []ViralResult) string {
	var sb strings.Builder
	fmt.Fprintf(&sb, "%-38s %9s %7s %8s %8s %8s %9s %7s %10s %6s %7s\n", "configuration", "acked/s", "err %", "p50 ms", "p95 ms", "p99 ms", "viewer99", "cpu %", "msgs/s", "lost", "reload")
	for _, r := range rows {
		fmt.Fprintf(&sb, "%-38s %9.1f %7.2f %8.1f %8.1f %8.1f %9.1f %7.1f %10.0f %6d %7d\n", r.Config.Name, r.AckedPerS, r.ErrorRatePct,
			r.RTT.P50, r.RTT.P95, r.RTT.P99, r.ViewerLag.P99, r.OwnerCPUPct, r.FanoutPerS, r.LostAckedOps, r.ClientsReload)
	}
	return sb.String()
}

// PlacementTable prints the partitioning rows.
func PlacementTable(rows []PlacementRow) string {
	var sb strings.Builder
	fmt.Fprintf(&sb, "%5s %8s %11s %9s %6s %11s %9s %12s %12s %10s\n", "nodes", "avg", "max before", "over cap", "moves", "max after", "over cap", "viral node", "lose 1: HRW", "mod N")
	for _, r := range rows {
		fmt.Fprintf(&sb, "%5d %8.0f %6.0f (%.2fx) %9d %6d %6.0f (%.2fx) %9d %6.0f/%-5d %11.1f%% %9.1f%%\n", r.Nodes, r.AvgLoad, r.MaxBefore, r.MaxOverAvgBefore,
			r.OverCapBefore, r.Moves, r.MaxAfter, r.MaxOverAvgAfter, r.OverCapAfter, r.ViralNodeLoad, r.ViralNodeDocs, r.MovedOnCrashHRWPct, r.MovedOnCrashModPct)
	}
	return sb.String()
}

// CompareTable prints OT against the CRDT.
func CompareTable(rows []CompareRow) string {
	var sb strings.Builder
	fmt.Fprintf(&sb, "%-22s %6s | %-29s %10s %7s | %-29s %8s %8s %7s\n", "trace", "keys", "OT visible p50/p95/p99 ms", "transforms", "B/key", "CRDT visible p50/p95/p99 ms", "B/char", "tomb %", "B/key")
	for _, r := range rows {
		fmt.Fprintf(&sb, "%-22s %6d | %8.0f %8.0f %8.0f    %10d %7.1f | %8.0f %8.0f %8.0f    %8.2f %8.1f %7.1f\n", r.Trace.Name, r.Keystrokes,
			r.OTVisible.P50, r.OTVisible.P95, r.OTVisible.P99, r.OTServerTransforms+r.OTClientTransforms, r.OTUpBytesPerKey,
			r.CRDTVisible.P50, r.CRDTVisible.P95, r.CRDTVisible.P99, r.CRDTRunPerChar, r.CRDTTombstonePct, r.CRDTUpBytesPerKey)
	}
	return sb.String()
}

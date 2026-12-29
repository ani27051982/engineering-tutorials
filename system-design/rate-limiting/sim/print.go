// Plain-text tables for `make load-test`.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"fmt"
	"io"
	"strings"
	"text/tabwriter"
)

// Results holds every scenario's output once, so printing and the golden
// files use the same numbers.
type Results struct {
	Compare     []Outcome
	Grid        []GridPoint
	Fail        []FailRow
	Skew        []Outcome
	Storm       []StormRow
	Fair        []FairRow
	Shards      []ShardRow
	Rebalance   RebalanceResult
	Consistency []ConsistencyRow
}

// RunAll runs every scenario.
func RunAll() Results {
	return Results{
		Compare: Compare(), Grid: AccuracyGrid(), Fail: FailModes(), Skew: ClockSkew(), Storm: RetryStorm(),
		Fair: FairShare(), Shards: Partitioning(), Rebalance: Rebalance(), Consistency: Consistency(),
	}
}

// Golden returns the results keyed by golden-file name.
func (r Results) Golden() map[string]any {
	return map[string]any{
		"load_test":            r.Compare,
		"distributed_accuracy": r.Grid,
		"fail_modes":           r.Fail,
		"clock_skew":           r.Skew,
		"retry_storm":          r.Storm,
		"fair_share":           r.Fair,
		"partitioning":         map[string]any{"shards": r.Shards, "rebalance": r.Rebalance},
		"consistency":          r.Consistency,
	}
}

func table(w io.Writer, title string, header []string, rows [][]string) {
	fmt.Fprintf(w, "\n== %s\n", title)
	tw := tabwriter.NewWriter(w, 0, 0, 2, ' ', tabwriter.AlignRight)
	fmt.Fprintln(tw, strings.Join(header, "\t")+"\t")
	for _, r := range rows {
		fmt.Fprintln(tw, strings.Join(r, "\t")+"\t")
	}
	tw.Flush()
}

func f1(v float64) string { return fmt.Sprintf("%.1f", v) }
func d(v int64) string    { return fmt.Sprintf("%d", v) }
func i(v int) string      { return fmt.Sprintf("%d", v) }

// Print writes every table.
func (r Results) Print(w io.Writer) {
	var rows [][]string
	for _, o := range r.Compare {
		rows = append(rows, []string{o.Name, i(o.Requests), i(o.Allowed), f1(o.AccuracyPct), f1(o.Worst1sPct),
			f1(o.StoreOpsPerS), d(o.P50us), d(o.P95us), d(o.P99us)})
	}
	table(w, fmt.Sprintf("1. Approaches: %d nodes, %d tenants, bursty traffic for %s on a virtual clock (limit %d/s, burst %d per tenant)",
		CompareNodes, len(StandardTenants()), CompareDuration, TenantRate, TenantBurst),
		[]string{"approach", "requests", "allowed", "accuracy%", "worst-1s%", "store-ops/s", "p50us", "p95us", "p99us"}, rows)

	rows = nil
	for _, g := range r.Grid {
		sync := "-"
		if g.SyncMs > 0 {
			sync = d(g.SyncMs)
		}
		rows = append(rows, []string{g.Mode, i(g.Nodes), sync, f1(g.AccuracyPct), f1(g.Worst1sPct), f1(g.StoreOpsPerS)})
	}
	table(w, "2. Local buckets with sync: accuracy against node count and sync interval",
		[]string{"mode", "nodes", "sync-ms", "accuracy%", "worst-1s%", "store-ops/s"}, rows)

	rows = nil
	for _, f := range r.Fail {
		rows = append(rows, []string{f.Name, i(f.Allowed), f1(f.OverAdmitPct), f1(f.OutageOverAdmitPct), d(f.FailOpen),
			d(f.StoreErrors), d(f.SlowAnswers), d(f.ShortCircuit), i(f.Opens), d(f.P50us), d(f.P95us), d(f.P99us)})
	}
	table(w, fmt.Sprintf("3. Store outage from %s to %s (central GCRA, %d nodes)", OutageFrom, OutageTo, CompareNodes),
		[]string{"config", "allowed", "over-admit%", "in-outage%", "fail-open", "store-errors", "slow-answers", "short-circuits",
			"breaker-opens",
			"p50us", "p95us", "p99us"}, rows)

	rows = nil
	for _, o := range r.Skew {
		rows = append(rows, []string{o.Name, i(o.Allowed), i(o.RefAllowed), f1(o.AccuracyPct), f1(o.Worst1sPct)})
	}
	table(w, fmt.Sprintf("4. Clock skew: node clocks off by %v", SkewOffsets),
		[]string{"approach", "allowed", "reference", "accuracy%", "worst-1s%"}, rows)

	rows = nil
	for _, s := range r.Storm {
		rows = append(rows, []string{s.Policy, i(s.Attempts), i(s.Rejected), i(s.Succeeded), f1(s.DoneAtS),
			i(s.PeakPerSec), fmt.Sprintf("%.2f", s.WastedRatio)})
	}
	table(w, fmt.Sprintf("5. Retry storm: %d clients x %d calls, one limit of %d/s (burst %d)", StormClients, StormWanted,
		StormRate, StormBurst),
		[]string{"client policy", "attempts", "rejected", "succeeded", "done-at-s", "peak-attempts/s", "rejected/success"}, rows)

	rows = nil
	for _, f := range r.Fair {
		rows = append(rows, []string{f.Tenant, f1(f.Weight), f1(f.DemandPerS), f1(f.FCFSPerS), f1(f.FairPerS), f1(f.ExpectedFair)})
	}
	table(w, fmt.Sprintf("6. Fair sharing of a global %d req/s", FairCapacity),
		[]string{"tenant", "weight", "demand/s", "first-come/s", "max-min-fair/s", "expected/s"}, rows)

	rows = nil
	for _, s := range r.Shards {
		rows = append(rows, []string{s.Config, d(s.StoreOps), d(s.MaxShardOps), d(s.MeanShardOps),
			fmt.Sprintf("%.2f", s.Imbalance), f1(s.HotTenantPct), f1(s.AccuracyPct)})
	}
	table(w, "7. Partitioning by hash slot (Redis Cluster style)",
		[]string{"config", "store-ops", "max-shard", "mean-shard", "max/mean", "hot-tenant%", "accuracy%"}, rows)
	rb := r.Rebalance
	fmt.Fprintf(w, "   rebalance %d -> %d shards: %d slots moved (%.1f%%), %d of %d tenants moved, %d decisions changed\n",
		rb.ShardsBefore, rb.ShardsAfter, rb.MovedSlots, rb.MovedSlotsPct, rb.TenantsMoved, rb.Tenants, rb.DecisionsChanged)

	rows = nil
	for _, c := range r.Consistency {
		rows = append(rows, []string{c.Approach, i(c.Offered), i(c.Allowed), i(c.Limit), f1(c.OverPct), i(c.LostWrites)})
	}
	table(w, "8. Consistency: atomic script vs read-then-write (8 nodes, one key, 10x over the limit)",
		[]string{"approach", "offered", "allowed", "limit", "over-limit%", "lost-increments"}, rows)
}

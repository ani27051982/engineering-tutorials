// The configurations make load-test compares, and the tables it prints.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"sort"
	"strings"
	"time"

	bp "tutorials/system-design/messaging/back-pressure"
)

// Workload describes the load-test workload in words (for the golden file
// and the printout).
func Workload() map[string]any {
	c := Overload("", Block)
	return map[string]any{
		"arrivals":     "Poisson, 500 msg/s; 3,000 msg/s (3x the sink) from 10 s to 15 s; none after 40 s; run ends at 90 s",
		"pipeline":     "ingest (1 worker, 0.2 ms) -> enrich (2 workers, 0.5 ms) -> writer -> sink",
		"sink":         fmt.Sprintf("%d writes at a time, %v each (1,000 msg/s), each write %.0f%% slower per slot's worth of writes queued inside it", c.SinkSlots, c.SinkBase, 100*c.Contention),
		"buffers":      fmt.Sprintf("entry %d messages (2 s at the sink's rate), %d between stages, writer limit 20; 1 KiB per message", c.EntryCap, c.StageCap),
		"memory_limit": "16 MiB of buffers, then the process crashes (out of memory) and restarts empty after 5 s",
		"keys":         "64 partitions; order is checked per partition",
	}
}

// StrategyComparison is the main load test: every strategy under the same
// 3x overload burst.
func StrategyComparison() []Config {
	mk := func(name string, s Strategy, mut func(*Config)) Config {
		c := Overload(name, s)
		if mut != nil {
			mut(&c)
		}
		return c
	}
	return []Config{
		mk("unbounded queues", Unbounded, nil),
		mk("unbounded + client retries (2 s timeout)", UnboundedRetries, nil),
		mk("bounded, block (pull)", Block, nil),
		mk("bounded, drop newest", DropNewest, nil),
		mk("bounded, drop oldest", DropOldest, nil),
		mk("bounded, sample 1 in 4 past 50%", Sample, nil),
		mk("credits, request(n), 20 ms RTT", Credits, nil),
		mk("AIMD producer rate", AIMD, nil),
		mk("edge limit 1,000/s, 429 + Retry-After", EdgeLimit, nil),
		mk("spill to disk, cap 5,000", Spill, nil),
	}
}

// LimitKinds builds the writer limits of the concurrency comparison.
func LimitKinds() []struct {
	Name string
	New  func() bp.Limit
} {
	return []struct {
		Name string
		New  func() bp.Limit
	}{
		{"static 5", func() bp.Limit { return &bp.StaticLimit{N: 5} }},
		{"static 20", func() bp.Limit { return &bp.StaticLimit{N: 20} }},
		{"static 100", func() bp.Limit { return &bp.StaticLimit{N: 100} }},
		{"vegas", func() bp.Limit { return bp.NewWindowedLimit(bp.NewVegasLimit(20, 200), 40) }},
		{"gradient", func() bp.Limit { return bp.NewWindowedLimit(bp.NewGradientLimit(20, 200), 40) }},
	}
}

// ConcurrencyComparison runs the same overload with a block entry and
// different writer limits, and the sink losing half its slots (a
// compaction) from 25 s to 35 s.
func ConcurrencyComparison() []Config {
	var out []Config
	for _, k := range LimitKinds() {
		c := Overload(k.Name, Block)
		c.Limit = k.New
		c.SinkSlowFrom, c.SinkSlowTo, c.SinkSlowSlots = 25*time.Second, 35*time.Second, 10
		c.Timeline = time.Second
		c.Horizon = 90 * time.Second
		out = append(out, c)
	}
	return out
}

// NoisyTenants is the fairness workload: tenant a sends 200 msg/s and
// 2,600 msg/s from 10 s to 20 s; b, c and d send 100 msg/s each.
func NoisyTenants() []TenantLoad {
	return []TenantLoad{
		{Name: "a", Base: 200, Burst: 2600, BurstFrom: 10 * time.Second, BurstTo: 20 * time.Second, Weight: 1},
		{Name: "b", Base: 100, Burst: 100, Weight: 1},
		{Name: "c", Base: 100, Burst: 100, Weight: 1},
		{Name: "d", Base: 100, Burst: 100, Weight: 1},
	}
}

// FairnessComparison shares one pipeline between four tenants.
func FairnessComparison() []Config {
	mk := func(name string, s Strategy, mut func(*Config)) Config {
		c := Overload(name, s)
		c.Tenants = NoisyTenants()
		c.BurstTo = 20 * time.Second
		if mut != nil {
			mut(&c)
		}
		return c
	}
	return []Config{
		mk("shared FIFO, drop newest", DropNewest, nil),
		mk("shared FIFO, block", Block, nil),
		mk("fair queue (DRR), 500 per tenant", Fair, nil),
		mk("fair queue + 32 between stages", Fair, func(c *Config) { c.StageCap = 32 }),
		mk("edge limit 400/s per tenant", EdgeLimit, func(c *Config) { c.EdgePerTenant, c.EdgeRate, c.EdgeBurst = true, 400, 200 }),
	}
}

func ms(x float64) string {
	if x >= 10000 {
		return fmt.Sprintf("%.1f s", x/1000)
	}
	return fmt.Sprintf("%.0f ms", x)
}

func recovered(x float64) string {
	if x < 0 {
		return "not by 90 s"
	}
	return fmt.Sprintf("%.1f s", x)
}

// Table prints strategy results as a Markdown table.
func Table(rs []Result) string {
	var sb strings.Builder
	sb.WriteString("| strategy | delivered | lost | dup | reordered | goodput 10-30 s | p50 | p95 | p99 | peak memory | peak waiting at source | backlog cleared |\n")
	sb.WriteString("|---|---|---|---|---|---|---|---|---|---|---|---|\n")
	for _, r := range rs {
		mem := fmt.Sprintf("%.1f MB", r.PeakMemoryMB)
		if r.Crashes > 0 {
			mem += fmt.Sprintf(" (OOM x%d)", r.Crashes)
		}
		if r.PeakDiskMB > 0 {
			mem += fmt.Sprintf(" + %.1f MB disk", r.PeakDiskMB)
		}
		fmt.Fprintf(&sb, "| %s | %d | %d | %d | %d | %.0f/s | %s | %s | %s | %s | %d | %s |\n",
			r.Name, r.Delivered, r.Lost, r.Duplicates, r.Reordered, r.GoodputPerS, ms(r.P50Ms), ms(r.P95Ms), ms(r.P99Ms),
			mem, r.PeakSource, recovered(r.RecoveredAtS))
	}
	return sb.String()
}

// LimitTable prints the concurrency comparison.
func LimitTable(rs []Result) string {
	var sb strings.Builder
	sb.WriteString("| writer limit | limit min / avg / max from 10 s to 40 s | goodput 10-30 s | delivered by 90 s | p50 | p99 | reordered | backlog cleared |\n")
	sb.WriteString("|---|---|---|---|---|---|---|---|\n")
	for _, r := range rs {
		fmt.Fprintf(&sb, "| %s | %d / %.1f / %d | %.0f/s | %d of %d | %s | %s | %d | %s |\n",
			r.Name, r.LimitMin, r.LimitAvg, r.LimitMax, r.GoodputPerS, r.Delivered, r.Offered, ms(r.P50Ms), ms(r.P99Ms),
			r.Reordered, recovered(r.RecoveredAtS))
	}
	return sb.String()
}

// FairnessTable prints one row per configuration with every tenant's
// delivered share and p99.
func FairnessTable(rs []Result) string {
	var sb strings.Builder
	sb.WriteString("| configuration | a (noisy): delivered, p99 | b: delivered, p99 | c: delivered, p99 | d: delivered, p99 | peak memory |\n")
	sb.WriteString("|---|---|---|---|---|---|\n")
	for _, r := range rs {
		fmt.Fprintf(&sb, "| %s |", r.Name)
		for _, t := range r.Tenants {
			fmt.Fprintf(&sb, " %.0f%%, %s |", t.DeliveredPct, ms(t.P99Ms))
		}
		fmt.Fprintf(&sb, " %.1f MB |\n", r.PeakMemoryMB)
	}
	return sb.String()
}

// Consistency is one row of the consistency table, derived from a run.
type Consistency struct {
	Strategy    string `json:"strategy"`
	LosesData   bool   `json:"loses_data"`
	Duplicates  bool   `json:"duplicates"`
	Reorders    bool   `json:"reorders"`
	KeepsOrder  bool   `json:"keeps_per_key_order"`
	Where       string `json:"where_the_backlog_waits"`
	LostCount   int    `json:"lost"`
	DupCount    int    `json:"duplicates_written"`
	ReorderSeen int    `json:"reordered"`
}

var waitsAt = map[Strategy]string{
	Unbounded:        "process memory (until it runs out)",
	UnboundedRetries: "process memory, plus copies from client retries",
	Block:            "the source (durable log or the client)",
	DropNewest:       "nowhere: excess is refused",
	DropOldest:       "nowhere: oldest are evicted",
	Sample:           "nowhere: excess is thinned",
	Credits:          "the source, until it gets credit",
	AIMD:             "the source, at the producer's paced rate",
	EdgeLimit:        "the clients, between retries",
	Spill:            "local disk, up to its cap",
}

// ConsistencyTable derives which strategies lose, duplicate or reorder
// from the strategy runs (not from a hand-written table).
func ConsistencyTable(rs []Result) []Consistency {
	out := make([]Consistency, 0, len(rs))
	for _, r := range rs {
		out = append(out, Consistency{Strategy: r.Name, LosesData: r.Lost > 0, Duplicates: r.Duplicates > 0,
			Reorders: r.Reordered > 0, KeepsOrder: r.Reordered == 0, Where: waitsAt[r.Strategy],
			LostCount: r.Lost, DupCount: r.Duplicates, ReorderSeen: r.Reordered})
	}
	return out
}

// ConsistencyMarkdown prints the consistency table.
func ConsistencyMarkdown(cs []Consistency) string {
	yes := func(b bool, n int) string {
		if b {
			return fmt.Sprintf("yes (%d)", n)
		}
		return "no"
	}
	var sb strings.Builder
	sb.WriteString("| strategy | loses data | writes duplicates | reorders within a key | where the backlog waits |\n|---|---|---|---|---|\n")
	for _, c := range cs {
		fmt.Fprintf(&sb, "| %s | %s | %s | %s | %s |\n", c.Strategy, yes(c.LosesData, c.LostCount), yes(c.Duplicates, c.DupCount),
			yes(c.Reorders, c.ReorderSeen), c.Where)
	}
	return sb.String()
}

// SortedKeys returns the keys of m in order.
func SortedKeys[V any](m map[string]V) []string {
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	return keys
}

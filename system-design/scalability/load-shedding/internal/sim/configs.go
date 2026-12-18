// The named simulation runs behind make load-test, the golden files and
// the scaling image: strategies under 1.5x, 2x and 5x overload, client-side
// protection, autoscaling, load balancing with health and readiness, the
// congestive-collapse timeline, and tenant and cost fairness.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"time"

	ls "tutorials/system-design/scalability/load-shedding"
)

// Workers per node in every run: 16 workers x 16 ms mean = 1,000 req/s.
const Workers = 16

// NodeCapacity is what one node serves per second with the default mix.
const NodeCapacity = 1000.0

// Loads are the overload factors of the results table.
var Loads = []float64{1.5, 2, 5}

// SmartClient adds a 10% retry budget and adaptive throttling (K = 2), one
// throttle per request class.
var SmartClient = ClientConfig{Timeout: time.Second, MaxRetries: 2, Backoff: 50 * time.Millisecond, BudgetRatio: 0.1,
	ThrottleK: 2, ThrottlePerClass: true}

// SharedThrottleClient is SmartClient with one throttle for every class.
var SharedThrottleClient = ClientConfig{Timeout: time.Second, MaxRetries: 2, Backoff: 50 * time.Millisecond, BudgetRatio: 0.1,
	ThrottleK: 2}

// EqualTenants are four tenants with the same share.
var EqualTenants = []Tenant{{"t1", 0.25}, {"t2", 0.25}, {"t3", 0.25}, {"t4", 0.25}}

// Node builds a node running a preset strategy.
func Node(name, strategy string) NodeConfig {
	return NodeConfig{Name: name, Shed: ls.MustPreset(strategy, Workers, CostUnit), Speed: 1}
}

// StrategyRow is one row of the results table.
type StrategyRow struct {
	Label    string
	Strategy string
	Client   ClientConfig
}

// StrategyRows are the rows of the results table, in order.
var StrategyRows = []StrategyRow{
	{"no shedding (unbounded FIFO)", ls.StrategyNone, NaiveClient},
	{"max in-flight, fast 503", ls.StrategyInflight, NaiveClient},
	{"queue + deadline drop", ls.StrategyDeadline, NaiveClient},
	{"CoDel + adaptive LIFO", ls.StrategyCoDel, NaiveClient},
	{"priority classes", ls.StrategyPriority, NaiveClient},
	{"all server-side", ls.StrategyFull, NaiveClient},
	{"all + clients: budget, one throttle", ls.StrategyFull, SharedThrottleClient},
	{"all + clients: budget, throttle per class", ls.StrategyFull, SmartClient},
}

// steady is the measurement window of the table runs: 20 s of arrivals,
// measured from 5 s to 20 s, so the queues have reached their steady state.
func steady(c Config) Config {
	c.ArrivalsUntil, c.MeasureFrom, c.MeasureTo, c.End = 20*time.Second, 5*time.Second, 20*time.Second, 25*time.Second
	return c
}

// StrategyComparison is every row at every load.
func StrategyComparison() []Config {
	var out []Config
	for _, load := range Loads {
		for _, row := range StrategyRows {
			out = append(out, steady(Config{
				Name: fmt.Sprintf("%gx %s", load, row.Label), Strategy: row.Strategy, Seed: 11,
				Phases: []Phase{{0, load * NodeCapacity}}, Tenants: EqualTenants, Client: row.Client,
				Nodes: []NodeConfig{Node("A", row.Strategy)},
			}))
		}
	}
	return out
}

// ClientRows compare client behaviour against the same max in-flight server.
var ClientRows = []struct {
	Label  string
	Client ClientConfig
}{
	{"retry twice, no limits", NaiveClient},
	{"retry budget 10%", ClientConfig{Timeout: time.Second, MaxRetries: 2, Backoff: 50 * time.Millisecond, BudgetRatio: 0.1}},
	{"adaptive throttle K=2", ClientConfig{Timeout: time.Second, MaxRetries: 2, Backoff: 50 * time.Millisecond, ThrottleK: 2}},
	{"budget + throttle", SmartClient},
}

// ClientComparison runs the client rows at 2x and 5x.
func ClientComparison() []Config {
	var out []Config
	for _, load := range []float64{2, 5} {
		for _, row := range ClientRows {
			out = append(out, steady(Config{
				Name: fmt.Sprintf("%gx %s", load, row.Label), Strategy: ls.StrategyInflight, Seed: 13,
				Phases: []Phase{{0, load * NodeCapacity}}, Client: row.Client,
				Nodes: []NodeConfig{Node("A", ls.StrategyInflight)},
			}))
		}
	}
	return out
}

// Collapse is the congestive-collapse timeline: no shedding, 2x load from
// 5 s, one per-second row.
func Collapse(strategy string) Config {
	return Config{
		Name: "2x from t=5 s, " + strategy, Strategy: strategy, Seed: 3,
		Phases: []Phase{{0, 0.8 * NodeCapacity}, {5 * time.Second, 2 * NodeCapacity}}, Client: NaiveClient,
		Nodes:         []NodeConfig{Node("A", strategy)},
		ArrivalsUntil: 20 * time.Second, MeasureFrom: 5 * time.Second, MeasureTo: 20 * time.Second, End: 20 * time.Second,
		Timeline: true,
	}
}

// Autoscale is a surge from 0.8x to 2.4x of one node at 10 s, with an
// autoscaler that adds a node after 5 hot seconds and 30 s of provisioning
// (at most 3 nodes, enough for the surge).
func Autoscale(strategy string) Config {
	return Config{
		Name: "surge to 2,400 req/s, " + strategy, Strategy: strategy, Seed: 5,
		Phases: []Phase{{0, 800}, {10 * time.Second, 2400}}, Client: NaiveClient,
		Nodes:         []NodeConfig{Node("A", strategy)},
		Scale:         &AutoscaleConfig{UtilAbove: 0.85, For: 5, Delay: 30 * time.Second, MaxNodes: 3, Template: Node("", strategy)},
		ArrivalsUntil: 120 * time.Second, MeasureFrom: 10 * time.Second, MeasureTo: 120 * time.Second, End: 120 * time.Second,
		Timeline: true,
	}
}

// AutoscaleComparison is no shedding against priority shedding.
func AutoscaleComparison() []Config {
	return []Config{Autoscale(ls.StrategyNone), Autoscale(ls.StrategyPriority)}
}

// FleetRow is one row of the load-balancer comparison.
type FleetRow struct {
	Label  string
	LB     LBPolicy
	Health *HealthConfig
}

func health(readiness, liveness bool) *HealthConfig {
	return &HealthConfig{Readiness: readiness, MaxEjected: 1, ReadyAfter: 3, LivenessOnShed: liveness, RestartFor: 15 * time.Second,
		ReadyShedRatio: 0.05, FailuresToFail: 3, MinProbeSamples: 20}
}

// FleetRows compare how a load balancer treats a shedding node.
var FleetRows = []FleetRow{
	{"round robin", RoundRobin, nil},
	{"least latency (503 looks fast)", LeastLatency, nil},
	{"least latency, 503 = 1 s", LeastLatencyPenalty, nil},
	{"round robin + readiness", RoundRobin, health(true, false)},
	{"round robin, liveness = overload (bug)", RoundRobin, health(false, true)},
}

// Fleet is three nodes behind a balancer at 2,000 req/s; node C has half
// the workers of A and B (a smaller instance, or a noisy neighbour taking
// half its CPU), so the fleet has 2,500 req/s of capacity but C only 500.
func Fleet(row FleetRow) Config {
	c := Node("C", ls.StrategyPriority)
	c.Shed.Workers, c.Shed.MaxQueue = Workers/2, 2*Workers
	return Config{
		Name: row.Label, Strategy: ls.StrategyPriority, Seed: 17,
		Phases: []Phase{{0, 2000}}, Client: NaiveClient, LB: row.LB, Health: row.Health,
		Nodes:         []NodeConfig{Node("A", ls.StrategyPriority), Node("B", ls.StrategyPriority), c},
		ArrivalsUntil: 60 * time.Second, MeasureFrom: 5 * time.Second, MeasureTo: 60 * time.Second, End: 65 * time.Second,
	}
}

// FleetComparison runs every fleet row.
func FleetComparison() []Config {
	var out []Config
	for _, r := range FleetRows {
		out = append(out, Fleet(r))
	}
	return out
}

// BigTenant sends 75% of the traffic; three small tenants share the rest.
var BigTenant = []Tenant{{"big", 0.75}, {"small-1", 0.0833}, {"small-2", 0.0833}, {"small-3", 0.0834}}

// TenantComparison: 2x load, one tenant sends three quarters of it.
func TenantComparison() []Config {
	inflight := Node("A", ls.StrategyInflight)
	inflight.Shed.MaxQueue = 4 * Workers
	fair := inflight
	fair.Shed.TenantBurst = 1.0
	cfgs := []Config{}
	for _, x := range []struct {
		label string
		node  NodeConfig
	}{{"max in-flight only", inflight}, {"+ per-tenant fair share", fair}} {
		cfgs = append(cfgs, steady(Config{Name: x.label, Seed: 19, Phases: []Phase{{0, 2000}}, Tenants: BigTenant,
			Client: NaiveClient, Nodes: []NodeConfig{x.node}}))
	}
	return cfgs
}

// CostComparison: 2x load; search is 10% of requests but 37.5% of the work.
func CostComparison() []Config {
	plain := Node("A", ls.StrategyInflight)
	plain.Shed.MaxQueue = 4 * Workers
	cost := plain
	cost.Shed.ExpensiveCost, cost.Shed.ExpensiveShedAt = 5, 0.25
	cfgs := []Config{}
	for _, x := range []struct {
		label string
		node  NodeConfig
	}{{"same limit for every request", plain}, {"+ shed expensive first", cost}} {
		cfgs = append(cfgs, steady(Config{Name: x.label, Seed: 23, Phases: []Phase{{0, 2000}},
			Client: NaiveClient, Nodes: []NodeConfig{x.node}}))
	}
	return cfgs
}

// RunAll runs configs in order.
func RunAll(cfgs []Config) []Result {
	out := make([]Result, 0, len(cfgs))
	for _, c := range cfgs {
		out = append(out, Run(c))
	}
	return out
}

// Bursts alternate 200 ms at 2x with 800 ms at 0.5x: 0.8x on average,
// so a queue can absorb every burst, but a short one cannot.
func Bursts() []Phase {
	var out []Phase
	for t := time.Duration(0); t < 21*time.Second; t += time.Second {
		out = append(out, Phase{t, 2 * NodeCapacity}, Phase{t + 200*time.Millisecond, 0.5 * NodeCapacity})
	}
	return out
}

// BurstComparison: the same 0.9x average load arriving in bursts.
func BurstComparison() []Config {
	var out []Config
	for _, row := range StrategyRows[1:4] {
		out = append(out, steady(Config{Name: "bursts " + row.Label, Strategy: row.Strategy, Seed: 29, Phases: Bursts(),
			Tenants: EqualTenants, Client: row.Client, Nodes: []NodeConfig{Node("A", row.Strategy)}}))
	}
	return out
}

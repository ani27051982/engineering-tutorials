// Named strategies: the rows of the lesson's results table, from "no
// shedding" to "everything on the server". The simulation, the server
// binary (-strategy) and the README all use these presets, so a row in the
// table is exactly what `make run` runs.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"fmt"
	"time"
)

// Strategy names, in the order of the results table.
const (
	StrategyNone     = "none"     // unbounded FIFO: the congestive-collapse baseline
	StrategyInflight = "inflight" // max in-flight (workers + queue of the same size), then a fast 503
	StrategyDeadline = "deadline" // long queue, but requests that cannot meet their deadline are dropped
	StrategyCoDel    = "codel"    // CoDel-style queue timeouts, adaptive LIFO and deadlines
	StrategyPriority = "priority" // codel plus priority classes, class budgets and eviction
	StrategyFull     = "full"     // priority plus per-tenant fair share and cost-aware shedding
)

// Strategies lists every preset in table order.
var Strategies = []string{StrategyNone, StrategyInflight, StrategyDeadline, StrategyCoDel, StrategyPriority, StrategyFull}

// CoDel parameters of the presets. Facebook described 5 ms and 100 ms for
// RPC servers whose requests take well under a millisecond; the lesson's
// requests take 10 to 60 ms (16 ms on average), so the target is about three
// mean service times and the interval is long enough to ride out a burst.
const (
	PresetTarget   = 50 * time.Millisecond
	PresetInterval = 500 * time.Millisecond
)

// Preset returns the Config of a named strategy for a server with the given
// number of workers. costUnit is the expected service time of cost 1.
func Preset(name string, workers int, costUnit time.Duration) (Config, error) {
	base := Config{Workers: workers, CostUnit: costUnit}
	codel := func(c Config) Config {
		c.Deadlines, c.CoDel, c.AdaptiveLIFO = true, true, true
		c.Target, c.Interval = PresetTarget, PresetInterval
		return c
	}
	switch name {
	case StrategyNone:
		base.MaxQueue = -1
	case StrategyInflight:
		base.MaxQueue = workers
	case StrategyDeadline:
		base.MaxQueue = 64 * workers
		base.Deadlines = true
	case StrategyCoDel:
		base.MaxQueue = 16 * workers
		base = codel(base)
	case StrategyPriority:
		base.MaxQueue = 4 * workers
		base = codel(base)
		base.Priority = true
	case StrategyFull:
		base.MaxQueue = 4 * workers
		base = codel(base)
		base.Priority = true
		base.TenantBurst = 1.5
		base.ExpensiveCost, base.ExpensiveShedAt = 5, 0.5
	default:
		return Config{}, fmt.Errorf("unknown strategy %q (want one of %v)", name, Strategies)
	}
	return base, base.Validate()
}

// MustPreset is Preset that panics on an unknown name.
func MustPreset(name string, workers int, costUnit time.Duration) Config {
	c, err := Preset(name, workers, costUnit)
	if err != nil {
		panic(err)
	}
	return c
}

// The configurations behind the tables of make load-test and the README.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"strings"
	"sync"
	"time"

	cr "tutorials/system-design/caching-layers/cross-region-cache"
)

func base() Config {
	return Config{Duration: 30 * time.Second, Regions: []string{"eu-west", "ap-south"}, ReadsPerSec: 1000, WritesPerSec: 30,
		Keys: 5000, Users: 2000, TTL: 20 * time.Second, ApplyPerSec: 2000, Seed: 7}
}

// Lags are the replication lags of the sweep.
var Lags = []time.Duration{50 * time.Millisecond, 200 * time.Millisecond, time.Second, 5 * time.Second}

// LagSweep is every mode at every lag.
func LagSweep() []Config {
	var out []Config
	for _, lag := range Lags {
		for _, mode := range cr.Modes {
			c := base()
			c.Name, c.Mode, c.Lag = fmt.Sprintf("%s, lag %v", mode, lag), mode, lag
			out = append(out, c)
		}
	}
	return out
}

// Times of the marker-loss runs.
const (
	SpikeFrom   = 10 * time.Second
	MarkersLost = 15 * time.Second
	SpikeTo     = 25 * time.Second
	DeletesBack = 26 * time.Second // in the runs that lose the deletes of the catch-up
	LossTTL     = 10 * time.Second
)

// MarkerLoss is a replication stall in eu-west during which the node with
// the markers dies, taking the cache entries and floors with it.
func MarkerLoss() []Config {
	fault := func(at time.Duration, name string, do func(*cr.Region, *cr.Link, time.Time)) Fault {
		return Fault{At: at, Region: "eu-west", Name: name, Do: do}
	}
	mk := func(name, mode string, lose, dropDeletes bool) Config {
		c := base()
		c.Name, c.Mode, c.Lag, c.Duration, c.TTL = name, mode, 200*time.Millisecond, 50*time.Second, LossTTL
		c.Regions = []string{"eu-west"}
		c.Faults = append(c.Faults, fault(SpikeFrom, "replication stalls", func(r *cr.Region, _ *cr.Link, _ time.Time) { r.PauseStream() }))
		if lose {
			c.Faults = append(c.Faults, fault(MarkersLost, "marker node lost", func(r *cr.Region, _ *cr.Link, _ time.Time) {
				r.LoseMarkers()
				r.Flush()
			}))
		}
		c.Faults = append(c.Faults, fault(SpikeTo, "replication resumes", func(r *cr.Region, _ *cr.Link, now time.Time) {
			r.DropDeletes(dropDeletes)
			r.ResumeStream(now)
		}))
		if dropDeletes {
			c.Faults = append(c.Faults, fault(DeletesBack, "deletes arrive again", func(r *cr.Region, _ *cr.Link, _ time.Time) { r.DropDeletes(false) }))
		}
		return c
	}
	return []Config{
		mk("markers kept", cr.ModeMarker, false, false),
		mk("markers lost", cr.ModeMarker, true, false),
		mk("markers and stream deletes lost", cr.ModeMarker, true, true),
		mk("markers lost, with tokens", cr.ModeBoth, true, false),
		mk("markers and stream deletes lost, with tokens", cr.ModeBoth, true, true),
	}
}

// Times of the cut-off runs.
const (
	CutFrom    = 10 * time.Second
	CutTo      = 40 * time.Second
	StaleLimit = 15 * time.Second
)

// RegionCut is eu-west losing both its stream and its calls to the main
// region, with and without a limit on how old its answers may get.
func RegionCut() []Config {
	mk := func(name string, limit time.Duration) Config {
		c := base()
		c.Name, c.Mode, c.Lag, c.Duration, c.StaleLimit = name, cr.ModeBoth, 200*time.Millisecond, 60*time.Second, limit
		c.Regions = []string{"eu-west"}
		c.Faults = []Fault{
			{At: CutFrom, Region: "eu-west", Name: "cut off", Do: func(r *cr.Region, l *cr.Link, _ time.Time) {
				r.PauseStream()
				l.SetDown(true)
			}},
			{At: CutTo, Region: "eu-west", Name: "connected again", Do: func(r *cr.Region, l *cr.Link, now time.Time) {
				r.ResumeStream(now)
				l.SetDown(false)
			}},
		}
		return c
	}
	return []Config{mk("no staleness limit", 0), mk("staleness limit 15 s", StaleLimit)}
}

// RunAll runs the configurations side by side and returns their results in
// order. Each run has its own state, so the order they finish in is free.
func RunAll(cfgs []Config) []Result {
	out := make([]Result, len(cfgs))
	var wg sync.WaitGroup
	slots := make(chan struct{}, 2) // enough to halve the time without taking the machine
	for i, c := range cfgs {
		wg.Add(1)
		slots <- struct{}{}
		go func() {
			defer wg.Done()
			out[i] = Run(c)
			<-slots
		}()
	}
	wg.Wait()
	return out
}

// Describe returns a configuration's workload for golden files and tables.
func Describe(c Config) map[string]any {
	rtt := map[string]float64{}
	for _, name := range c.Regions {
		rtt[name] = ms(RTTs[name])
	}
	return map[string]any{"duration_s": c.Duration.Seconds(), "remote_regions": c.Regions, "reads_per_s_per_region": c.ReadsPerSec,
		"writes_per_s": c.WritesPerSec, "keys": c.Keys, "key_popularity": "Zipf s = 0.9", "users_per_region": c.Users, "ttl_s": c.TTL.Seconds(),
		"cache_ms": ms(CacheTime), "db_ms": ms(DBTime), "rtt_ms": rtt}
}

// LagTable formats the sweep as a Markdown table, the one in the README.
func LagTable(rs []Result) string {
	var b strings.Builder
	b.WriteString("| lag | mode | stale reads | writer sees old value | after moving | far reads | of those needless | hit ratio | p50 ms | p99 ms |\n|---|---|---|---|---|---|---|---|---|---|\n")
	for _, r := range rs {
		fmt.Fprintf(&b, "| %v | %s | %d (%.2f%%) | %d (%.1f%%) | %d | %d (%.2f%%) | %d | %.1f%% | %.0f | %.0f |\n", time.Duration(r.LagMs*1e6), r.Mode,
			r.StaleReads, r.StalePct, r.OwnStale, r.OwnStalePct, r.OwnStaleMoved, r.FarReads, r.FarPct, r.NeedlessFar, r.HitPct, r.P50Ms, r.P99Ms)
	}
	return b.String()
}

// FaultTable formats the two failure simulations.
func FaultTable(rs []Result) string {
	var b strings.Builder
	b.WriteString("| run | stale reads | writer sees old value | older than own replica | last of those | caught up | far reads | refused reads | refused writes | wrong entries at the end |\n|---|---|---|---|---|---|---|---|---|---|\n")
	for _, r := range rs {
		last := "none"
		if r.Stuck > 0 {
			last = fmt.Sprintf("%.2f s", r.LastStuckS)
		}
		fmt.Fprintf(&b, "| %s | %d | %d | %d | %s | %.2f s | %d | %d | %d | %d |\n", r.Name, r.StaleReads, r.OwnStale, r.Stuck, last, r.CaughtUpS,
			r.FarReads, r.RefusedReads, r.RefusedWrites, r.WrongAtEnd)
	}
	return b.String()
}

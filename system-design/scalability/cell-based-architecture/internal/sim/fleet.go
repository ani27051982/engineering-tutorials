// Model cells for the release controller. The controller and the health logs
// are the real ones; the requests behind the numbers are simulated.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"context"
	"fmt"
	"math"
	"math/rand/v2"
	"time"

	cells "tutorials/system-design/scalability/cell-based-architecture"
	"tutorials/system-design/scalability/cell-based-architecture/internal/vclock"
)

// modelFleet is a number of cells of which only the health is real.
type modelFleet struct {
	names   []string
	sizes   map[string]int
	health  map[string]*cells.HealthLog
	version map[string]string
	since   map[string]time.Time
	clock   *vclock.Clock
}

func newModelFleet(clock *vclock.Clock, cellOf []int, n int) *modelFleet {
	f := &modelFleet{sizes: map[string]int{}, health: map[string]*cells.HealthLog{}, version: map[string]string{}, since: map[string]time.Time{}, clock: clock}
	for i := 0; i < n; i++ {
		name := fmt.Sprintf("cell-%02d", i+1)
		f.names = append(f.names, name)
		f.health[name], f.version[name] = &cells.HealthLog{}, "v1"
	}
	for _, c := range cellOf {
		f.sizes[f.names[c]]++
	}
	return f
}

// Sizes returns the customers per cell.
func (f *modelFleet) Sizes(context.Context) (map[string]int, error) { return f.sizes, nil }

// Deploy changes the version of a cell.
func (f *modelFleet) Deploy(_ context.Context, cell, version string) error {
	f.version[cell], f.since[cell] = version, f.clock.Now()
	return nil
}

// Health sums up a cell.
func (f *modelFleet) Health(_ context.Context, cell string, since time.Time) (cells.Health, error) {
	h := f.health[cell].Since(since)
	h.Version = f.version[cell]
	return h, nil
}

// ReleaseCase is one kind of release in the example.
type ReleaseCase struct {
	Name      string
	FailPct   float64       // of the requests of a customer that is affected
	After     time.Duration // the cell runs well for this long
	At        time.Duration // or it fails everywhere from this moment on, counted from the first cell
	Customers int           // affected customers (0: all)
}

// Rollout is what a release did to the customers.
type Rollout struct {
	Release   string  `json:"release"`
	Cells     int     `json:"cells"`
	How       string  `json:"how"`
	BakeMin   float64 `json:"bake_minutes"`
	Hit       int     `json:"customers_hit"`
	HitPct    float64 `json:"customers_hit_pct"`
	Minutes   int     `json:"customer_minutes_of_errors"`
	CellsWith int     `json:"cells_that_got_it"`
	FoundMin  float64 `json:"found_after_minutes"` // after the first cell got it; -1: never
	Why       string  `json:"why"`
	DoneH     float64 `json:"hours_until_everywhere"` // 0: taken back
}

const releaseCustomers = 1000

// RunRollout plays one release minute by minute: every customer sends its
// requests, one in a thousand fails in any case, and the real controller
// looks at the real health logs.
func RunRollout(c ReleaseCase, n int, allAtOnce bool, bake time.Duration, seed uint64) Rollout {
	r := rand.New(rand.NewPCG(seed, uint64(n)))
	clock, ctx := vclock.New(), context.Background()
	people := newCrowd(releaseCustomers)
	cellOf, _ := people.assign(n)
	fleet := newModelFleet(clock, cellOf, n)
	affected := map[int]bool{}
	for i := 0; i < c.Customers; i++ {
		affected[50+190*i] = true // spread over large and small ones
	}
	out := Rollout{Release: c.Name, Cells: n, How: "cell by cell", BakeMin: bake.Minutes(), FoundMin: -1}
	if allAtOnce {
		out.How = "all at once"
	}
	hit := map[int]bool{}
	start := clock.Now().Add(30 * time.Minute)
	minute := func() {
		for i, share := range people.share {
			cell := fleet.names[cellOf[i]]
			mean := share * 400 * 60 // 400 requests per second in all
			requests := int(mean)
			if r.Float64() < mean-math.Floor(mean) {
				requests++
			}
			bad := fleet.version[cell] == "v2" && clock.Now().Sub(fleet.since[cell]) >= c.After && clock.Now().Sub(start) >= c.At && (c.Customers == 0 || affected[i])
			errors, byRelease := 0, 0
			for k := 0; k < requests; k++ {
				if bad && r.Float64() < c.FailPct/100 {
					byRelease++
				} else if r.Float64() < 0.001 {
					errors++
				}
			}
			fleet.health[cell].Add(clock.Now(), fmt.Sprint(i), requests, errors+byRelease)
			if byRelease > 0 {
				hit[i] = true
				out.Minutes++
			}
		}
		check(clock.Sleep(ctx, time.Minute))
	}
	for i := 0; i < 30; i++ { // a normal half hour before
		minute()
	}
	release, err := cells.NewRelease(ctx, clock, fleet, "v2", cells.ReleaseConfig{Bake: bake, AllAtOnce: allAtOnce})
	check(err)
	for {
		over, err := release.Step(ctx)
		check(err)
		if over {
			break
		}
		minute()
	}
	got := map[string]bool{}
	for _, e := range release.Events() {
		switch e.What {
		case cells.Deployed:
			got[e.Cell] = true
		case cells.Failed:
			out.FoundMin, out.Why = e.At.Sub(start).Minutes(), e.Why
		case cells.Finished:
			out.DoneH = Round(e.At.Sub(start).Hours(), 2)
		}
	}
	out.Hit, out.CellsWith = len(hit), len(got)
	out.HitPct = Round(100*float64(out.Hit)/releaseCustomers, 1)
	return out
}

// DayConfig describes the day of the load simulation.
type DayConfig struct {
	Customers int     `json:"customers"`
	Rate      float64 `json:"mean_requests_per_second"`
	Service   float64 `json:"service_ms"`
	Busy      float64 `json:"planned_busy_pct"`
	Moves     int     `json:"moves"`
	PauseMs   float64 `json:"move_pause_ms"`
	Seed      uint64  `json:"seed"`
}

// DefaultDay is the day that make load-test plays.
func DefaultDay() DayConfig {
	return DayConfig{Customers: 1000, Rate: 30, Service: 100, Busy: 60, Moves: 20, PauseMs: 50, Seed: 11}
}

// Day is the result for one number of cells.
type Day struct {
	Cells      int     `json:"cells"`
	Servers    int     `json:"servers"`
	Requests   int     `json:"requests"`
	Failed     int     `json:"failed"`
	FailedPct  float64 `json:"failed_pct"`
	Hit        int     `json:"customers_with_a_failure"`
	HitPct     float64 `json:"customers_with_a_failure_pct"`
	ByRelease  int     `json:"hit_by_the_release"`
	ByCrash    int     `json:"hit_by_the_crashing_request"`
	ByDatabase int     `json:"hit_by_the_database_failure"`
	ReleaseMin float64 `json:"release_taken_back_after_minutes"`
	Waited     int     `json:"requests_that_waited_for_a_move"`
	P50        float64 `json:"p50_ms"`
	P95        float64 `json:"p95_ms"`
	P99        float64 `json:"p99_ms"`
}

// curve is the load over the day: quiet at 3:00, busiest at 15:00.
func curve(hour float64) float64 { return 1 - 0.6*math.Cos((hour-3)/24*2*math.Pi) }

const hour = 3600.0

// The incidents of the day, in hours.
const (
	releaseAt  = 9.0
	crashAt    = 13.0
	databaseAt = 17.0
	movesAt    = 20.0
)

// RunDay plays 24 hours with a bad release, a request that crashes servers,
// the failure of one cell's database, and moves.
func RunDay(cfg DayConfig, n int) Day {
	r := rand.New(rand.NewPCG(cfg.Seed, uint64(n)))
	clock, ctx := vclock.New(), context.Background()
	people := newCrowd(cfg.Customers)
	cellOf, load := people.assign(n)
	fleet := newModelFleet(clock, cellOf, n)
	out := Day{Cells: n}
	pools := make([]*pool, n)
	for i := range pools {
		// Enough for the peak at the planned use, and one server more than that.
		peak := cfg.Rate * 1.6 * load[i] * cfg.Service / 1000
		servers := int(math.Ceil(peak/(cfg.Busy/100))) + 1
		pools[i] = newPool(servers, 1)
		out.Servers += servers
	}
	const patience = 2.0
	var times histogram
	const (
		release = iota
		crash
		database
		causes
	)
	var hit [causes]map[int]bool
	for i := range hit {
		hit[i] = map[int]bool{}
	}
	fail := func(cause, customer int) {
		out.Failed++
		hit[cause][customer] = true
	}
	var controller *cells.Release
	over := false
	broken := cellOf[0] // the cell of the largest customer loses its database
	sick := cellOf[culprit]
	pausedUntil := map[int]float64{}
	moved := 0

	// What happens at fixed times, once a second.
	tick := func(t float64) {
		at := func(h float64) bool { return t >= h*hour && t < h*hour+1 }
		if at(releaseAt) {
			var err error
			controller, err = cells.NewRelease(ctx, clock, fleet, "v2", cells.ReleaseConfig{AllAtOnce: n == 1})
			check(err)
		}
		if controller != nil && !over && int(t)%60 == 0 {
			var err error
			over, err = controller.Step(ctx)
			check(err)
			if over {
				out.ReleaseMin = Round((t-releaseAt*hour)/60, 0)
			}
		}
		if t >= crashAt*hour && t < crashAt*hour+600 { // ten minutes, two tries a second
			for i := 0; i < 2; i++ {
				jobs, _ := pools[sick].crash(t, t+20)
				for _, j := range jobs {
					fail(crash, j.customer)
					times.add(j.took, -1)
				}
			}
		}
		if n > 1 && t >= movesAt*hour && moved < cfg.Moves && int(t)%60 == 0 {
			customer := 40 + 7*moved // from its cell to the next
			cellOf[customer] = (cellOf[customer] + 1) % n
			pausedUntil[customer] = t + cfg.PauseMs/1000
			moved++
		}
	}
	second := -1.0
	for t := r.ExpFloat64() / (1.6 * cfg.Rate); t < 24*hour; t += r.ExpFloat64() / (1.6 * cfg.Rate) {
		for second+1 <= t {
			second++
			check(clock.Sleep(ctx, vclock.Epoch.Add(time.Duration(second)*time.Second).Sub(clock.Now())))
			tick(second)
		}
		if r.Float64()*1.6 > curve(t/hour) {
			continue
		}
		out.Requests++
		customer := people.pick(r)
		c, name, start := cellOf[customer], "", t
		name = fleet.names[c]
		failed := false
		switch {
		case c == broken && t >= databaseAt*hour && t < databaseAt*hour+900:
			fail(database, customer)
			failed = true
		case fleet.version[name] == "v2" && r.Float64() < 0.2:
			fail(release, customer)
			failed = true
		default:
			if until, ok := pausedUntil[customer]; ok && t < until {
				start = until
				out.Waited++
			}
			took, ok := pools[c].arrive(start, cfg.Service/1000*r.ExpFloat64(), patience, customer)
			if !ok {
				fail(crash, customer) // nothing else fills the queues on this day
				failed = true
			} else {
				times.add(took+start-t, 1)
			}
		}
		if h := t / hour; h > releaseAt-1 && h < databaseAt { // the controller needs no other hours
			fleet.health[name].Add(clock.Now(), fmt.Sprint(customer), 1, one(failed))
		}
	}
	all := map[int]bool{}
	for _, m := range hit {
		for c := range m {
			all[c] = true
		}
	}
	out.FailedPct = Round(100*float64(out.Failed)/float64(out.Requests), 3)
	out.Hit = len(all)
	out.HitPct = Round(100*float64(out.Hit)/float64(cfg.Customers), 1)
	out.ByRelease, out.ByCrash, out.ByDatabase = len(hit[release]), len(hit[crash]), len(hit[database])
	out.P50, out.P95, out.P99 = times.percentile(50), times.percentile(95), times.percentile(99)
	return out
}

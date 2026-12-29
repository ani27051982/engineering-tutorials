// Package sim is the deterministic simulation behind make load-test: readers
// and writers in two regions far from the main one, on a virtual clock,
// driving the real Region, Main and Link code. Distances, database time and
// replication lag are numbers added to the clock, so a run gives the same
// result on every machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"time"

	cr "tutorials/system-design/caching-layers/cross-region-cache"
)

// The fixed costs of the simulated network and machines.
const (
	CacheTime = time.Millisecond       // the regional cache, asked for the entry and the marker in one call
	DBTime    = 5 * time.Millisecond   // one database read or commit
	Timeout   = 500 * time.Millisecond // a call to a main region that does not answer
)

// Fault is one thing that goes wrong (or is repaired) during a run.
type Fault struct {
	At     time.Duration
	Region string
	Name   string
	Do     func(*cr.Region, *cr.Link, time.Time)
}

// Config describes one run.
type Config struct {
	Name         string
	Mode         string
	Lag          time.Duration // replication lag, 20% jitter
	Duration     time.Duration
	Regions      []string // of the regions that are not the main one
	ReadsPerSec  float64  // per region
	WritesPerSec float64  // in all, spread evenly over the main region and Regions
	Keys, Users  int      // users per region
	TTL          time.Duration
	StaleLimit   time.Duration
	ApplyPerSec  float64 // most log records a replica applies per second
	Faults       []Fault
	Seed         uint64
}

// Second is what happened in one second of a run.
type Second struct {
	Stale    int `json:"stale"`
	OwnStale int `json:"own_stale"`
	Stuck    int `json:"stuck"`
	FarReads int `json:"far_reads"`
	Refused  int `json:"refused_reads"`
	NoWrites int `json:"refused_writes"`
}

// Result is what one run measured. Reads of the main region are not
// simulated: they are never stale and never far.
type Result struct {
	Name          string   `json:"name"`
	Mode          string   `json:"mode"`
	LagMs         float64  `json:"lag_ms"`
	Reads         int      `json:"reads"`
	Writes        int      `json:"writes"`
	StaleReads    int      `json:"stale_reads"`
	StalePct      float64  `json:"stale_pct"`
	OwnReads      int      `json:"own_reads"`       // reads of a key that the reader has written during the run
	OwnStale      int      `json:"own_stale_reads"` // of those, older than the reader's own last write
	OwnStalePct   float64  `json:"own_stale_pct"`
	OwnStaleMoved int      `json:"own_stale_after_moving"` // of those, in the region the writer moved to
	Stuck         int      `json:"stuck_reads"`            // older than the region's own replica: a cache entry that should be gone
	LastStuckS    float64  `json:"last_stuck_read_s"`
	HitPct        float64  `json:"hit_pct"`
	FarReads      int      `json:"far_reads"`
	FarPct        float64  `json:"far_pct"`
	NeedlessFar   int      `json:"needless_far_reads"` // the local copy had the same version
	Waited        int      `json:"waited_for_replica"`
	P50Ms         float64  `json:"p50_ms"`
	P99Ms         float64  `json:"p99_ms"`
	RefusedReads  int      `json:"refused_reads"`
	RefusedWrites int      `json:"refused_writes"`
	MarkersPeak   int      `json:"markers_peak"`
	MarkersLost   int      `json:"markers_lost"`
	CaughtUpS     float64  `json:"caught_up_s"` // when the first region had no backlog again after a fault
	WrongAtEnd    int      `json:"wrong_entries_at_end"`
	Series        []Second `json:"series,omitempty"`
}

type event struct {
	at  time.Time
	seq int
	do  func(time.Time)
}

type events []event

func (e events) Len() int { return len(e) }
func (e events) Less(i, j int) bool {
	if e[i].at.Equal(e[j].at) {
		return e[i].seq < e[j].seq // same instant: first scheduled, first run
	}
	return e[i].at.Before(e[j].at)
}
func (e events) Swap(i, j int) { e[i], e[j] = e[j], e[i] }

// Push implements heap.Interface.
func (e *events) Push(x any) { *e = append(*e, x.(event)) }

// Pop implements heap.Interface.
func (e *events) Pop() any {
	old := *e
	last := old[len(old)-1]
	*e = old[:len(old)-1]
	return last
}

type user struct {
	home  int // region index
	token int64
	acked map[string]int64 // key -> version of this user's last acknowledged write
}

type run struct {
	cfg     Config
	p       cr.Protection
	rng     *rand.Rand
	zipf    []float64
	main    *cr.Main
	regions []*cr.Region
	links   []*cr.Link
	users   [][]*user
	queue   events
	seq     int
	res     Result
	hits    int
	samples []float64
}

// RTTs are the round trips from each region to the main one.
var RTTs = map[string]time.Duration{"eu-west": 80 * time.Millisecond, "ap-south": 190 * time.Millisecond}

func key(i int) string { return fmt.Sprintf("item-%d", i) }

// Run simulates one configuration.
func Run(cfg Config) Result {
	p, err := cr.ParseMode(cfg.Mode)
	if err != nil {
		panic(err) // the configurations are code, not input
	}
	r := &run{cfg: cfg, p: p, rng: rand.New(rand.NewPCG(cfg.Seed, 42)), main: cr.NewMain(),
		res: Result{Name: cfg.Name, Mode: cfg.Mode, LagMs: ms(cfg.Lag), Series: make([]Second, int(cfg.Duration/time.Second))}}
	r.build()
	end := cr.Epoch.Add(cfg.Duration)
	for len(r.queue) > 0 {
		e := heap.Pop(&r.queue).(event)
		for i, reg := range r.regions {
			reg.Pump(e.at)
			if i == 0 {
				r.watchCatchUp(reg, e.at)
			}
		}
		e.do(e.at)
	}
	r.finish(end)
	return r.res
}

func (r *run) build() {
	cfg := r.cfg
	total := 0.0
	for i := 0; i < cfg.Keys; i++ {
		r.main.Write(key(i), "v", cr.Epoch)
		total += 1 / math.Pow(float64(i+1), 0.9)
		r.zipf = append(r.zipf, total)
	}
	for i := range r.zipf {
		r.zipf[i] /= total
	}
	for i, name := range cfg.Regions {
		reg := cr.NewRegion(cr.RegionConfig{Name: name, RTT: RTTs[name], Lag: cfg.Lag, Jitter: 0.2, TTL: cfg.TTL,
			StaleLimit: cfg.StaleLimit, ApplyGap: time.Duration(float64(time.Second) / cfg.ApplyPerSec)}, r.main, cr.Epoch)
		// Start warm: every key cached, with expiries spread over one TTL.
		for k := 0; k < cfg.Keys; k++ {
			row, asOf := reg.ReadLocal(key(k))
			reg.Fill(row, asOf, cr.Epoch.Add(-time.Duration(r.rng.Float64()*float64(cfg.TTL))))
		}
		r.regions, r.links = append(r.regions, reg), append(r.links, cr.NewLink(3, time.Second))
		us := make([]*user, cfg.Users)
		for u := range us {
			us[u] = &user{home: i, acked: map[string]int64{}}
		}
		r.users = append(r.users, us)
		r.arrivals(cfg.ReadsPerSec, func(now time.Time) {
			r.read(i, us[r.rng.IntN(len(us))], r.pickKey(), now)
		})
	}
	r.arrivals(cfg.WritesPerSec, func(now time.Time) {
		// Writers live in every region alike. A write in the main region
		// commits at once and leaves nothing to do in the others.
		if from := r.rng.IntN(len(r.regions) + 1); from < len(r.regions) {
			r.write(from, r.users[from][r.rng.IntN(cfg.Users)], r.pickKey(), now)
		} else {
			r.main.Write(r.pickKey(), "v", now)
			r.res.Writes++
		}
	})
	for _, f := range cfg.Faults {
		r.at(cr.Epoch.Add(f.At), func(now time.Time) {
			for i, reg := range r.regions {
				if reg.Name() == f.Region {
					before := reg.Stats(now).Markers
					f.Do(reg, r.links[i], now)
					r.res.MarkersLost += max(0, before-reg.Stats(now).Markers)
				}
			}
		})
	}
}

func (r *run) at(t time.Time, do func(time.Time)) {
	r.seq++
	heap.Push(&r.queue, event{at: t, seq: r.seq, do: do})
}

// arrivals schedules Poisson arrivals for the whole run.
func (r *run) arrivals(perSec float64, do func(time.Time)) {
	for t := 0.0; ; {
		t += r.rng.ExpFloat64() / perSec
		if t >= r.cfg.Duration.Seconds() {
			return
		}
		r.at(cr.Epoch.Add(time.Duration(t*1e9)), do)
	}
}

func (r *run) pickKey() string { return key(sort.SearchFloat64s(r.zipf, r.rng.Float64())) }

// callMain charges for a call to the main region and then runs done with
// ok, or with !ok when the link is down (after the timeout, or at once when
// the breaker is open).
func (r *run) callMain(i int, now time.Time, there func(time.Time), done func(now time.Time, ok bool)) {
	link, half := r.links[i], r.regions[i].RTT()/2
	if !link.Allow(now) {
		done(now, false)
		return
	}
	r.at(now.Add(half), func(now time.Time) {
		if link.Down() {
			r.at(now.Add(Timeout-half), func(now time.Time) {
				link.Report(false, now)
				done(now, false)
			})
			return
		}
		there(now)
		r.at(now.Add(DBTime+half), func(now time.Time) {
			link.Report(true, now)
			done(now, true)
		})
	})
}

func (r *run) read(i int, u *user, k string, start time.Time) {
	reg := r.regions[i]
	committed, _ := r.main.Read(k)
	local, _ := reg.ReadLocal(k)
	mine := u.acked[k]
	done := func(row cr.Row, now time.Time) {
		r.sample(start, now)
		sec := r.second(start)
		if row.Version < committed.Version {
			r.res.StaleReads++
			sec.Stale++
		}
		if row.Version < local.Version {
			r.res.Stuck++
			sec.Stuck++
			r.res.LastStuckS = max(r.res.LastStuckS, round(start.Sub(cr.Epoch).Seconds(), 2))
		}
		if mine > 0 {
			r.res.OwnReads++
		}
		if row.Version < mine {
			r.res.OwnStale++
			sec.OwnStale++
			if i != u.home {
				r.res.OwnStaleMoved++
			}
		}
		u.token = max(u.token, row.Version)
	}
	var step func(waited time.Duration, now time.Time)
	step = func(waited time.Duration, now time.Time) {
		d := reg.Lookup(r.p, k, u.token, waited, now)
		switch d.Action {
		case cr.ActCache:
			r.hits++
			done(d.Entry.Row, now.Add(CacheTime))
		case cr.ActWait:
			if waited == 0 {
				r.res.Waited++
			}
			r.at(now.Add(cr.PollEvery), func(now time.Time) { step(waited+cr.PollEvery, now) })
		case cr.ActLocal:
			row, asOf := reg.ReadLocal(k)
			r.at(now.Add(CacheTime+DBTime), func(now time.Time) {
				reg.Fill(row, asOf, now)
				done(row, now)
			})
		case cr.ActMain:
			var row cr.Row
			var asOf int64
			r.callMain(i, now.Add(CacheTime), func(time.Time) { row, asOf = r.main.Read(k) }, func(now time.Time, ok bool) {
				if ok {
					r.res.FarReads++
					r.second(start).FarReads++
					if row.Version == local.Version {
						r.res.NeedlessFar++
					}
					reg.Fill(row, asOf, now)
					done(row, now)
				} else if old, ok := reg.StaleAnswer(k, now); ok {
					done(old, now)
				} else {
					r.res.RefusedReads++
					r.second(start).Refused++
				}
			})
		}
	}
	step(0, start)
}

// rereadAfter is when a writer looks at their own change again.
var rereadAfter = []time.Duration{100 * time.Millisecond, 500 * time.Millisecond, 2 * time.Second}

func (r *run) write(i int, u *user, k string, start time.Time) {
	reg := r.regions[i]
	t := reg.BeginWrite(r.p, k, start)
	r.res.MarkersPeak = max(r.res.MarkersPeak, reg.Stats(start).Markers)
	var c cr.Change
	r.callMain(i, start, func(now time.Time) { c = r.main.Write(k, "v", now) }, func(now time.Time, ok bool) {
		if !ok {
			reg.AbortWrite(t)
			r.res.RefusedWrites++
			r.second(start).NoWrites++
			return
		}
		reg.FinishWrite(t, c.Pos, now)
		r.res.Writes++
		u.acked[k] = c.Pos
		u.token = max(u.token, c.Pos)
		for _, after := range rereadAfter {
			where := i
			if r.rng.Float64() < 0.2 { // one reread in five comes from another region
				where = (i + 1) % len(r.regions)
			}
			if at := now.Add(after); at.Before(cr.Epoch.Add(r.cfg.Duration)) {
				r.at(at, func(now time.Time) { r.read(where, u, k, now) })
			}
		}
	})
}

func (r *run) second(t time.Time) *Second {
	return &r.res.Series[min(int(t.Sub(cr.Epoch)/time.Second), len(r.res.Series)-1)]
}

func (r *run) sample(start, end time.Time) {
	r.res.Reads++
	r.samples = append(r.samples, ms(end.Sub(start)))
}

// watchCatchUp notes when the first region has applied everything again
// after its last fault.
func (r *run) watchCatchUp(reg *cr.Region, now time.Time) {
	if n := len(r.cfg.Faults); n > 0 && r.res.CaughtUpS == 0 && now.After(cr.Epoch.Add(r.cfg.Faults[n-1].At)) &&
		reg.Stats(now).Age <= r.cfg.Lag+r.cfg.Lag/2 {
		r.res.CaughtUpS = round(now.Sub(cr.Epoch).Seconds(), 2)
	}
}

func (r *run) finish(end time.Time) {
	res := &r.res
	res.StalePct = pct(res.StaleReads, res.Reads)
	res.OwnStalePct = pct(res.OwnStale, res.OwnReads)
	res.HitPct = pct(r.hits, res.Reads)
	res.FarPct = pct(res.FarReads, res.Reads+res.RefusedReads)
	res.P50Ms = round(cr.Percentile(r.samples, 50), 1)
	res.P99Ms = round(cr.Percentile(r.samples, 99), 1)
	// Let everything that is on its way arrive, then compare each region
	// with the main database: an entry that is wrong now has no delete coming.
	settled := end.Add(10*r.cfg.Lag + time.Second)
	for _, reg := range r.regions {
		reg.Pump(settled)
		for k := 0; k < r.cfg.Keys; k++ {
			row, _ := r.main.Read(key(k))
			if e, ok := reg.Peek(key(k), settled); ok && e.Version != row.Version {
				res.WrongAtEnd++
			}
		}
	}
	if len(r.cfg.Faults) == 0 {
		res.Series = nil
	}
}

func ms(d time.Duration) float64 { return float64(d) / float64(time.Millisecond) }

func round(v float64, digits int) float64 {
	f := math.Pow(10, float64(digits))
	return math.Round(v*f) / f
}

func pct(n, of int) float64 {
	return round(100*float64(n)/float64(max(of, 1)), 3)
}

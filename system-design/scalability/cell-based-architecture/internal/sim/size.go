// How big may a cell be? One cell is loaded until it breaks. Its servers can
// be multiplied, its database can not: every request works in the database
// for a while, which gets slower the more requests are in there at once
// (locks, caches, latches), and every order waits its turn at the commit
// log.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"container/heap"
	"math"
	"math/rand/v2"
)

// SizeConfig describes one cell. Times are in milliseconds.
type SizeConfig struct {
	Servers    int     `json:"servers"`
	Slots      int     `json:"requests_at_once_per_server"`
	AppMs      float64 `json:"app_ms"`       // mean work in the server
	DBCores    int     `json:"db_cores"`     // requests that the database works on at once
	DBMs       float64 `json:"db_ms"`        // mean work in the database, when alone
	Contention float64 `json:"contention"`   // each other request there makes it slower by this share
	LogMs      float64 `json:"log_ms"`       // one commit after the other
	MovePerSec float64 `json:"moves_pages"`  // pages per second that a mover copies out meanwhile
	PageMs     float64 `json:"move_page_ms"` // work of one page in the database
	Seconds    float64 `json:"seconds"`
	Patience   float64 `json:"patience_ms"` // a client gives up after this
	Seed       uint64  `json:"seed"`
}

// DefaultSize is the cell of the example.
func DefaultSize() SizeConfig {
	return SizeConfig{Servers: 4, Slots: 8, AppMs: 25, DBCores: 8, DBMs: 6, Contention: 0.05, LogMs: 0.8, PageMs: 20,
		Seconds: 30, Patience: 1000, Seed: 5}
}

// SizePoint is the cell under one load.
type SizePoint struct {
	Rate      float64 `json:"requests_per_second"`
	Done      float64 `json:"answered_per_second"`
	P50       float64 `json:"p50_ms"`
	P99       float64 `json:"p99_ms"`
	FailedPct float64 `json:"failed_pct"`
	DBBusyPct float64 `json:"db_busy_pct"`
}

type event struct {
	at  float64
	seq int
	do  func()
}

type agenda []event

func (a agenda) Len() int { return len(a) }
func (a agenda) Less(i, j int) bool {
	return a[i].at < a[j].at || (a[i].at == a[j].at && a[i].seq < a[j].seq)
}
func (a agenda) Swap(i, j int) { a[i], a[j] = a[j], a[i] }

// Push is for container/heap.
func (a *agenda) Push(x any) { *a = append(*a, x.(event)) }

// Pop is for container/heap.
func (a *agenda) Pop() any {
	old := *a
	last := old[len(old)-1]
	*a = old[:len(old)-1]
	return last
}

// gate lets n jobs in at once and the others wait in order.
type gate struct {
	n, in int
	queue []func()
}

func (g *gate) enter(f func()) {
	if g.in < g.n {
		g.in++
		f()
		return
	}
	g.queue = append(g.queue, f)
}

func (g *gate) leave() {
	if len(g.queue) > 0 {
		next := g.queue[0]
		g.queue = g.queue[1:]
		next()
		return
	}
	g.in--
}

// LoadCell sends rate requests per second to the cell.
func LoadCell(cfg SizeConfig, rate float64) SizePoint {
	r := rand.New(rand.NewPCG(cfg.Seed, uint64(rate)))
	var todo agenda
	now, seq := 0.0, 0
	after := func(ms float64, f func()) {
		seq++
		heap.Push(&todo, event{now + ms, seq, f})
	}
	app, db, log := &gate{n: cfg.Servers * cfg.Slots}, &gate{n: cfg.DBCores}, &gate{n: 1}
	busy := 0.0
	inDB := func(ms float64, done func()) {
		db.enter(func() {
			took := ms * (1 + cfg.Contention*float64(db.in-1+len(db.queue)))
			busy += took
			after(took, func() { db.leave(); done() })
		})
	}
	var times histogram
	arrived, failed, answered := 0, 0, 0
	end := cfg.Seconds * 1000
	var arrive, page func()
	arrive = func() {
		if now >= end {
			return
		}
		start := now
		arrived++
		app.enter(func() {
			if now-start > cfg.Patience {
				failed++ // the client has gone; do not work for it
				app.leave()
				return
			}
			after(cfg.AppMs*r.ExpFloat64(), func() {
				inDB(cfg.DBMs*r.ExpFloat64(), func() {
					log.enter(func() {
						after(cfg.LogMs, func() {
							log.leave()
							app.leave()
							times.add((now-start)/1000, 1)
							if now-start > cfg.Patience {
								failed++
							} else if now < end {
								answered++
							}
						})
					})
				})
			})
		})
		after(1000/rate*r.ExpFloat64(), arrive)
	}
	page = func() {
		if now < end {
			inDB(cfg.PageMs, func() {})
			after(1000/cfg.MovePerSec, page)
		}
	}
	after(0, arrive)
	if cfg.MovePerSec > 0 {
		after(0, page)
	}
	for len(todo) > 0 {
		e := heap.Pop(&todo).(event)
		now = e.at
		e.do()
	}
	return SizePoint{Rate: rate, Done: Round(float64(answered)/cfg.Seconds, 0), P50: times.percentile(50), P99: times.percentile(99),
		FailedPct: Round(100*float64(failed)/float64(arrived), 1), DBBusyPct: math.Min(100, Round(100*busy/(end*float64(cfg.DBCores)), 0))}
}

// LargestLoad finds the largest load, in steps, at which the p99 stays
// within goal and nothing fails.
func LargestLoad(cfg SizeConfig, goal, step float64) float64 {
	low, high := 0.0, step
	fits := func(rate float64) bool {
		p := LoadCell(cfg, rate)
		return p.P99 <= goal && p.FailedPct == 0
	}
	for fits(high) {
		low, high = high, high*2
	}
	for high-low > step {
		mid := math.Round((low+high)/2/step) * step
		if fits(mid) {
			low = mid
		} else {
			high = mid
		}
	}
	return low
}

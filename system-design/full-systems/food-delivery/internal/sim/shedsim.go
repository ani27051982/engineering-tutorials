// Order spike at one API node: 32 workers, a FIFO queue, and the real
// Shedder deciding admission by priority class. Mix: 25% critical (place
// order, tablet and rider actions, 12 ms), 60% normal (menu, search,
// tracking, 6 ms), 15% optional (recommendations, 25 ms). Mean service
// time 10.35 ms, so the node's capacity is about 3,090 requests a second.
// Clients give up after 2 s; an answer after that is wasted work.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"container/heap"
	"fmt"
	"math"
	"math/rand/v2"
	"time"

	fd "tutorials/system-design/full-systems/food-delivery"
)

// ShedConfig is one spike configuration.
type ShedConfig struct {
	Name     string
	Rate     float64 // requests per second offered
	Shedding bool
}

// ShedConfigs are the three configurations of make load-test.
func ShedConfigs() []ShedConfig {
	return []ShedConfig{
		{Name: "normal dinner load (0.9x), shedding on", Rate: 2800, Shedding: true},
		{Name: "spike 2x, no shedding", Rate: 6200, Shedding: false},
		{Name: "spike 2x, priority shedding", Rate: 6200, Shedding: true},
	}
}

// ClassResult is one class's outcome.
type ClassResult struct {
	Class      string  `json:"class"`
	Offered    int     `json:"offered"`
	SuccessPct float64 `json:"answered_in_time_pct"`
	ShedPct    float64 `json:"shed_pct"`
	P99Ms      float64 `json:"p99_ms_of_answered_in_time"`
}

// ShedResult is one configuration's outcome.
type ShedResult struct {
	Name       string        `json:"name"`
	RatePerSec float64       `json:"offered_per_s"`
	GoodputRPS float64       `json:"goodput_per_s"`
	WastedPct  float64       `json:"wasted_work_pct"`
	MaxQueue   int           `json:"max_queue"`
	Classes    []ClassResult `json:"classes"`
}

type completion struct {
	at    time.Time
	seq   int
	class fd.Class
	start time.Time // arrival
}

type compq []completion

func (q compq) Len() int { return len(q) }
func (q compq) Less(i, j int) bool {
	if !q[i].at.Equal(q[j].at) {
		return q[i].at.Before(q[j].at)
	}
	return q[i].seq < q[j].seq
}
func (q compq) Swap(i, j int) { q[i], q[j] = q[j], q[i] }
func (q *compq) Push(x any)   { *q = append(*q, x.(completion)) }
func (q *compq) Pop() any {
	old := *q
	x := old[len(old)-1]
	*q = old[:len(old)-1]
	return x
}

// RunShed runs one configuration for 30 virtual seconds.
func RunShed(c ShedConfig) ShedResult {
	const workers = 32
	timeout := 2 * time.Second
	clock := fd.NewManualClock(fd.Epoch)
	sh := fd.NewShedder(128, c.Shedding, clock)
	rng := rand.New(rand.NewPCG(21, 21))
	svc := map[fd.Class]float64{fd.Critical: 12, fd.Normal: 6, fd.Optional: 25}
	type waiting struct {
		class   fd.Class
		arrived time.Time
	}
	var queue []waiting
	busy := 0
	done := &compq{}
	seq := 0
	offered := map[fd.Class]int{}
	ok := map[fd.Class]int{}
	shed := map[fd.Class]int{}
	lat := map[fd.Class][]float64{}
	workMs, wastedMs := 0.0, 0.0
	maxQ := 0
	start := func(w waiting, at time.Time) {
		d := svc[w.class] * (0.5 + rng.Float64())
		workMs += d
		seq++
		heap.Push(done, completion{at: at.Add(time.Duration(d * float64(time.Millisecond))), seq: seq, class: w.class, start: w.arrived})
		busy++
	}
	finish := func(upTo time.Time) {
		for done.Len() > 0 && !(*done)[0].at.After(upTo) {
			x := heap.Pop(done).(completion)
			busy--
			sh.Done()
			l := x.at.Sub(x.start)
			if l <= timeout {
				ok[x.class]++
				lat[x.class] = append(lat[x.class], float64(l.Microseconds())/1000)
			} else {
				wastedMs += svc[x.class]
			}
			if len(queue) > 0 {
				w := queue[0]
				queue = queue[1:]
				start(w, x.at)
			}
		}
	}
	now := fd.Epoch
	end := fd.Epoch.Add(30 * time.Second)
	for now.Before(end) {
		now = now.Add(time.Duration(-math.Log(1-rng.Float64()) / c.Rate * float64(time.Second)))
		finish(now)
		clock.Set(now)
		cl := fd.Normal
		switch x := rng.Float64(); {
		case x < 0.25:
			cl = fd.Critical
		case x >= 0.85:
			cl = fd.Optional
		}
		offered[cl]++
		if !sh.Admit(cl) {
			shed[cl]++
			continue
		}
		if busy < workers {
			start(waiting{cl, now}, now)
		} else {
			queue = append(queue, waiting{cl, now})
			maxQ = max(maxQ, len(queue))
		}
	}
	res := ShedResult{Name: c.Name, RatePerSec: c.Rate, MaxQueue: maxQ}
	good := 0
	for _, cl := range []fd.Class{fd.Critical, fd.Normal, fd.Optional} {
		n := offered[cl]
		good += ok[cl]
		res.Classes = append(res.Classes, ClassResult{Class: string(cl), Offered: n,
			SuccessPct: round1(100 * float64(ok[cl]) / float64(max(1, n))), ShedPct: round1(100 * float64(shed[cl]) / float64(max(1, n))),
			P99Ms: round1(fd.Percentile(lat[cl], 99))})
	}
	res.GoodputRPS = round1(float64(good) / 30)
	if workMs > 0 {
		res.WastedPct = round1(100 * wastedMs / workMs)
	}
	return res
}

// ShedTable formats the spike table.
func ShedTable(rs []ShedResult) string {
	out := fmt.Sprintf("%-40s %8s %9s %7s %8s %-10s %9s %7s %9s\n", "configuration", "offered", "goodput", "wasted", "max queue", "class", "in time", "shed", "p99 ms")
	for _, r := range rs {
		for i, c := range r.Classes {
			name, off, gp, wa, mq := "", "", "", "", ""
			if i == 0 {
				name, off, gp, wa, mq = r.Name, fmt.Sprintf("%.0f/s", r.RatePerSec), fmt.Sprintf("%.0f/s", r.GoodputRPS),
					fmt.Sprintf("%.0f%%", r.WastedPct), fmt.Sprint(r.MaxQueue)
			}
			out += fmt.Sprintf("%-40s %8s %9s %7s %8s %-10s %8.1f%% %6.1f%% %9.1f\n", name, off, gp, wa, mq, c.Class, c.SuccessPct, c.ShedPct, c.P99Ms)
		}
	}
	return out
}

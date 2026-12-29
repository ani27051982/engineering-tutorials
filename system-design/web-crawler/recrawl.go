// Recrawl scheduling: estimate how often each page changes from what past
// visits saw, revisit pages that change often sooner, and fetch with a
// conditional GET so an unchanged page costs a header, not a body.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"container/heap"
	"math"
	"time"
)

// PageHistory is what the crawler remembers about one page between visits.
type PageHistory struct {
	URL       string
	Visits    int           // visits after the first one (each compares with the one before)
	Changes   int           // visits that found the page changed
	Observed  time.Duration // total time between compared visits
	LastVisit time.Time
	// Hash and the validators from the last full download.
	Hash       string
	Validators Validators
}

// Observe records a visit at now. changed is whether the page differs from
// the last visit (a 200 with another content hash), false for a 304.
func (h *PageHistory) Observe(now time.Time, changed bool) {
	if !h.LastVisit.IsZero() {
		h.Visits++
		h.Observed += now.Sub(h.LastVisit)
		if changed {
			h.Changes++
		}
	}
	h.LastVisit = now
}

// ChangeRate estimates the page's change rate, in changes per second, from
// its visits, assuming changes arrive as a Poisson process.
//
// Counting "changes seen / time" underestimates: a visit sees at most one
// change even if there were five. Cho and Garcia-Molina ("Estimating
// Frequency of Change", 2003) give the estimator used here, for n visits
// at an average interval I that found a change X times:
//
//	rate = -ln((n - X + 0.5) / (n + 0.5)) / I
//
// The 0.5 terms keep it finite when every visit saw a change, and bias it
// down less than the naive ratio. ok is false before two visits.
//
// With no change seen yet the formula says 0, which would send the page
// straight to the longest interval after one quiet visit. Instead it
// assumes half a change over the time watched, so the interval grows step
// by step as the evidence piles up: by a factor of 1 + 2 x ChangesPerVisit
// per quiet visit, so it triples at the default 1 and doubles at 0.5.
func (h *PageHistory) ChangeRate() (perSecond float64, ok bool) {
	if h.Visits == 0 || h.Observed <= 0 {
		return 0, false
	}
	if h.Changes == 0 {
		return 0.5 / h.Observed.Seconds(), true
	}
	n, x := float64(h.Visits), float64(h.Changes)
	interval := h.Observed.Seconds() / n
	return -math.Log((n-x+0.5)/(n+0.5)) / interval, true
}

// RecrawlPolicy turns a change rate into the next revisit interval.
type RecrawlPolicy struct {
	// Initial is the interval before the rate is known; default 1 day.
	Initial time.Duration
	// Min and Max bound the interval; defaults 1 h and 30 days. Min is
	// what stops a page that changes every minute from taking the whole
	// budget: it will be stale most of the time however often it is
	// fetched, so extra visits buy little freshness.
	Min, Max time.Duration
	// Uniform ignores the change rate and always waits Initial.
	Uniform bool
	// ChangesPerVisit is how many changes, on average, may happen between
	// two visits; default 1. Lower revisits sooner (fresher, more
	// fetches): at 1 a page is fresh about 63% of the time, at 0.5 about
	// 79%, since freshness is (1 - e^-x) / x for x expected changes.
	ChangesPerVisit float64
	// SquareRoot makes the interval grow with the square root of the
	// time between changes instead of in proportion to it:
	// ChangesPerVisit x sqrt(T x 1h) for a page that changes every T.
	// Cho and Garcia-Molina showed that visiting in strict proportion to
	// the change rate is less fresh than even a uniform schedule with the
	// same number of fetches, because it pours them into pages that change
	// faster than they can be kept fresh. The optimum visits fast changers
	// more often than slow ones, but by less than their change rates differ,
	// which is roughly what a square root does.
	SquareRoot bool
}

func (p RecrawlPolicy) withDefaults() RecrawlPolicy {
	if p.Initial <= 0 {
		p.Initial = 24 * time.Hour
	}
	if p.Min <= 0 {
		p.Min = time.Hour
	}
	if p.Max <= 0 {
		p.Max = 30 * 24 * time.Hour
	}
	if p.ChangesPerVisit <= 0 {
		p.ChangesPerVisit = 1
	}
	return p
}

// Interval is how long to wait before revisiting h: ChangesPerVisit
// expected changes, ChangesPerVisit / rate, within [Min, Max].
func (p RecrawlPolicy) Interval(h *PageHistory) time.Duration {
	p = p.withDefaults()
	rate, ok := h.ChangeRate()
	if p.Uniform || !ok {
		return p.Initial
	}
	if rate <= 0 {
		return p.Max
	}
	d := time.Duration(p.ChangesPerVisit * float64(time.Second) / rate)
	if p.SquareRoot {
		hours := 1 / rate / 3600 // mean hours between changes
		d = time.Duration(p.ChangesPerVisit * math.Sqrt(hours) * float64(time.Hour))
	}
	if d < p.Min {
		d = p.Min
	}
	if d > p.Max {
		d = p.Max
	}
	return d
}

// RecrawlQueue orders pages by when they are due, earliest first (ties by
// URL, for determinism). It is the source of revisits that a continuous
// crawler mixes into its frontier.
type RecrawlQueue struct{ h recrawlHeap }

type recrawlEntry struct {
	url string
	due time.Time
}

type recrawlHeap []recrawlEntry

func (h recrawlHeap) Len() int { return len(h) }
func (h recrawlHeap) Less(i, j int) bool {
	if !h[i].due.Equal(h[j].due) {
		return h[i].due.Before(h[j].due)
	}
	return h[i].url < h[j].url
}
func (h recrawlHeap) Swap(i, j int) { h[i], h[j] = h[j], h[i] }
func (h *recrawlHeap) Push(x any)   { *h = append(*h, x.(recrawlEntry)) }
func (h *recrawlHeap) Pop() any {
	old := *h
	e := old[len(old)-1]
	*h = old[:len(old)-1]
	return e
}

// Schedule adds u, due at due.
func (q *RecrawlQueue) Schedule(u string, due time.Time) {
	heap.Push(&q.h, recrawlEntry{u, due})
}

// PopDue removes and returns the earliest page due at or before now.
func (q *RecrawlQueue) PopDue(now time.Time) (string, time.Time, bool) {
	if len(q.h) == 0 || q.h[0].due.After(now) {
		return "", time.Time{}, false
	}
	e := heap.Pop(&q.h).(recrawlEntry)
	return e.url, e.due, true
}

// Len is the number of scheduled pages.
func (q *RecrawlQueue) Len() int { return len(q.h) }

// HeaderBytes is what a 304 Not Modified costs on the wire (status line
// and headers), the model the load test and the recrawl scenario use.
const HeaderBytes = 300

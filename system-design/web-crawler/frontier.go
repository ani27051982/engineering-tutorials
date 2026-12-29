// Polite crawl frontier with one FIFO queue per host and a per-host delay, so
// no host gets concurrent or rapid requests.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"sync"
	"time"
)

// Item is one URL waiting in the frontier.
type Item struct {
	URL    string `json:"url"`
	Host   string `json:"host"`
	Depth  int    `json:"depth"`
	Parent string `json:"parent,omitempty"`
	// Hops is how many redirects in a row led to this URL (0 for a link).
	Hops int `json:"hops,omitempty"`
	// Priority picks the front queue in a MercatorFrontier (0 is the most
	// urgent); the simple Frontier ignores it.
	Priority int `json:"priority,omitempty"`
}

// Frontier is the crawler's to-do list, built for politeness the way the
// Mercator crawler's "back queues" are: one FIFO queue per host, and a
// time before which that host must not be contacted again.
//
//   - Pop only returns a URL whose host is idle and past its delay, so the
//     crawler never has two requests in flight to one host and always waits
//     the crawl delay between them.
//   - Among ready hosts, the one that has been ready longest goes first
//     (ties: the host seen first), so one big site cannot starve the others.
//   - Within a host, URLs come out in the order they were found, which is
//     breadth first: pages near the seed are fetched before deep ones.
//
// The delay is measured from when a fetch finishes (Done), not when it
// started, so a slow server automatically gets fewer requests.
//
// Hosts are scanned linearly, which is clear and fine for hundreds of hosts.
// A crawler with millions keeps the ready times in a min-heap instead.
type Frontier struct {
	mu           sync.Mutex
	clock        Clock
	defaultDelay time.Duration
	hosts        map[string]*hostQueue
	order        []string // hosts in first-seen order, for deterministic ties
	size         int
}

type hostQueue struct {
	items       []Item
	nextAllowed time.Time
	busy        bool
	delay       time.Duration
	hasDelay    bool
}

// NewFrontier returns an empty frontier that waits defaultDelay between two
// requests to the same host unless SetDelay overrides it for that host.
func NewFrontier(clock Clock, defaultDelay time.Duration) *Frontier {
	return &Frontier{clock: clock, defaultDelay: defaultDelay, hosts: map[string]*hostQueue{}}
}

func (f *Frontier) queue(host string) *hostQueue {
	q, ok := f.hosts[host]
	if !ok {
		q = &hostQueue{}
		f.hosts[host] = q
		f.order = append(f.order, host)
	}
	return q
}

// Push appends it to its host's queue. A new host is ready at once.
func (f *Frontier) Push(it Item) {
	f.mu.Lock()
	defer f.mu.Unlock()
	q := f.queue(it.Host)
	q.items = append(q.items, it)
	f.size++
}

// SetDelay sets the delay for one host, typically its robots.txt Crawl-delay.
func (f *Frontier) SetDelay(host string, d time.Duration) {
	f.mu.Lock()
	defer f.mu.Unlock()
	q := f.queue(host)
	q.delay, q.hasDelay = d, true
}

// Delay returns the delay that applies to host.
func (f *Frontier) Delay(host string) time.Duration {
	f.mu.Lock()
	defer f.mu.Unlock()
	if q, ok := f.hosts[host]; ok && q.hasDelay {
		return q.delay
	}
	return f.defaultDelay
}

// Pop returns the next URL that may be fetched now and marks its host busy
// until Done is called. ok is false when no host is ready.
func (f *Frontier) Pop() (it Item, ok bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	now := f.clock.Now()
	var best *hostQueue
	for _, h := range f.order {
		q := f.hosts[h]
		if q.busy || len(q.items) == 0 || q.nextAllowed.After(now) {
			continue
		}
		if best == nil || q.nextAllowed.Before(best.nextAllowed) {
			best = q
		}
	}
	if best == nil {
		return Item{}, false
	}
	it = best.items[0]
	best.items[0] = Item{} // let the GC have the string
	best.items = best.items[1:]
	best.busy = true
	f.size--
	return it, true
}

// Done marks host idle again and starts its crawl delay from now.
func (f *Frontier) Done(host string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	q := f.queue(host)
	q.busy = false
	d := f.defaultDelay
	if q.hasDelay {
		d = q.delay
	}
	q.nextAllowed = f.clock.Now().Add(d)
}

// DoneUntil marks host idle and sets when it may next be contacted, for a
// delay computed elsewhere (adaptive politeness).
func (f *Frontier) DoneUntil(host string, nextAllowed time.Time) {
	f.mu.Lock()
	defer f.mu.Unlock()
	q := f.queue(host)
	q.busy = false
	q.nextAllowed = nextAllowed
}

// NextReady returns how long until some idle host with queued URLs becomes
// ready (0 if one is ready now). ok is false when every queue is empty or
// every non-empty host is busy, so waiting would not help.
func (f *Frontier) NextReady() (wait time.Duration, ok bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	now := f.clock.Now()
	for _, h := range f.order {
		q := f.hosts[h]
		if q.busy || len(q.items) == 0 {
			continue
		}
		w := q.nextAllowed.Sub(now)
		if w < 0 {
			w = 0
		}
		if !ok || w < wait {
			wait, ok = w, true
		}
	}
	return wait, ok
}

// Len is the number of queued URLs over all hosts.
func (f *Frontier) Len() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.size
}

// Hosts returns the number of hosts the frontier has seen.
func (f *Frontier) Hosts() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return len(f.order)
}

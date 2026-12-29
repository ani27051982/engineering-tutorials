// Outlier ejection: the server-side counterpart of the client-side breaker.
// A load balancer (or a service mesh sidecar) watches each upstream host
// and takes a host that keeps failing out of rotation for a while, the way
// Envoy's outlier_detection does. Where a client breaker protects the
// caller from a whole dependency, ejection removes one bad host and keeps
// sending traffic to the healthy ones.
//
// This is a tool of its own: the lesson's HTTP service and its fake
// dependency do not use it. It runs in worked example 6 and in its tests.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"sort"
	"sync"
	"time"
)

// OutlierConfig configures an OutlierEjector.
type OutlierConfig struct {
	// Consecutive5xx ejects a host after this many failures in a row.
	Consecutive5xx int
	// BaseEjection is multiplied by the number of times the host has been
	// ejected, so a host that keeps failing stays out longer (capped at
	// MaxEjection). Each full BaseEjection back in rotation lowers that
	// number by one, so an old fault is forgotten again.
	BaseEjection time.Duration
	MaxEjection  time.Duration
	// MaxEjectionPercent is the largest share of hosts ejected at once (at
	// least one host may always be ejected). It stops a bad deploy of the
	// health signal itself from ejecting the whole pool.
	MaxEjectionPercent int
}

// DefaultOutlierConfig follows Envoy's defaults (5 in a row, 30 s base,
// 300 s max) with a 50% ejection cap suited to small pools.
func DefaultOutlierConfig() OutlierConfig {
	return OutlierConfig{Consecutive5xx: 5, BaseEjection: 30 * time.Second, MaxEjection: 300 * time.Second, MaxEjectionPercent: 50}
}

type hostState struct {
	consecutive  int
	timesEjected int
	until        time.Time
	backSince    time.Time // end of the last ejection
	requests     int
	failures     int
}

// OutlierEjector is a round-robin picker with outlier ejection. It is safe
// for concurrent use.
type OutlierEjector struct {
	cfg   OutlierConfig
	clock Clock

	mu        sync.Mutex
	hosts     []string
	st        map[string]*hostState
	next      int
	ejections int
}

// NewOutlierEjector creates an ejector over hosts.
func NewOutlierEjector(cfg OutlierConfig, clock Clock, hosts ...string) *OutlierEjector {
	o := &OutlierEjector{cfg: cfg, clock: clockOrReal(clock), hosts: append([]string(nil), hosts...), st: map[string]*hostState{}}
	for _, h := range hosts {
		o.st[h] = &hostState{}
	}
	return o
}

func (o *OutlierEjector) ejectedLocked(h string, now time.Time) bool {
	s := o.st[h]
	if s.until.IsZero() {
		return false
	}
	if !now.Before(s.until) {
		s.backSince = s.until
		s.until = time.Time{} // back in rotation; one more failure streak ejects it again
		s.consecutive = 0
		return false
	}
	return true
}

// Pick returns the next host in rotation, skipping ejected ones. If every
// host is ejected it returns the next host anyway (panic mode: some
// traffic beats none). An empty pool has no host to return: "".
func (o *OutlierEjector) Pick() string {
	o.mu.Lock()
	defer o.mu.Unlock()
	if len(o.hosts) == 0 {
		return ""
	}
	now := o.clock.Now()
	for i := 0; i < len(o.hosts); i++ {
		h := o.hosts[(o.next+i)%len(o.hosts)]
		if !o.ejectedLocked(h, now) {
			o.next = (o.next + i + 1) % len(o.hosts)
			return h
		}
	}
	h := o.hosts[o.next%len(o.hosts)]
	o.next = (o.next + 1) % len(o.hosts)
	return h
}

// Record reports one request to host and returns true if it caused an ejection.
func (o *OutlierEjector) Record(host string, ok bool) bool {
	o.mu.Lock()
	defer o.mu.Unlock()
	s, found := o.st[host]
	if !found {
		return false
	}
	now := o.clock.Now()
	// Refresh the ejection first: if it just ended, the streak restarts at
	// zero and this failure is the first of the new streak.
	stillEjected := o.ejectedLocked(host, now)
	s.requests++
	if ok {
		s.consecutive = 0
		return false
	}
	s.failures++
	s.consecutive++
	if stillEjected || o.cfg.Consecutive5xx <= 0 || s.consecutive < o.cfg.Consecutive5xx {
		return false
	}
	ejected := 0
	for _, h := range o.hosts {
		if o.ejectedLocked(h, now) {
			ejected++
		}
	}
	limit := len(o.hosts) * o.cfg.MaxEjectionPercent / 100
	if limit < 1 {
		limit = 1
	}
	if ejected >= limit {
		return false
	}
	if s.timesEjected > 0 && o.cfg.BaseEjection > 0 {
		s.timesEjected -= int(min(int64(s.timesEjected), int64(now.Sub(s.backSince)/o.cfg.BaseEjection)))
	}
	s.timesEjected++
	d := o.cfg.BaseEjection * time.Duration(s.timesEjected)
	if o.cfg.MaxEjection > 0 && d > o.cfg.MaxEjection {
		d = o.cfg.MaxEjection
	}
	s.until = now.Add(d)
	o.ejections++
	return true
}

// Ejected returns the hosts that are out of rotation now, sorted.
func (o *OutlierEjector) Ejected() []string {
	o.mu.Lock()
	defer o.mu.Unlock()
	now := o.clock.Now()
	var out []string
	for _, h := range o.hosts {
		if o.ejectedLocked(h, now) {
			out = append(out, h)
		}
	}
	sort.Strings(out)
	return out
}

// Ejections returns how many ejections happened in total.
func (o *OutlierEjector) Ejections() int {
	o.mu.Lock()
	defer o.mu.Unlock()
	return o.ejections
}

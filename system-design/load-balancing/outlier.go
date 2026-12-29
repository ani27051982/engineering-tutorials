// Envoy-style outlier detection: eject a backend after consecutive 5xx, or
// when its success rate is a statistical outlier, or when its failure
// percentage is above a threshold, never ejecting more than a set share of
// the pool (though always allowing one), with ejection times that grow for
// repeat offenders.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"math"
	"sync"
	"time"
)

// OutlierConfig mirrors the most important fields of Envoy's
// outlier_detection block. DefaultOutlierConfig gives Envoy's defaults.
type OutlierConfig struct {
	// Consecutive5xx ejects a backend after this many failures in a row
	// (5xx, connection errors and timeouts). 0 disables the check.
	Consecutive5xx int
	// Interval is how often success rates are evaluated and counters reset.
	Interval time.Duration
	// BaseEjectionTime is multiplied by the number of times a backend has
	// been ejected, so a backend that keeps failing stays out longer.
	BaseEjectionTime time.Duration
	// MaxEjectionTime caps the growing ejection time.
	MaxEjectionTime time.Duration
	// MaxEjectionPercent is the largest share of the pool that may be
	// ejected at once. At least one backend may always be ejected.
	MaxEjectionPercent int

	// Success-rate ejection: a backend with at least
	// SuccessRateRequestVolume requests in the interval is ejected when
	// its success rate is below mean - StdevFactor * stdev of all such
	// backends, provided at least SuccessRateMinimumHosts qualify.
	// StdevFactor 0 disables the check.
	//
	// The check is relative, as in Envoy: it has no lower bar. When every
	// other backend is at 100% the standard deviation is tiny, and a single
	// error in the interval is enough to eject a healthy backend.
	SuccessRateMinimumHosts  int
	SuccessRateRequestVolume int
	SuccessRateStdevFactor   float64

	// Failure-percentage ejection: a backend with at least
	// FailurePercentageRequestVolume requests whose failure percentage is
	// at or above FailurePercentageThreshold is ejected. 0 disables it.
	FailurePercentageThreshold     int
	FailurePercentageMinimumHosts  int
	FailurePercentageRequestVolume int
}

// DefaultOutlierConfig returns Envoy's documented defaults, with
// failure-percentage ejection (off by default in Envoy) left off.
func DefaultOutlierConfig() OutlierConfig {
	return OutlierConfig{
		Consecutive5xx:           5,
		Interval:                 10 * time.Second,
		BaseEjectionTime:         30 * time.Second,
		MaxEjectionTime:          300 * time.Second,
		MaxEjectionPercent:       10,
		SuccessRateMinimumHosts:  5,
		SuccessRateRequestVolume: 100,
		SuccessRateStdevFactor:   1.9,
	}
}

// Ejection describes one ejection, for metrics and logs.
type Ejection struct {
	Backend  *Backend
	Reason   string // consecutive_5xx, success_rate or failure_percentage
	Until    time.Time
	Multiple int // how many times this backend has been ejected (sets the duration)
}

// OutlierDetector decides from real traffic whether a backend is an
// outlier. It is the advanced version of PassiveHealth: consecutive
// failures catch a dead backend fast, and the interval-based checks catch a
// backend that is merely worse than its peers (fails 30% of requests while
// the others fail 0.1%), which a consecutive counter never notices because
// one success resets it.
//
// The evaluation runs lazily: every Record or Alive call checks whether an
// interval has passed on the injected clock. That keeps it deterministic in
// tests and simulations and needs no background goroutine.
type OutlierDetector struct {
	mu        sync.Mutex
	cfg       OutlierConfig
	now       Clock
	hosts     map[*Backend]*outlierHost
	order     []*Backend
	nextSweep time.Time
	observer  func(Ejection)
	skipped   int // ejections refused by MaxEjectionPercent
}

type outlierHost struct {
	consecutive  int
	ok, failed   int // this interval
	ejectedUntil time.Time
	back         time.Time // when the last ejection ended
	multiplier   int
}

// NewOutlierDetector creates a detector for the given backends. A nil clock
// means time.Now. Backends that are not listed are added on first use.
func NewOutlierDetector(cfg OutlierConfig, now Clock, backends ...*Backend) *OutlierDetector {
	if now == nil {
		now = time.Now
	}
	if cfg.Interval <= 0 {
		cfg.Interval = 10 * time.Second
	}
	if cfg.BaseEjectionTime <= 0 {
		cfg.BaseEjectionTime = 30 * time.Second
	}
	if cfg.MaxEjectionTime < cfg.BaseEjectionTime {
		cfg.MaxEjectionTime = cfg.BaseEjectionTime * 10
	}
	if cfg.MaxEjectionPercent <= 0 {
		cfg.MaxEjectionPercent = 10
	}
	o := &OutlierDetector{cfg: cfg, now: now, hosts: map[*Backend]*outlierHost{}}
	o.nextSweep = now().Add(cfg.Interval)
	for _, b := range backends {
		o.host(b)
	}
	return o
}

// Remove forgets b, for a backend that has left the pool. A backend that is
// not removed still counts when MaxEjectionPercent is applied, so the
// ghosts of old deploys would raise the number of live backends that may go.
func (o *OutlierDetector) Remove(b *Backend) {
	o.mu.Lock()
	defer o.mu.Unlock()
	if _, ok := o.hosts[b]; !ok {
		return
	}
	delete(o.hosts, b)
	for i, x := range o.order {
		if x == b {
			o.order = append(o.order[:i], o.order[i+1:]...)
			break
		}
	}
}

// OnEject registers a callback (metrics, logs) called for every ejection.
// It runs with the detector's lock held, so it must not call back into it.
func (o *OutlierDetector) OnEject(f func(Ejection)) {
	o.mu.Lock()
	o.observer = f
	o.mu.Unlock()
}

func (o *OutlierDetector) host(b *Backend) *outlierHost {
	h, ok := o.hosts[b]
	if !ok {
		h = &outlierHost{}
		o.hosts[b] = h
		o.order = append(o.order, b)
	}
	return h
}

// Alive reports whether b may receive traffic (it is not ejected).
func (o *OutlierDetector) Alive(b *Backend) bool {
	o.mu.Lock()
	defer o.mu.Unlock()
	now := o.now()
	o.maybeSweep(now)
	h := o.host(b)
	expire(h, now)
	return h.ejectedUntil.IsZero()
}

// expire ends an ejection whose time is up. The multiplier is kept and only
// decays over clean intervals, so a flapping backend is not forgiven at once.
func expire(h *outlierHost, now time.Time) {
	if !h.ejectedUntil.IsZero() && !now.Before(h.ejectedUntil) {
		h.back = h.ejectedUntil
		h.ejectedUntil = time.Time{}
		h.consecutive = 0
	}
}

// Record reports the outcome of one request to b. ok is false for a 5xx,
// a connection error or a timeout. It returns the ejection it caused, if
// any.
func (o *OutlierDetector) Record(b *Backend, ok bool) *Ejection {
	o.mu.Lock()
	defer o.mu.Unlock()
	now := o.now()
	o.maybeSweep(now)
	h := o.host(b)
	expire(h, now)
	if ok {
		h.ok++
		h.consecutive = 0
		return nil
	}
	h.failed++
	h.consecutive++
	if o.cfg.Consecutive5xx > 0 && h.consecutive >= o.cfg.Consecutive5xx && h.ejectedUntil.IsZero() {
		h.consecutive = 0
		return o.eject(b, h, "consecutive_5xx", now)
	}
	return nil
}

// Ejected returns the backends currently ejected, in registration order.
func (o *OutlierDetector) Ejected() []*Backend {
	o.mu.Lock()
	defer o.mu.Unlock()
	now := o.now()
	var out []*Backend
	for _, b := range o.order {
		if h := o.hosts[b]; !h.ejectedUntil.IsZero() && now.Before(h.ejectedUntil) {
			out = append(out, b)
		}
	}
	return out
}

// Skipped returns how many ejections MaxEjectionPercent prevented.
func (o *OutlierDetector) Skipped() int {
	o.mu.Lock()
	defer o.mu.Unlock()
	return o.skipped
}

// eject applies MaxEjectionPercent and the growing ejection time. Caller
// holds the lock.
func (o *OutlierDetector) eject(b *Backend, h *outlierHost, reason string, now time.Time) *Ejection {
	ejected := 0
	for _, x := range o.order {
		if hx := o.hosts[x]; !hx.ejectedUntil.IsZero() && now.Before(hx.ejectedUntil) {
			ejected++
		}
	}
	limit := len(o.order) * o.cfg.MaxEjectionPercent / 100
	if limit < 1 {
		limit = 1
	}
	if ejected+1 > limit {
		// Ejecting more would leave too little capacity: the remaining
		// backends would melt under the extra load. Better to keep
		// sending some traffic to a bad backend than to none at all.
		o.skipped++
		return nil
	}
	h.multiplier++
	d := o.cfg.BaseEjectionTime * time.Duration(h.multiplier)
	if d > o.cfg.MaxEjectionTime {
		d = o.cfg.MaxEjectionTime
	}
	h.ejectedUntil = now.Add(d)
	e := Ejection{Backend: b, Reason: reason, Until: h.ejectedUntil, Multiple: h.multiplier}
	if o.observer != nil {
		o.observer(e)
	}
	return &e
}

// maybeSweep runs every interval that has elapsed. Caller holds the lock.
func (o *OutlierDetector) maybeSweep(now time.Time) {
	for !now.Before(o.nextSweep) {
		o.sweep(o.nextSweep)
		o.nextSweep = o.nextSweep.Add(o.cfg.Interval)
	}
}

// sweep evaluates success rate and failure percentage over the interval
// that just ended, then resets the counters.
func (o *OutlierDetector) sweep(now time.Time) {
	type cand struct {
		b    *Backend
		h    *outlierHost
		rate float64
	}
	var srHosts, fpHosts []cand
	for _, b := range o.order {
		h := o.hosts[b]
		expire(h, now)
		if !h.ejectedUntil.IsZero() {
			continue
		}
		total := h.ok + h.failed
		if total == 0 {
			continue
		}
		rate := float64(h.ok) / float64(total)
		if total >= o.cfg.SuccessRateRequestVolume {
			srHosts = append(srHosts, cand{b, h, rate})
		}
		if total >= o.cfg.FailurePercentageRequestVolume {
			fpHosts = append(fpHosts, cand{b, h, rate})
		}
	}

	// Success rate: compare each backend with its peers. With n backends a
	// single outlier can be at most sqrt(n-1) standard deviations below
	// the mean (population stdev), so a factor of 1.9 can never eject
	// anything with 4 or fewer qualifying backends: that is why Envoy's
	// success_rate_minimum_hosts defaults to 5, and why small pools need
	// failure-percentage ejection instead.
	if o.cfg.SuccessRateStdevFactor > 0 && len(srHosts) >= max(o.cfg.SuccessRateMinimumHosts, 2) {
		mean := 0.0
		for _, c := range srHosts {
			mean += c.rate
		}
		mean /= float64(len(srHosts))
		variance := 0.0
		for _, c := range srHosts {
			variance += (c.rate - mean) * (c.rate - mean)
		}
		stdev := math.Sqrt(variance / float64(len(srHosts)))
		threshold := mean - o.cfg.SuccessRateStdevFactor*stdev
		for _, c := range srHosts {
			if c.rate < threshold && c.h.ejectedUntil.IsZero() {
				o.eject(c.b, c.h, "success_rate", now)
			}
		}
	}

	// Failure percentage: an absolute bar, so it works for small pools.
	if o.cfg.FailurePercentageThreshold > 0 && len(fpHosts) >= max(o.cfg.FailurePercentageMinimumHosts, 1) {
		for _, c := range fpHosts {
			if (1-c.rate)*100 >= float64(o.cfg.FailurePercentageThreshold) && c.h.ejectedUntil.IsZero() {
				o.eject(c.b, c.h, "failure_percentage", now)
			}
		}
	}

	intervalStart := now.Add(-o.cfg.Interval)
	for _, b := range o.order {
		h := o.hosts[b]
		// A backend that stayed in rotation for a whole clean interval
		// slowly earns back a shorter ejection time, as in Envoy. One that
		// only just came back has not proved anything yet.
		inWholeInterval := h.ejectedUntil.IsZero() && !h.back.After(intervalStart)
		if inWholeInterval && h.failed == 0 && h.multiplier > 0 {
			h.multiplier--
		}
		h.ok, h.failed = 0, 0
	}
}

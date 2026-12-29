// Adaptive politeness (a per-host delay that follows the server's response
// time and backs off on 429 and 503 with Retry-After) and a DNS cache.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"context"
	"errors"
	"fmt"
	"math"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

// PolitenessConfig tunes the adaptive delay; zero values take the defaults.
type PolitenessConfig struct {
	// MinDelay is the delay when robots.txt sets none and the server is
	// fast; default 1 s.
	MinDelay time.Duration
	// MaxDelay caps the adaptive part (a robots.txt Crawl-delay above it
	// is still honoured); default 60 s.
	MaxDelay time.Duration
	// LatencyFactor: the delay is at least this many times the host's
	// smoothed response time, so a server that slows down under load gets
	// fewer requests (Heritrix calls it the delay factor); default 4.
	LatencyFactor float64
	// Alpha is the weight of the newest response time in the moving
	// average; default 0.3.
	Alpha float64
	// MaxRetryAfter caps how long a Retry-After may pause a host (a broken
	// server sending "Retry-After: 86400" should not stop it for a day
	// without a person looking); default 1 h.
	MaxRetryAfter time.Duration
}

func (c PolitenessConfig) withDefaults() PolitenessConfig {
	if c.MinDelay <= 0 {
		c.MinDelay = time.Second
	}
	if c.MaxDelay <= 0 {
		c.MaxDelay = time.Minute
	}
	if c.LatencyFactor <= 0 {
		c.LatencyFactor = 4
	}
	if c.Alpha <= 0 || c.Alpha > 1 {
		c.Alpha = 0.3
	}
	if c.MaxRetryAfter <= 0 {
		c.MaxRetryAfter = time.Hour
	}
	return c
}

// Politeness keeps the adaptive delay of every host.
//
// The delay after a response is
//
//	clamp(max(MinDelay, LatencyFactor x smoothed latency) x backoff, MaxDelay)
//
// and never less than the host's robots.txt Crawl-delay. backoff doubles on
// every 429, 503 or timeout (until the delay has reached MaxDelay) and
// halves on every good answer, so the crawler does not hammer a server the
// moment it recovers. Any other 5xx is neither: a server that answers 500
// has not recovered, so the back-off stays as it is. A 429 or 503 with Retry-After pauses the host for that long;
// without one, for the doubled delay. A server that is struggling thus
// sees the crawler slow down within one request, and a retry storm cannot
// build up because the host is paused for every URL at once.
type Politeness struct {
	mu    sync.Mutex
	cfg   PolitenessConfig
	hosts map[string]*hostPoliteness
}

type hostPoliteness struct {
	robots     time.Duration
	hasRobots  bool
	ewma       time.Duration
	backoff    float64
	strikes    int
	pauseUntil time.Time
}

// NewPoliteness returns an empty table.
func NewPoliteness(cfg PolitenessConfig) *Politeness {
	return &Politeness{cfg: cfg.withDefaults(), hosts: map[string]*hostPoliteness{}}
}

func (p *Politeness) host(h string) *hostPoliteness {
	s := p.hosts[h]
	if s == nil {
		s = &hostPoliteness{backoff: 1}
		p.hosts[h] = s
	}
	return s
}

// SetRobotsDelay records the host's robots.txt Crawl-delay (a floor).
func (p *Politeness) SetRobotsDelay(host string, d time.Duration) {
	p.mu.Lock()
	defer p.mu.Unlock()
	s := p.host(host)
	s.robots, s.hasRobots = d, true
}

// Delay is the host's current delay between two requests.
func (p *Politeness) Delay(host string) time.Duration {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.delay(p.host(host))
}

// base is the delay in ns before the back-off.
func (p *Politeness) base(s *hostPoliteness) float64 {
	return math.Max(float64(p.cfg.MinDelay), p.cfg.LatencyFactor*float64(s.ewma))
}

func (p *Politeness) delay(s *hostPoliteness) time.Duration {
	// Cap as a float: converting first would overflow for a large back-off.
	d := time.Duration(math.Min(p.base(s)*s.backoff, float64(p.cfg.MaxDelay)))
	if s.hasRobots && s.robots > d {
		d = s.robots
	}
	return d
}

// Observe records one response from host (status 0 for a timeout or a
// connection error) that took latency and finished at now, and returns
// when the host may next be contacted.
func (p *Politeness) Observe(host string, now time.Time, latency time.Duration, status int, retryAfter time.Duration) time.Time {
	p.mu.Lock()
	defer p.mu.Unlock()
	s := p.host(host)
	if s.ewma == 0 {
		s.ewma = latency
	} else {
		s.ewma = time.Duration(p.cfg.Alpha*float64(latency) + (1-p.cfg.Alpha)*float64(s.ewma))
	}
	next := now
	if Overloaded(status) {
		s.strikes++
		// Stop doubling once the delay is at its cap, or a long outage would
		// take as many good answers to forget as it had failures.
		if p.base(s)*s.backoff < float64(p.cfg.MaxDelay) {
			s.backoff *= 2
		}
		pause := p.delay(s)
		if retryAfter > 0 {
			pause = retryAfter
			if pause > p.cfg.MaxRetryAfter {
				pause = p.cfg.MaxRetryAfter
			}
		}
		if until := now.Add(pause); until.After(s.pauseUntil) {
			s.pauseUntil = until
		}
	} else if status < 500 {
		s.strikes = 0
		if s.backoff > 1 {
			s.backoff /= 2
			if s.backoff < 1 {
				s.backoff = 1
			}
		}
	}
	next = next.Add(p.delay(s))
	if s.pauseUntil.After(next) {
		next = s.pauseUntil
	}
	return next
}

// takeHost removes and returns what is known about host, for a hand-off to
// another node (nil if nothing is).
func (p *Politeness) takeHost(host string) *hostPoliteness {
	p.mu.Lock()
	defer p.mu.Unlock()
	s := p.hosts[host]
	delete(p.hosts, host)
	return s
}

// giveHost installs the state takeHost returned.
func (p *Politeness) giveHost(host string, s *hostPoliteness) {
	if s == nil {
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.hosts[host] = s
}

// Strikes is the number of overload answers in a row from host.
func (p *Politeness) Strikes(host string) int {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.host(host).strikes
}

// Overloaded reports whether status asks the client to slow down: 429 Too
// Many Requests, 503 Service Unavailable, or 0 (timeout, refused).
func Overloaded(status int) bool {
	return status == http.StatusTooManyRequests || status == http.StatusServiceUnavailable || status == 0
}

// ParseRetryAfter reads a Retry-After header: either delay-seconds ("120")
// or an HTTP-date, measured from now. It returns 0 when the header is
// absent or unreadable, and the longest Duration when the number is too big
// for one (Politeness then caps it at MaxRetryAfter).
func ParseRetryAfter(v string, now time.Time) time.Duration {
	v = strings.TrimSpace(v)
	if v == "" {
		return 0
	}
	if secs, err := strconv.ParseInt(v, 10, 64); err == nil || errors.Is(err, strconv.ErrRange) {
		if secs < 0 {
			return 0
		}
		if secs > int64(math.MaxInt64/time.Second) {
			return math.MaxInt64
		}
		return time.Duration(secs) * time.Second
	}
	if t, err := http.ParseTime(v); err == nil && t.After(now) {
		return t.Sub(now)
	}
	return 0
}

// Resolver looks up a host name; *net.Resolver satisfies it.
type Resolver interface {
	LookupHost(ctx context.Context, host string) ([]string, error)
}

// DNSStats counts what the cache did.
type DNSStats struct {
	Lookups  int `json:"lookups"`  // calls to Lookup
	Hits     int `json:"hits"`     // answered from the cache (positive or negative)
	Resolved int `json:"resolved"` // queries sent to the resolver
	Failures int `json:"failures"` // resolver errors (then cached for NegativeTTL)
}

// DNSCache caches host -> address. Mercator's authors found that DNS
// lookups, not fetches, were the crawler's first bottleneck: a resolver
// call can take far longer than the page download, and the resolver they
// had handled one query at a time. (Go's resolver runs queries for different
// hosts in parallel; the wait per query is the same.) A crawler resolves
// each host once per TTL and caches failures too, so a dead domain linked
// from a thousand pages costs one query, not a thousand. Lookups of one host
// at the same time share one query.
type DNSCache struct {
	mu          sync.Mutex
	resolver    Resolver
	clock       Clock
	TTL         time.Duration // default 5 min
	NegativeTTL time.Duration // default 1 min
	entries     map[string]dnsEntry
	pending     map[string]chan struct{} // host -> closed when its query ends
	sweepAt     int                      // drop expired entries at this size
	stats       DNSStats
}

// dnsSweepMin is the smallest cache worth sweeping for expired entries.
const dnsSweepMin = 1024

type dnsEntry struct {
	addr    string
	err     error
	expires time.Time
}

// NewDNSCache wraps r (nil: net.DefaultResolver) with a cache on clock.
func NewDNSCache(r Resolver, clock Clock) *DNSCache {
	if r == nil {
		r = net.DefaultResolver
	}
	if clock == nil {
		clock = SystemClock{}
	}
	return &DNSCache{resolver: r, clock: clock, TTL: 5 * time.Minute, NegativeTTL: time.Minute, entries: map[string]dnsEntry{},
		pending: map[string]chan struct{}{}, sweepAt: dnsSweepMin}
}

// Lookup returns the first address of host. An IP literal is returned as is.
func (d *DNSCache) Lookup(ctx context.Context, host string) (string, error) {
	if net.ParseIP(host) != nil {
		return host, nil
	}
	d.mu.Lock()
	d.stats.Lookups++
	for {
		if e, ok := d.entries[host]; ok && d.clock.Now().Before(e.expires) {
			d.stats.Hits++
			d.mu.Unlock()
			return e.addr, e.err
		}
		wait, ok := d.pending[host]
		if !ok {
			break // nobody is asking: this call does
		}
		d.mu.Unlock()
		select {
		case <-wait:
		case <-ctx.Done():
			return "", ctx.Err()
		}
		d.mu.Lock()
	}
	done := make(chan struct{})
	d.pending[host] = done
	d.stats.Resolved++
	d.mu.Unlock()
	defer func() {
		d.mu.Lock()
		delete(d.pending, host)
		d.mu.Unlock()
		close(done)
	}()

	now := d.clock.Now()
	addrs, err := d.resolver.LookupHost(ctx, host)
	e := dnsEntry{expires: now.Add(d.TTL)}
	switch {
	case err != nil:
		e.err, e.expires = err, now.Add(d.NegativeTTL)
	case len(addrs) == 0:
		e.err, e.expires = fmt.Errorf("no address for %s", host), now.Add(d.NegativeTTL)
	default:
		e.addr = addrs[0]
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if e.err != nil {
		d.stats.Failures++
		if ctx.Err() != nil {
			// This caller gave up; that says nothing about the host, so the
			// next caller asks again.
			return "", e.err
		}
	}
	d.store(host, e, now)
	return e.addr, e.err
}

// store adds an entry. When the cache has doubled since the last sweep it
// first drops what has expired, so it holds the hosts of about the last TTL
// and not every host ever seen.
func (d *DNSCache) store(host string, e dnsEntry, now time.Time) {
	if len(d.entries) >= d.sweepAt {
		for h, old := range d.entries {
			if !now.Before(old.expires) {
				delete(d.entries, h)
			}
		}
		d.sweepAt = max(dnsSweepMin, 2*len(d.entries))
	}
	d.entries[host] = e
}

// Stats returns a copy of the counters.
func (d *DNSCache) Stats() DNSStats {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.stats
}

// DialContext is a dial function for http.Transport that resolves the host
// through the cache, so an HTTPFetcher's connections share it.
func (d *DNSCache) DialContext(dialer *net.Dialer) func(ctx context.Context, network, addr string) (net.Conn, error) {
	if dialer == nil {
		dialer = &net.Dialer{Timeout: 10 * time.Second}
	}
	return func(ctx context.Context, network, addr string) (net.Conn, error) {
		host, port, err := net.SplitHostPort(addr)
		if err != nil {
			return nil, err
		}
		ip, err := d.Lookup(ctx, host)
		if err != nil {
			return nil, err
		}
		return dialer.DialContext(ctx, network, net.JoinHostPort(ip, port))
	}
}

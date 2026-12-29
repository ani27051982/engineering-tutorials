// Active health checking: probe every backend on a jittered interval and
// flip it unhealthy or healthy only after several results in a row.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"context"
	"errors"
	"math/rand/v2"
	"net/http"
	"sync"
	"time"
)

// Probe checks one backend and returns nil if it is healthy. It must be safe
// for concurrent use: Tick runs the probes that are due at the same time.
type Probe func(ctx context.Context, b *Backend) error

// HTTPProbe returns a Probe that GETs path (for example "/healthz") on the
// backend's URL and treats any 2xx as healthy. It does not follow redirects:
// a /healthz that answers 302 to a login page says nothing good about the
// backend, even if the login page itself is a 200.
func HTTPProbe(client *http.Client, path string) Probe {
	if client == nil {
		client = http.DefaultClient
	}
	noRedirect := *client
	noRedirect.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	return func(ctx context.Context, b *Backend) error {
		if b.URL == nil {
			return errors.New("lb: backend has no URL")
		}
		u := *b.URL
		u.Path = path
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, u.String(), nil)
		if err != nil {
			return err
		}
		resp, err := noRedirect.Do(req)
		if err != nil {
			return err
		}
		resp.Body.Close()
		if resp.StatusCode < 200 || resp.StatusCode > 299 {
			return errors.New("lb: health check status " + resp.Status)
		}
		return nil
	}
}

// ActiveHealthConfig configures ActiveHealth. The defaults match common
// Envoy and HAProxy settings.
type ActiveHealthConfig struct {
	// Interval between probes of one backend (default 5 s).
	Interval time.Duration
	// Jitter spreads probes: each next probe is Interval * (1 +/- Jitter),
	// drawn uniformly. 0.2 means +/-20%. Without jitter, 1,000 proxies
	// restarted by one deploy probe every backend in the same millisecond,
	// forever.
	Jitter float64
	// Timeout for one probe (default 1 s).
	Timeout time.Duration
	// UnhealthyThreshold failures in a row mark a backend unhealthy (default 3).
	UnhealthyThreshold int
	// HealthyThreshold successes in a row mark it healthy again (default 2).
	HealthyThreshold int
}

// Transition is a change of health state found by a probe.
type Transition struct {
	Backend *Backend
	Healthy bool
	At      time.Time
}

// ActiveHealth probes backends instead of waiting for users to fail.
//
// It finds a dead backend before any user request reaches it and it can
// keep a backend out until it really is ready (HealthyThreshold), which
// passive checks cannot. Its blind spot is the opposite of passive checks:
// /healthz can be green while real requests fail (a broken dependency the
// health endpoint does not touch), so production runs both.
//
// Tick is deterministic: it probes every backend whose time has come on the
// injected clock. Run calls Tick on a real ticker for a live server.
type ActiveHealth struct {
	mu    sync.Mutex
	cfg   ActiveHealthConfig
	now   Clock
	rng   *rand.Rand
	probe Probe
	state map[*Backend]*activeState
	order []*Backend
}

type activeState struct {
	healthy   bool
	failures  int
	successes int
	next      time.Time
	probes    []time.Time // kept only for the first few probes, for tests and the demo
}

// NewActiveHealth creates the checker. Every backend starts healthy (pass
// a fresh backend through slow start to protect it while it warms up). The
// first probe of each backend is placed at a random point inside the first
// interval, which spreads probes even when all proxies start together. A nil
// rng gets a random seed, so that every proxy draws different points.
func NewActiveHealth(cfg ActiveHealthConfig, probe Probe, now Clock, rng *rand.Rand, backends ...*Backend) *ActiveHealth {
	if cfg.Interval <= 0 {
		cfg.Interval = 5 * time.Second
	}
	if cfg.Timeout <= 0 {
		cfg.Timeout = time.Second
	}
	if cfg.UnhealthyThreshold < 1 {
		cfg.UnhealthyThreshold = 3
	}
	if cfg.HealthyThreshold < 1 {
		cfg.HealthyThreshold = 2
	}
	if cfg.Jitter < 0 {
		cfg.Jitter = 0
	}
	if cfg.Jitter > 1 {
		cfg.Jitter = 1
	}
	if now == nil {
		now = time.Now
	}
	a := &ActiveHealth{cfg: cfg, now: now, rng: randomOr(rng), probe: probe, state: map[*Backend]*activeState{}}
	for _, b := range backends {
		a.Add(b)
	}
	return a
}

// Add starts probing b.
func (a *ActiveHealth) Add(b *Backend) {
	a.mu.Lock()
	defer a.mu.Unlock()
	if _, ok := a.state[b]; ok {
		return
	}
	first := a.now()
	if a.cfg.Jitter > 0 {
		first = first.Add(time.Duration(a.rng.Float64() * float64(a.cfg.Interval)))
	}
	a.state[b] = &activeState{healthy: true, next: first}
	a.order = append(a.order, b)
}

// Remove stops probing b.
func (a *ActiveHealth) Remove(b *Backend) {
	a.mu.Lock()
	defer a.mu.Unlock()
	delete(a.state, b)
	for i, x := range a.order {
		if x == b {
			a.order = append(a.order[:i], a.order[i+1:]...)
			break
		}
	}
}

// Healthy reports the last decided state; unknown backends are healthy.
// Its signature matches the alive argument of Strategy.Pick.
func (a *ActiveHealth) Healthy(b *Backend) bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	s, ok := a.state[b]
	return !ok || s.healthy
}

// ProbeTimes returns the times of the first probes of b (up to 16).
func (a *ActiveHealth) ProbeTimes(b *Backend) []time.Time {
	a.mu.Lock()
	defer a.mu.Unlock()
	if s, ok := a.state[b]; ok {
		return append([]time.Time(nil), s.probes...)
	}
	return nil
}

// nextInterval draws the jittered gap to the next probe. Caller holds the lock.
func (a *ActiveHealth) nextInterval() time.Duration {
	if a.cfg.Jitter == 0 {
		return a.cfg.Interval
	}
	f := 1 + a.cfg.Jitter*(2*a.rng.Float64()-1)
	return time.Duration(f * float64(a.cfg.Interval))
}

// Tick probes every backend that is due and returns the state changes.
// The probes run at the same time, so a backend that hangs until the probe
// timeout holds up a Tick by one timeout at most, however many hang; run one
// after another, ten hung backends would delay the check of the eleventh by
// ten timeouts, in the very outage it is there for. The results are applied
// in the order of the backends, which keeps Tick deterministic.
func (a *ActiveHealth) Tick(ctx context.Context) []Transition {
	a.mu.Lock()
	now := a.now()
	var due []*Backend
	for _, b := range a.order {
		if s := a.state[b]; !now.Before(s.next) {
			due = append(due, b)
			if len(s.probes) < 16 {
				s.probes = append(s.probes, now)
			}
			s.next = now.Add(a.nextInterval())
		}
	}
	a.mu.Unlock()

	healthy := make([]bool, len(due))
	var wg sync.WaitGroup
	for i, b := range due {
		wg.Add(1)
		go func(i int, b *Backend) {
			defer wg.Done()
			pctx, cancel := context.WithTimeout(ctx, a.cfg.Timeout)
			defer cancel()
			healthy[i] = a.probe(pctx, b) == nil
		}(i, b)
	}
	wg.Wait()

	var out []Transition
	for i, b := range due {
		if t, changed := a.report(b, healthy[i], now); changed {
			out = append(out, t)
		}
	}
	return out
}

func (a *ActiveHealth) report(b *Backend, ok bool, now time.Time) (Transition, bool) {
	a.mu.Lock()
	defer a.mu.Unlock()
	s, exists := a.state[b]
	if !exists {
		return Transition{}, false
	}
	if ok {
		s.successes++
		s.failures = 0
		if !s.healthy && s.successes >= a.cfg.HealthyThreshold {
			s.healthy = true
			return Transition{b, true, now}, true
		}
		return Transition{}, false
	}
	s.failures++
	s.successes = 0
	if s.healthy && s.failures >= a.cfg.UnhealthyThreshold {
		s.healthy = false
		return Transition{b, false, now}, true
	}
	return Transition{}, false
}

// NextProbe returns when b will next be probed (zero if unknown).
func (a *ActiveHealth) NextProbe(b *Backend) time.Time {
	a.mu.Lock()
	defer a.mu.Unlock()
	if s, ok := a.state[b]; ok {
		return s.next
	}
	return time.Time{}
}

// Run calls Tick every resolution until ctx is done, sending transitions
// to onChange (which may be nil). For live servers only; tests call Tick.
func (a *ActiveHealth) Run(ctx context.Context, resolution time.Duration, onChange func(Transition)) {
	t := time.NewTicker(resolution)
	defer t.Stop()
	for {
		for _, tr := range a.Tick(ctx) {
			if onChange != nil {
				onChange(tr)
			}
		}
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
	}
}

// DistinctProbeMillis is a helper for tests and the README: it returns how
// many distinct millisecond offsets (modulo the interval) the given probe
// times fall on. Synchronised probes collapse onto one offset.
func DistinctProbeMillis(times []time.Time, interval time.Duration) int {
	seen := map[int64]bool{}
	for _, t := range times {
		seen[(t.UnixMilli())%interval.Milliseconds()] = true
	}
	return len(seen)
}

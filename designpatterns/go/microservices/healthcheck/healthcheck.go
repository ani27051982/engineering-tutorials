// Package healthcheck shows the Health Check pattern: liveness vs readiness.
//
//   - Liveness ("is this process broken? restart it") runs only the liveness
//     probe, never the component checks: restarting every instance because
//     the database is down fixes nothing and turns an outage into a restart
//     storm.
//   - Readiness ("send me traffic?") runs every component check:
//     any critical component DOWN -> DOWN (HTTP 503); else any component
//     DOWN -> DEGRADED (HTTP 200, keep serving); else UP (HTTP 200).
//
// Each component's result is cached for the TTL on the injected clock
// (reused while now - checkedAt < ttl). A check that returns an error or
// panics is DOWN with that message; it never breaks the endpoint. Behaviour
// matches fixtures/regression/healthcheck.json.
//
// Author: Animesh Kumar Dubey
package healthcheck

import (
	"errors"
	"fmt"
	"net/http"
	"sort"
	"sync"
	"time"
)

// Sentinel errors.
var (
	// ErrInvalidTTL is returned for a negative TTL.
	ErrInvalidTTL = errors.New("healthcheck: ttl must be >= 0")
	// ErrDuplicateComponent is returned when a name is registered twice.
	ErrDuplicateComponent = errors.New("healthcheck: component already registered")
	// ErrEmptyName is returned for an empty component name.
	ErrEmptyName = errors.New("healthcheck: empty component name")
)

// Status is the health of a component or of the whole service.
type Status int

// The three statuses. A single check answers StatusUp or StatusDown;
// StatusDegraded only describes the aggregate.
const (
	StatusUp Status = iota
	StatusDegraded
	StatusDown
)

// String returns "UP", "DEGRADED" or "DOWN" (the fixture spelling).
func (s Status) String() string {
	switch s {
	case StatusUp:
		return "UP"
	case StatusDegraded:
		return "DEGRADED"
	case StatusDown:
		return "DOWN"
	}
	return fmt.Sprintf("Status(%d)", int(s))
}

// CheckResult is one check's answer.
type CheckResult struct {
	Status  Status
	Details string
}

// Up returns a healthy result.
func Up(details string) CheckResult { return CheckResult{StatusUp, details} }

// Down returns an unhealthy result; details says why.
func Down(details string) CheckResult { return CheckResult{StatusDown, details} }

// Check inspects one component. An error counts as DOWN.
type Check func() (CheckResult, error)

// ComponentHealth is a component's latest result as shown in a report.
type ComponentHealth struct {
	Name     string
	Status   Status
	Critical bool
	Details  string
}

// Report is what a probe endpoint returns.
type Report struct {
	Status     Status
	HTTPStatus int
	// Components by name (empty for liveness).
	Components map[string]ComponentHealth
}

type component struct {
	critical  bool
	check     Check
	last      *CheckResult
	checkedAt time.Time
}

// Checker holds the component checks and answers both probes. It is safe
// for concurrent use.
type Checker struct {
	now      func() time.Time
	ttl      time.Duration
	liveness Check

	mu         sync.Mutex
	components map[string]*component
}

// New returns a checker. livenessProbe may be nil, meaning "always UP" (a
// process that can answer is alive).
func New(now func() time.Time, ttl time.Duration, livenessProbe Check) (*Checker, error) {
	if ttl < 0 {
		return nil, fmt.Errorf("%w: %v", ErrInvalidTTL, ttl)
	}
	if livenessProbe == nil {
		livenessProbe = func() (CheckResult, error) { return Up(""), nil }
	}
	return &Checker{now: now, ttl: ttl, liveness: livenessProbe, components: map[string]*component{}}, nil
}

// Register adds a component.
func (c *Checker) Register(name string, critical bool, check Check) error {
	if name == "" {
		return ErrEmptyName
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if _, ok := c.components[name]; ok {
		return fmt.Errorf("%w: %q", ErrDuplicateComponent, name)
	}
	c.components[name] = &component{critical: critical, check: check}
	return nil
}

// Liveness runs only the liveness probe: never the components, never cached.
func (c *Checker) Liveness() Report {
	if run(c.liveness).Status == StatusUp {
		return Report{StatusUp, http.StatusOK, map[string]ComponentHealth{}}
	}
	return Report{StatusDown, http.StatusServiceUnavailable, map[string]ComponentHealth{}}
}

// Readiness runs (or reuses) every component check, in name order, and
// aggregates the results.
func (c *Checker) Readiness() Report {
	c.mu.Lock()
	defer c.mu.Unlock()
	now := c.now()
	names := make([]string, 0, len(c.components))
	for n := range c.components {
		names = append(names, n)
	}
	sort.Strings(names)
	results := make(map[string]ComponentHealth, len(names))
	criticalDown, anyDown := false, false
	for _, name := range names {
		comp := c.components[name]
		if comp.last == nil || now.Sub(comp.checkedAt) >= c.ttl {
			r := run(comp.check)
			comp.last, comp.checkedAt = &r, now
		}
		results[name] = ComponentHealth{name, comp.last.Status, comp.critical, comp.last.Details}
		if comp.last.Status == StatusDown {
			anyDown = true
			criticalDown = criticalDown || comp.critical
		}
	}
	switch {
	case criticalDown:
		return Report{StatusDown, http.StatusServiceUnavailable, results}
	case anyDown:
		// Still 200: the instance serves its core traffic; dashboards see DEGRADED.
		return Report{StatusDegraded, http.StatusOK, results}
	default:
		return Report{StatusUp, http.StatusOK, results}
	}
}

// run executes one check; an error or a panic is a DOWN result, and anything
// other than UP counts as DOWN.
func run(check Check) (result CheckResult) {
	defer func() {
		if p := recover(); p != nil {
			result = Down(fmt.Sprintf("check panicked: %v", p))
		}
	}()
	r, err := check()
	if err != nil {
		return Down("check failed: " + err.Error())
	}
	if r.Status != StatusUp {
		return Down(r.Details)
	}
	return r
}

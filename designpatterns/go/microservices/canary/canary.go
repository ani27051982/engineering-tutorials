// Package canary shows a canary release: a new version gets a growing share
// of users and is rolled back automatically when its error rate is too high.
//
// Users are split by StableBucket of their id (FNV-1a 32-bit, see
// stablehash.go): a user is on the canary when their bucket is below the
// current percentage. Buckets never change, so a user keeps their version
// from request to request, and a user who saw the canary at 5 % still sees it
// at 25 % (the canary group only grows).
//
// The percentage moves through CanaryStages with Promote. Each stage starts
// with fresh metrics; when the canary's error rate in the stage exceeds
// thresholdPerMille (after at least minRequests canary requests) the release
// rolls back to 0 % by itself. The rate is compared in integers,
// errors*1000 > threshold*requests, so there is no division and no rounding.
// Behaviour matches fixtures/regression/canary.json.
//
// Author: Animesh Kumar Dubey
package canary

import (
	"errors"
	"fmt"
	"net/http"
	"sync"

	"tutorials/designpatterns/microservices/apigateway"
)

// CanaryStages are the percentages a release moves through, in order. It is
// an array, so callers get a copy and cannot change the stages.
var CanaryStages = [...]int{1, 5, 25, 50, 100}

// Version names.
const (
	Stable = "stable"
	Canary = "canary"
)

// CanaryState is where a release is in its lifecycle.
type CanaryState int

// The four states.
const (
	Pending CanaryState = iota
	Running
	Complete
	RolledBack
)

// String returns the fixture spelling: "PENDING", "RUNNING", "COMPLETE", "ROLLED_BACK".
func (s CanaryState) String() string {
	switch s {
	case Pending:
		return "PENDING"
	case Running:
		return "RUNNING"
	case Complete:
		return "COMPLETE"
	case RolledBack:
		return "ROLLED_BACK"
	}
	return fmt.Sprintf("CanaryState(%d)", int(s))
}

// Sentinel errors.
var (
	ErrInvalidConfig     = errors.New("canary: threshold must be in 0..1000 and minRequests >= 1")
	ErrFinished          = errors.New("canary: the release is complete or rolled back")
	ErrAlreadyRolledBack = errors.New("canary: already rolled back")
	ErrUnknownVersion    = errors.New("canary: unknown version")
)

// VersionMetrics counts requests and failed requests (status >= 500 or an error).
type VersionMetrics struct {
	Requests int
	Errors   int
}

// CanaryRelease routes users between stable and canary and watches the
// canary. It is safe for concurrent use.
type CanaryRelease struct {
	handlers    map[string]apigateway.Handler
	threshold   int
	minRequests int

	mu      sync.Mutex
	percent int
	state   CanaryState
	totals  map[string]*VersionMetrics
	stage   VersionMetrics // the canary in the current stage: what the rollback rule judges
}

// New returns a Pending release at 0 %. thresholdPerMille (0..1000, 50 = 5 %)
// is the highest tolerated canary error rate; minRequests (>= 1) canary
// requests are needed in a stage before the rate is judged.
func New(stable, canary apigateway.Handler, thresholdPerMille, minRequests int) (*CanaryRelease, error) {
	if thresholdPerMille < 0 || thresholdPerMille > 1000 || minRequests < 1 {
		return nil, fmt.Errorf("%w: threshold=%d minRequests=%d", ErrInvalidConfig, thresholdPerMille, minRequests)
	}
	return &CanaryRelease{
		handlers:    map[string]apigateway.Handler{Stable: stable, Canary: canary},
		threshold:   thresholdPerMille,
		minRequests: minRequests,
		totals:      map[string]*VersionMetrics{Stable: {}, Canary: {}},
	}, nil
}

// Percent returns the share of users (0..100) routed to the canary.
func (c *CanaryRelease) Percent() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.percent
}

// State returns the lifecycle state.
func (c *CanaryRelease) State() CanaryState {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.state
}

// Promote moves to the next stage, resets the stage metrics and returns the
// new percentage. A complete or rolled-back release cannot be promoted
// (start a new one).
func (c *CanaryRelease) Promote() (int, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.state == Complete || c.state == RolledBack {
		return 0, fmt.Errorf("%w: %s", ErrFinished, c.state)
	}
	for _, stage := range CanaryStages {
		if stage > c.percent {
			c.percent = stage
			break
		}
	}
	c.state = Running
	if c.percent == 100 {
		c.state = Complete
	}
	c.stage = VersionMetrics{}
	return c.percent, nil
}

// Rollback sends everybody back to stable.
func (c *CanaryRelease) Rollback() error {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.rollbackLocked()
}

func (c *CanaryRelease) rollbackLocked() error {
	if c.state == RolledBack {
		return ErrAlreadyRolledBack
	}
	c.percent, c.state = 0, RolledBack
	return nil
}

// Route returns Canary or Stable for userID at the current percentage.
func (c *CanaryRelease) Route(userID string) string {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.routeLocked(userID)
}

func (c *CanaryRelease) routeLocked(userID string) string {
	if StableBucket(userID) < c.percent {
		return Canary
	}
	return Stable
}

// Record counts one outcome of version; a canary failure may roll the
// release back.
func (c *CanaryRelease) Record(version string, ok bool) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	totals, found := c.totals[version]
	if !found {
		return fmt.Errorf("%w: %q", ErrUnknownVersion, version)
	}
	totals.Requests++
	if !ok {
		totals.Errors++
	}
	if version != Canary {
		return nil // stable errors are not the canary's fault
	}
	c.stage.Requests++
	if !ok {
		c.stage.Errors++
	}
	// Only a running release is judged: at 100 % the canary *is* the new stable.
	if c.state == Running && c.stage.Requests >= c.minRequests &&
		c.stage.Errors*1000 > c.threshold*c.stage.Requests {
		return c.rollbackLocked()
	}
	return nil
}

// Serve routes the user, calls that version, records the outcome and
// returns the response. It never returns an error: a handler error is
// recorded as a failure and answered with 502.
func (c *CanaryRelease) Serve(userID string, req apigateway.Request) (apigateway.Response, error) {
	version := c.Route(userID)
	// The handler runs without the lock: a slow version must not block routing.
	resp, err := c.handlers[version].Handle(req)
	if err != nil {
		resp = apigateway.Response{Status: http.StatusBadGateway, Body: version + " error: " + err.Error()}
	}
	if recErr := c.Record(version, resp.Status < 500); recErr != nil {
		return resp, recErr // cannot happen: version comes from Route
	}
	return resp, nil
}

// Metrics returns the cumulative metrics of version.
func (c *CanaryRelease) Metrics(version string) (VersionMetrics, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	totals, ok := c.totals[version]
	if !ok {
		return VersionMetrics{}, fmt.Errorf("%w: %q", ErrUnknownVersion, version)
	}
	return *totals, nil
}

// StageMetrics returns the canary's metrics in the current stage.
func (c *CanaryRelease) StageMetrics() VersionMetrics {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.stage
}

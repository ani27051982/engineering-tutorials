// Package bluegreen shows blue/green deployment: two identical environments,
// one live, and an atomic switch between them.
//
// Blue and green run side by side. One takes all traffic; the other is idle.
// A release goes like this:
//
//  1. Deploy the new version to the idle environment (users see nothing);
//  2. BeginSwitch health-checks it and refuses an empty or unhealthy one;
//  3. CompleteSwitch flips the router in one assignment, so no request ever
//     sees a half-switched state;
//  4. if anything looks wrong, Rollback flips straight back: the old version
//     is still running on the other side, so rollback is instant and needs
//     no health check.
//
// The switch has two phases so that the in-between state is visible and
// guarded: while a switch is in progress, deploying, starting a second switch
// or rolling back is an error. Behaviour matches
// fixtures/regression/bluegreen.json.
//
// Author: Animesh Kumar Dubey
package bluegreen

import (
	"fmt"
	"net/http"
	"sync"

	"tutorials/designpatterns/microservices/apigateway"
)

// Environment names.
const (
	Blue  = "blue"
	Green = "green"
)

// DefaultHealthPath is used when New gets an empty health path.
const DefaultHealthPath = "/health"

// DeploymentError is a deploy, switch or rollback that is not allowed right
// now. Every error of this package is (or wraps) one of the values below, so
// callers can use errors.Is for the reason or errors.As for the type.
type DeploymentError struct{ Reason string }

func (e *DeploymentError) Error() string { return "bluegreen: " + e.Reason }

// Sentinel errors.
var (
	ErrSwitchInProgress   = &DeploymentError{"a switch is in progress"}
	ErrNoSwitch           = &DeploymentError{"no switch in progress"}
	ErrHealthCheckRunning = &DeploymentError{"the health check is still running"}
	ErrNothingDeployed    = &DeploymentError{"the idle environment has nothing deployed"}
	ErrUnhealthy          = &DeploymentError{"the idle environment failed its health check"}
	ErrNoRollbackTarget   = &DeploymentError{"nothing to roll back to"}
	ErrUnknownEnvironment = &DeploymentError{"unknown environment"}
)

var other = map[string]string{Blue: Green, Green: Blue}

type deployment struct {
	version string
	handler apigateway.Handler
}

// BlueGreenDeployment is two environments behind one router. It is safe for
// concurrent use and implements apigateway.Handler.
type BlueGreenDeployment struct {
	healthPath string

	mu             sync.Mutex
	envs           map[string]*deployment // nil = empty
	live           string
	rollbackTarget string // "" = nowhere
	switching      bool
	verified       bool // the reserved switch has passed its health check
}

// New starts with initialVersion live on blue and green empty. A healthy
// version answers GET healthPath with 200 ("" means DefaultHealthPath).
func New(initialVersion string, initialHandler apigateway.Handler, healthPath string) *BlueGreenDeployment {
	if healthPath == "" {
		healthPath = DefaultHealthPath
	}
	return &BlueGreenDeployment{
		healthPath: healthPath,
		envs:       map[string]*deployment{Blue: {initialVersion, initialHandler}, Green: nil},
		live:       Blue,
	}
}

// Live returns the environment taking traffic.
func (d *BlueGreenDeployment) Live() string {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.live
}

// Idle returns the other environment.
func (d *BlueGreenDeployment) Idle() string {
	d.mu.Lock()
	defer d.mu.Unlock()
	return other[d.live]
}

// VersionOf returns the version deployed to env, "" when it is empty.
func (d *BlueGreenDeployment) VersionOf(env string) (string, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	dep, ok := d.envs[env]
	if !ok {
		return "", fmt.Errorf("%w: %q", ErrUnknownEnvironment, env)
	}
	if dep == nil {
		return "", nil
	}
	return dep.version, nil
}

// IsSwitching reports whether a switch is between BeginSwitch and
// CompleteSwitch / AbortSwitch.
func (d *BlueGreenDeployment) IsSwitching() bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.switching
}

// Deploy installs version on the idle environment and returns its name.
func (d *BlueGreenDeployment) Deploy(version string, handler apigateway.Handler) (string, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.switching {
		return "", ErrSwitchInProgress
	}
	target := other[d.live]
	d.envs[target] = &deployment{version, handler}
	// The idle side *was* the rollback target; it now runs something untested.
	d.rollbackTarget = ""
	return target, nil
}

// BeginSwitch health-checks the idle environment and reserves the switch.
// It returns the target's name.
//
// The reservation is taken before the (possibly slow) health check, which
// runs without the lock, so nothing can deploy over the side being checked;
// a failed check releases it again, so on error nothing has changed.
func (d *BlueGreenDeployment) BeginSwitch() (string, error) {
	d.mu.Lock()
	if d.switching {
		d.mu.Unlock()
		return "", ErrSwitchInProgress
	}
	target := other[d.live]
	dep := d.envs[target]
	if dep == nil {
		d.mu.Unlock()
		return "", fmt.Errorf("%w: %s", ErrNothingDeployed, target)
	}
	d.switching = true
	d.mu.Unlock()

	healthy := false
	defer func() { // also when the check panics: the reservation must not stay
		d.mu.Lock()
		defer d.mu.Unlock()
		d.switching, d.verified = healthy, healthy
	}()
	if healthy = d.healthy(dep); !healthy {
		return "", fmt.Errorf("%w: %s (%s)", ErrUnhealthy, target, dep.version)
	}
	return target, nil
}

// healthy reports whether GET healthPath answers 200; an error is unhealthy.
func (d *BlueGreenDeployment) healthy(dep *deployment) bool {
	resp, err := dep.handler.Handle(apigateway.Request{Method: http.MethodGet, Path: d.healthPath})
	return err == nil && resp.Status == http.StatusOK
}

// CompleteSwitch flips traffic to the reserved target and returns the new live name.
func (d *BlueGreenDeployment) CompleteSwitch() (string, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if err := d.requireVerifiedSwitch(); err != nil {
		return "", err
	}
	// One assignment under the lock is the atomic step: every later request
	// sees the new side.
	d.rollbackTarget, d.live = d.live, other[d.live]
	d.switching, d.verified = false, false
	return d.live, nil
}

// AbortSwitch cancels a reserved switch; the live side never changed.
func (d *BlueGreenDeployment) AbortSwitch() error {
	d.mu.Lock()
	defer d.mu.Unlock()
	if err := d.requireVerifiedSwitch(); err != nil {
		return err
	}
	d.switching, d.verified = false, false
	return nil
}

// requireVerifiedSwitch is called with the lock held. The health check runs
// without the lock, so others can call in before it has answered.
func (d *BlueGreenDeployment) requireVerifiedSwitch() error {
	if !d.switching {
		return ErrNoSwitch
	}
	if !d.verified {
		return ErrHealthCheckRunning
	}
	return nil
}

// SwitchOver is BeginSwitch followed by CompleteSwitch.
func (d *BlueGreenDeployment) SwitchOver() (string, error) {
	if _, err := d.BeginSwitch(); err != nil {
		return "", err
	}
	return d.CompleteSwitch()
}

// Rollback sends traffic back to the previous environment at once, without a
// health check (it was serving a moment ago), and returns the new live name.
// A second Rollback rolls forward again.
func (d *BlueGreenDeployment) Rollback() (string, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.switching {
		return "", ErrSwitchInProgress
	}
	if d.rollbackTarget == "" {
		return "", ErrNoRollbackTarget
	}
	d.rollbackTarget, d.live = d.live, d.rollbackTarget
	return d.live, nil
}

// Handle serves req from the live environment (the old side while a switch
// is in progress).
func (d *BlueGreenDeployment) Handle(req apigateway.Request) (apigateway.Response, error) {
	d.mu.Lock()
	// The live side always has a deployment: only the idle side is ever empty.
	h := d.envs[d.live].handler
	d.mu.Unlock()
	return h.Handle(req)
}

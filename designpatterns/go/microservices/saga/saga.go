// Package saga shows an orchestrated Saga: a business transaction that spans
// several services, none of which can join a shared database transaction.
// Each step has an action and a compensation (a semantic undo, such as a
// refund for a charge). The orchestrator runs the actions in order; if one
// fails it runs the compensations of the steps that already succeeded, in
// reverse order, so the system ends up consistent again.
//
// The log uses "do:<step>", "fail:<step>" and "undo:<step>" and the outcome is
// COMPLETED or COMPENSATED, matching fixtures/regression/saga.json. If a
// compensation itself fails, the saga keeps compensating the remaining steps,
// logs "undo-failed:<step>" and ends as COMPENSATION_FAILED: a human (or a
// retry job) must then repair that step.
//
// Author: Animesh Kumar Dubey
package saga

import (
	"errors"
	"fmt"
)

// Status is the outcome of a saga run.
type Status string

// Possible outcomes.
const (
	Completed          Status = "COMPLETED"
	Compensated        Status = "COMPENSATED"
	CompensationFailed Status = "COMPENSATION_FAILED"
)

// ErrNoAction is returned by Add for a step without an action.
var ErrNoAction = errors.New("saga: step has no action")

// Step is one local transaction and its compensation. Compensate may be nil
// for steps with nothing to undo (e.g. a read or a final notification).
type Step struct {
	Name       string
	Action     func() error
	Compensate func() error
}

// Result describes a finished run.
type Result struct {
	Status Status
	Log    []string
	// Err is nil when Completed; otherwise the failing step's error, joined
	// with any compensation errors.
	Err error
}

// Saga is an ordered list of steps. Build it with New and Add, then Run.
// A Saga can be run more than once; each run is independent.
type Saga struct {
	steps []Step
}

// New returns an empty saga.
func New() *Saga { return &Saga{} }

// Add appends a step and returns the saga for chaining. It panics if action
// is nil: that is a programming error found on the first run of any test,
// not a runtime condition worth an error return in every call chain.
func (s *Saga) Add(name string, action, compensate func() error) *Saga {
	if action == nil {
		panic(fmt.Errorf("%w: %q", ErrNoAction, name))
	}
	s.steps = append(s.steps, Step{Name: name, Action: action, Compensate: compensate})
	return s
}

// Run executes the saga. Cost: at most 2 calls per step.
func (s *Saga) Run() Result {
	var log []string
	done := make([]Step, 0, len(s.steps)) // steps whose action succeeded
	for _, step := range s.steps {
		if err := step.Action(); err != nil {
			log = append(log, "fail:"+step.Name)
			// The failed step itself is NOT compensated: its local
			// transaction did not commit, so there is nothing to undo.
			return s.compensate(done, log, fmt.Errorf("step %q: %w", step.Name, err))
		}
		log = append(log, "do:"+step.Name)
		done = append(done, step)
	}
	return Result{Status: Completed, Log: log}
}

// compensate undoes done steps newest first.
func (s *Saga) compensate(done []Step, log []string, cause error) Result {
	errs := []error{cause}
	for i := len(done) - 1; i >= 0; i-- {
		step := done[i]
		if step.Compensate == nil {
			continue
		}
		if err := step.Compensate(); err != nil {
			log = append(log, "undo-failed:"+step.Name)
			errs = append(errs, fmt.Errorf("compensate %q: %w", step.Name, err))
			continue // keep going: one stuck step must not strand the rest
		}
		log = append(log, "undo:"+step.Name)
	}
	status := Compensated
	if len(errs) > 1 {
		status = CompensationFailed
	}
	return Result{Status: status, Log: log, Err: errors.Join(errs...)}
}

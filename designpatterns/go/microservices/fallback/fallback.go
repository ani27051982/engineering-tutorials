// Package fallback shows the Fallback pattern: degrade gracefully instead of
// failing the whole request.
//
//	primary(key) ok -----------------> value                (Primary, cache refreshed)
//	primary fails -> cache has key --> last known good value (Cache)
//	              -> cache miss -----> defaultSupplier()     (Default)
//	              -> nothing left ---> *NoFallbackLeftError (matches ErrNoFallbackLeft)
//
// The cache holds only values the primary really produced: failures never
// write to it, and the default is never cached (it would come back labelled
// Cache, as if it were the last good value). A failing default is one more
// failed step. Behaviour matches fixtures/regression/fallback.json.
//
// Author: Animesh Kumar Dubey
package fallback

import (
	"errors"
	"fmt"
	"strings"
	"sync"
)

// ErrNoFallbackLeft is matched (errors.Is) by every *NoFallbackLeftError.
var ErrNoFallbackLeft = errors.New("fallback: no fallback left")

// Source says which step of the chain produced a value.
type Source int

// The three steps, in chain order.
const (
	Primary Source = iota
	Cache
	Default
)

// String returns "primary", "cache" or "default" (the fixture spelling).
func (s Source) String() string {
	switch s {
	case Primary:
		return "primary"
	case Cache:
		return "cache"
	case Default:
		return "default"
	}
	return fmt.Sprintf("Source(%d)", int(s))
}

// Result is a value and the step that produced it.
type Result[V any] struct {
	Value  V
	Source Source
}

// StepFailure records why one step of the chain failed.
type StepFailure struct {
	Source Source
	Reason string
}

// NoFallbackLeftError lists every step that failed, in chain order.
type NoFallbackLeftError struct {
	Key      string
	Failures []StepFailure
}

// Error describes the key and each step's failure.
func (e *NoFallbackLeftError) Error() string {
	parts := make([]string, len(e.Failures))
	for i, f := range e.Failures {
		parts[i] = f.Source.String() + ": " + f.Reason
	}
	return fmt.Sprintf("fallback: no fallback left for %q (%s)", e.Key, strings.Join(parts, "; "))
}

// Unwrap lets errors.Is(err, ErrNoFallbackLeft) match.
func (e *NoFallbackLeftError) Unwrap() error { return ErrNoFallbackLeft }

// Chain is primary -> last known good (per key) -> static default. It is safe
// for concurrent use.
type Chain[V any] struct {
	primary         func(key string) (V, error)
	defaultSupplier func() (V, error)

	mu    sync.Mutex
	cache map[string]V
}

// New returns a chain. defaultSupplier may be nil (no default).
func New[V any](primary func(key string) (V, error), defaultSupplier func() (V, error)) *Chain[V] {
	return &Chain[V]{primary: primary, defaultSupplier: defaultSupplier, cache: map[string]V{}}
}

// Cached returns the last known good value for key.
func (c *Chain[V]) Cached(key string) (V, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	v, ok := c.cache[key]
	return v, ok
}

// Get returns the best value available for key, or a *NoFallbackLeftError.
func (c *Chain[V]) Get(key string) (Result[V], error) {
	var failures []StepFailure
	v, err := c.primary(key)
	if err == nil {
		c.mu.Lock()
		c.cache[key] = v
		c.mu.Unlock()
		return Result[V]{v, Primary}, nil
	}
	failures = append(failures, StepFailure{Primary, err.Error()})
	if cached, ok := c.Cached(key); ok {
		return Result[V]{cached, Cache}, nil
	}
	failures = append(failures, StepFailure{Cache, "no cached value"})
	if c.defaultSupplier == nil {
		failures = append(failures, StepFailure{Default, "no default configured"})
	} else if d, err := c.defaultSupplier(); err == nil {
		return Result[V]{d, Default}, nil
	} else {
		failures = append(failures, StepFailure{Default, err.Error()})
	}
	var zero V
	return Result[V]{zero, Primary}, &NoFallbackLeftError{Key: key, Failures: failures}
}

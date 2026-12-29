// Fallbacks: what to answer when the dependency cannot (the breaker is
// open, the call failed or timed out). In order: the last good value from a
// cache (bounded staleness), a degraded answer computed locally, a static
// default, or the error.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"context"
	"errors"
	"net/http"
	"sync"
	"time"
)

// Source says where an answer came from.
type Source string

// Answer sources.
const (
	SourcePrimary  Source = "primary"  // the dependency answered
	SourceCache    Source = "cache"    // last good value, no older than MaxStale
	SourceDegraded Source = "degraded" // computed locally, worse but useful (popular items instead of personal ones)
	SourceDefault  Source = "default"  // a fixed safe value ("stock unknown")
	SourceNone     Source = "none"     // no fallback: the error goes to the caller
)

// AllSources lists the sources in a stable order.
var AllSources = []Source{SourcePrimary, SourceCache, SourceDegraded, SourceDefault, SourceNone}

type cacheEntry[T any] struct {
	v    T
	at   time.Time // when the dependency was asked, so the age is never understated
	gone bool      // the dependency said "not found": there is no value
}

// StaleCache keeps the last good answer per key for fallbacks. It is not a
// read cache in front of the dependency: it is read only when the
// dependency cannot answer, and refuses entries older than MaxStale
// (bounded staleness), because a very old price or balance is worse than
// an honest error.
type StaleCache[T any] struct {
	mu         sync.Mutex
	m          map[string]cacheEntry[T]
	order      []string // insertion order, for a simple size cap
	maxStale   time.Duration
	maxEntries int
	clock      Clock
}

// NewStaleCache creates a cache. maxStale 0 means no limit; maxEntries 0
// means 10,000. A nil clock means the wall clock.
func NewStaleCache[T any](maxStale time.Duration, maxEntries int, clock Clock) *StaleCache[T] {
	if maxEntries <= 0 {
		maxEntries = 10000
	}
	return &StaleCache[T]{m: map[string]cacheEntry[T]{}, maxStale: maxStale, maxEntries: maxEntries, clock: clockOrReal(clock)}
}

// Put stores the latest good value for key.
func (c *StaleCache[T]) Put(key string, v T) { c.putAsOf(key, v, c.clock.Now()) }

// putAsOf stores the answer to a question asked at asked. An answer that is
// older than what the cache already knows (another call was asked later but
// answered sooner) is dropped, so it can neither bring back a deleted value
// nor overwrite a newer one.
func (c *StaleCache[T]) putAsOf(key string, v T, asked time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if e, ok := c.m[key]; ok {
		if e.at.After(asked) {
			return
		}
	} else {
		if len(c.m) >= c.maxEntries {
			oldest := c.order[0]
			c.order = c.order[1:]
			delete(c.m, oldest)
		}
		c.order = append(c.order, key)
	}
	c.m[key] = cacheEntry[T]{v: v, at: asked}
}

// removeAsOf forgets the value of key because the dependency, asked at
// asked, said that it does not exist. The entry stays as a mark, so that an
// older answer still on its way is recognised. A key that was never cached
// leaves no mark: requests for things that do not exist must not push good
// values out of the cache.
func (c *StaleCache[T]) removeAsOf(key string, asked time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if e, ok := c.m[key]; ok && !e.at.After(asked) {
		c.m[key] = cacheEntry[T]{at: asked, gone: true}
	}
}

// Get returns the value for key and its age; ok is false when there is
// none or it is older than MaxStale.
func (c *StaleCache[T]) Get(key string) (v T, age time.Duration, ok bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	e, found := c.m[key]
	if !found || e.gone {
		return v, 0, false
	}
	age = c.clock.Now().Sub(e.at)
	if c.maxStale > 0 && age > c.maxStale {
		return v, age, false
	}
	return e.v, age, true
}

// Len returns the number of entries, marks for removed values included.
func (c *StaleCache[T]) Len() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return len(c.m)
}

// Fallback chains the fallbacks for one kind of answer.
type Fallback[T any] struct {
	Cache    *StaleCache[T]               // nil: no cached fallback
	Degraded func(key string) (T, bool)   // nil: no degraded answer
	Default  func(key string) T           // nil: no default
	Eligible func(err error) bool         // which errors may be replaced; nil means DefaultIsFailure or a rejection
	OnAnswer func(key string, src Source) // optional hook for metrics
}

// Answer is what Get returns.
type Answer[T any] struct {
	Value  T
	Source Source
	Age    time.Duration // for SourceCache: how old the value is
	Err    error         // the primary error, if the primary failed
}

// Get calls primary and falls back when it fails with an eligible error.
// An error that is not eligible (a 404 wrapped in NotAFailure, say) is
// returned as is: replacing "this product does not exist" with a cached
// copy of the product would be a lie. A 404 or 410 also removes the cached
// value, or the next failure would bring the product back.
func (f *Fallback[T]) Get(ctx context.Context, key string, primary func(ctx context.Context) (T, error)) (Answer[T], error) {
	var asked time.Time
	if f.Cache != nil {
		asked = f.Cache.clock.Now()
	}
	v, err := primary(ctx)
	if err == nil {
		if f.Cache != nil {
			f.Cache.putAsOf(key, v, asked)
		}
		return f.done(key, Answer[T]{Value: v, Source: SourcePrimary}), nil
	}
	eligible := f.Eligible
	if eligible == nil {
		eligible = func(err error) bool { return IsRejected(err) || DefaultIsFailure(err) }
	}
	if f.Cache != nil && saysGone(err) {
		f.Cache.removeAsOf(key, asked)
	}
	if !eligible(err) {
		return f.done(key, Answer[T]{Source: SourceNone, Err: err}), err
	}
	if f.Cache != nil {
		if cv, age, ok := f.Cache.Get(key); ok {
			return f.done(key, Answer[T]{Value: cv, Source: SourceCache, Age: age, Err: err}), nil
		}
	}
	if f.Degraded != nil {
		if dv, ok := f.Degraded(key); ok {
			return f.done(key, Answer[T]{Value: dv, Source: SourceDegraded, Err: err}), nil
		}
	}
	if f.Default != nil {
		return f.done(key, Answer[T]{Value: f.Default(key), Source: SourceDefault, Err: err}), nil
	}
	return f.done(key, Answer[T]{Source: SourceNone, Err: err}), err
}

// saysGone reports whether err is the dependency's 404 or 410.
func saysGone(err error) bool {
	var se *StatusError
	return errors.As(err, &se) && (se.Code == http.StatusNotFound || se.Code == http.StatusGone)
}

func (f *Fallback[T]) done(key string, a Answer[T]) Answer[T] {
	if f.OnAnswer != nil {
		f.OnAnswer(key, a.Source)
	}
	return a
}

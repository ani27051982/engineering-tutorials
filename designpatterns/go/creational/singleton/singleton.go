// Package singleton shows the Singleton pattern: exactly one AppConfig exists
// per process, it is created lazily on first use, and creation is safe when
// many goroutines ask for it at the same time.
//
// Why sync.Once and not a plain nil check: two goroutines can both see
// `instance == nil` and both build a config (a data race and, worse, two
// "singletons"). sync.Once runs the constructor exactly once and makes every
// other caller wait until it has finished, so nobody observes a half-built
// value.
//
// Why singletons hurt testability: the instance is global mutable state.
// Tests that change it leak into each other, they cannot run in parallel, and
// code that calls Instance() hides its dependency instead of taking it as a
// parameter. Prefer passing *AppConfig to the code that needs it and keep the
// singleton at the edge of the program (main). ResetForTesting exists only so
// this package's own tests can start from a clean slate.
//
// Author: Animesh Kumar Dubey
package singleton

import (
	"sort"
	"sync"
	"sync/atomic"
)

// AppConfig is the process-wide configuration. Its zero value is not useful;
// obtain it through Instance.
//
// All methods are safe for concurrent use: the singleton is shared by every
// goroutine, so it must guard its own state.
type AppConfig struct {
	mu       sync.RWMutex
	settings map[string]string
}

var (
	once     sync.Once
	instance *AppConfig
	// created counts constructor runs so tests can prove laziness and
	// uniqueness. Atomic because Instance may be called from many goroutines.
	created atomic.Int64
)

// defaults are the settings every fresh AppConfig starts with.
var defaults = map[string]string{
	"app.name":  "tutorials",
	"env":       "development",
	"log.level": "info",
}

// Instance returns the one AppConfig, creating it on the first call.
// Every call, from any goroutine, returns the same pointer.
func Instance() *AppConfig {
	once.Do(func() {
		created.Add(1)
		cfg := &AppConfig{settings: make(map[string]string, len(defaults))}
		for k, v := range defaults {
			cfg.settings[k] = v
		}
		instance = cfg
	})
	return instance
}

// Get returns the value stored under key and whether it was present.
func (c *AppConfig) Get(key string) (string, bool) {
	c.mu.RLock()
	defer c.mu.RUnlock()
	v, ok := c.settings[key]
	return v, ok
}

// Set stores value under key, replacing any previous value.
func (c *AppConfig) Set(key, value string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.settings[key] = value
}

// Keys returns every key in ascending order (sorted so output is stable).
func (c *AppConfig) Keys() []string {
	c.mu.RLock()
	defer c.mu.RUnlock()
	keys := make([]string, 0, len(c.settings))
	for k := range c.settings {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	return keys
}

// CreatedCount reports how many times the constructor has run since the
// last reset. In a correct singleton it is 0 before first use and 1 after.
func CreatedCount() int64 {
	return created.Load()
}

// ResetForTesting forgets the current instance so the next Instance call
// builds a fresh one.
//
// TEST-ONLY. It is not safe to call while other goroutines use Instance:
// resetting a sync.Once under their feet is a data race. Its existence is
// itself a reminder of the testability cost of global state.
func ResetForTesting() {
	once = sync.Once{}
	instance = nil
	created.Store(0)
}

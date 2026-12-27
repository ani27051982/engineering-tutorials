// Unit tests for singleton.go in the singleton package.
//
// Author: Animesh Kumar Dubey

package singleton_test

import (
	"fmt"
	"sync"
	"testing"

	"tutorials/designpatterns/creational/singleton"
)

func TestInstanceIsLazy(t *testing.T) {
	singleton.ResetForTesting()
	if got := singleton.CreatedCount(); got != 0 {
		t.Fatalf("created before first use: %d", got)
	}
	singleton.Instance()
	if got := singleton.CreatedCount(); got != 1 {
		t.Fatalf("CreatedCount = %d, want 1", got)
	}
}

func TestInstanceReturnsSamePointer(t *testing.T) {
	singleton.ResetForTesting()
	a, b := singleton.Instance(), singleton.Instance()
	if a != b {
		t.Fatal("two calls returned different instances")
	}
}

func TestConcurrentFirstUseCreatesOnce(t *testing.T) {
	singleton.ResetForTesting()
	const goroutines = 64
	results := make([]*singleton.AppConfig, goroutines)
	var wg sync.WaitGroup
	for i := range goroutines {
		wg.Add(1)
		go func() {
			defer wg.Done()
			results[i] = singleton.Instance()
		}()
	}
	wg.Wait()
	for i, r := range results {
		if r != results[0] {
			t.Fatalf("goroutine %d got a different instance", i)
		}
	}
	if got := singleton.CreatedCount(); got != 1 {
		t.Fatalf("constructor ran %d times, want 1", got)
	}
}

func TestDefaultsAndSet(t *testing.T) {
	singleton.ResetForTesting()
	cfg := singleton.Instance()
	if v, ok := cfg.Get("env"); !ok || v != "development" {
		t.Fatalf("env = %q, %v", v, ok)
	}
	if _, ok := cfg.Get("missing"); ok {
		t.Fatal("missing key reported present")
	}
	cfg.Set("env", "production")
	// A change through one reference is visible through every other one.
	if v, _ := singleton.Instance().Get("env"); v != "production" {
		t.Fatalf("env after Set = %q", v)
	}
	want := []string{"app.name", "env", "log.level"}
	got := cfg.Keys()
	if len(got) != len(want) {
		t.Fatalf("Keys = %v", got)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("Keys = %v, want %v", got, want)
		}
	}
}

func TestSettingsAreSafeForConcurrentUse(t *testing.T) {
	singleton.ResetForTesting()
	cfg := singleton.Instance()
	var wg sync.WaitGroup
	for i := range 50 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			cfg.Set(fmt.Sprintf("key%d", i), "v")
			cfg.Get("env")
			cfg.Keys()
		}()
	}
	wg.Wait()
	if got := len(cfg.Keys()); got != 53 { // 3 defaults + 50
		t.Fatalf("%d keys, want 53", got)
	}
}

func TestResetGivesFreshDefaults(t *testing.T) {
	singleton.ResetForTesting()
	first := singleton.Instance()
	first.Set("env", "staging")
	singleton.ResetForTesting()
	second := singleton.Instance()
	if first == second {
		t.Fatal("reset did not create a new instance")
	}
	if v, _ := second.Get("env"); v != "development" {
		t.Fatalf("state leaked across reset: env = %q", v)
	}
}

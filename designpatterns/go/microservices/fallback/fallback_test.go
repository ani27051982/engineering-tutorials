// Unit tests for fallback.go in the fallback package.
//
// Author: Animesh Kumar Dubey

package fallback_test

import (
	"errors"
	"fmt"
	"reflect"
	"testing"

	"tutorials/designpatterns/microservices/fallback"
)

type engine struct {
	healthy bool
	version int
}

func (e *engine) recommend(user string) (string, error) {
	if !e.healthy {
		return "", errors.New("engine down")
	}
	e.version++
	return fmt.Sprintf("recs-%s-v%d", user, e.version), nil
}

func bestsellers() (string, error) { return "bestsellers", nil }

func get(t *testing.T, c *fallback.Chain[string], key string) fallback.Result[string] {
	t.Helper()
	r, err := c.Get(key)
	if err != nil {
		t.Fatal(err)
	}
	return r
}

func TestPrimarySuccessIsReturnedAndCached(t *testing.T) {
	c := fallback.New((&engine{healthy: true}).recommend, bestsellers)
	if r := get(t, c, "u1"); r != (fallback.Result[string]{Value: "recs-u1-v1", Source: fallback.Primary}) {
		t.Fatalf("got %+v", r)
	}
	if v, ok := c.Cached("u1"); !ok || v != "recs-u1-v1" {
		t.Fatalf("cached %q %v", v, ok)
	}
}

func TestFailureServesLastKnownGoodThenRefreshes(t *testing.T) {
	e := &engine{healthy: true}
	c := fallback.New(e.recommend, bestsellers)
	get(t, c, "u1")
	e.healthy = false
	if r := get(t, c, "u1"); r.Value != "recs-u1-v1" || r.Source != fallback.Cache {
		t.Fatalf("got %+v", r)
	}
	e.healthy = true
	get(t, c, "u1")
	e.healthy = false
	if r := get(t, c, "u1"); r.Value != "recs-u1-v2" {
		t.Fatalf("cache not refreshed: %+v", r)
	}
}

func TestCacheMissUsesTheDefaultWhichIsNotCached(t *testing.T) {
	c := fallback.New((&engine{}).recommend, bestsellers)
	if r := get(t, c, "u9"); r.Value != "bestsellers" || r.Source.String() != "default" {
		t.Fatalf("got %+v", r)
	}
	if _, ok := c.Cached("u9"); ok {
		t.Fatal("default was cached")
	}
}

func TestFailingDefaultMovesOnToAnErrorListingEveryStep(t *testing.T) {
	broken := func() (string, error) { return "", errors.New("defaults file missing") }
	_, err := fallback.New((&engine{}).recommend, broken).Get("u1")
	var nfl *fallback.NoFallbackLeftError
	if !errors.As(err, &nfl) || !errors.Is(err, fallback.ErrNoFallbackLeft) {
		t.Fatalf("got %v", err)
	}
	want := []fallback.StepFailure{
		{Source: fallback.Primary, Reason: "engine down"},
		{Source: fallback.Cache, Reason: "no cached value"},
		{Source: fallback.Default, Reason: "defaults file missing"},
	}
	if !reflect.DeepEqual(nfl.Failures, want) || nfl.Key != "u1" {
		t.Fatalf("got %+v", nfl)
	}
}

func TestWithoutDefaultAMissIsAnError(t *testing.T) {
	_, err := fallback.New((&engine{}).recommend, nil).Get("u1")
	var nfl *fallback.NoFallbackLeftError
	if !errors.As(err, &nfl) || nfl.Failures[2].Reason != "no default configured" {
		t.Fatalf("got %v", err)
	}
}

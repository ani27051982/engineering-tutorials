// Unit tests for stranglerfig.go in the stranglerfig package.
//
// Author: Animesh Kumar Dubey

package stranglerfig_test

import (
	"errors"
	"slices"
	"testing"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/stranglerfig"
)

type system struct {
	name  string
	body  func(path string) string
	calls int
}

func (s *system) Handle(r apigateway.Request) (apigateway.Response, error) {
	s.calls++
	return apigateway.Response{Status: 200, Body: s.body(r.Path)}, nil
}

func build() (*stranglerfig.StranglerRouter, *system, *system) {
	legacy := &system{body: func(p string) string { return "legacy " + p }}
	modern := &system{body: func(p string) string { return "modern " + p }}
	return stranglerfig.New(legacy, modern), legacy, modern
}

func get(path string) apigateway.Request { return apigateway.Request{Method: "GET", Path: path} }

func TestEverythingIsLegacyAtFirst(t *testing.T) {
	r, legacy, modern := build()
	resp, _ := r.Handle(get("/orders/1"))
	if r.Route("/orders/1") != stranglerfig.Legacy || resp.Body != "legacy /orders/1" || legacy.calls != 1 || modern.calls != 0 {
		t.Fatalf("resp = %+v", resp)
	}
	if len(r.Routes()) != 0 {
		t.Fatal(r.Routes())
	}
}

func TestMigrateSendsThePrefixAndSubpathsToModern(t *testing.T) {
	r, _, _ := build()
	if err := r.Migrate("/orders"); err != nil {
		t.Fatal(err)
	}
	for path, want := range map[string]string{"/orders": "modern", "/orders/1/items": "modern", "/ordersx": "legacy"} {
		if got := r.Route(path); got != want {
			t.Errorf("Route(%s) = %s", path, got)
		}
	}
	if resp, _ := r.Handle(apigateway.Request{Method: "POST", Path: "/orders"}); resp.Body != "modern /orders" {
		t.Fatal(resp)
	}
	if !slices.Equal(r.Routes(), []string{"/orders=migrated"}) {
		t.Fatal(r.Routes())
	}
}

func TestRollbackFallsBackToTheNextShorterPrefix(t *testing.T) {
	r, _, _ := build()
	r.Migrate("/orders")
	r.Shadow("/orders/export")
	if r.Route("/orders/export/1") != stranglerfig.Legacy {
		t.Fatal("longest prefix (shadow) should decide")
	}
	r.Rollback("/orders/export")
	if r.Route("/orders/export/1") != stranglerfig.Modern {
		t.Fatal("should fall back to /orders")
	}
	r.Rollback("/orders")
	if r.Route("/orders/export/1") != stranglerfig.Legacy {
		t.Fatal("should be legacy again")
	}
}

func TestInvalidPrefixes(t *testing.T) {
	r, _, _ := build()
	for _, p := range []string{"", "orders", "/orders/", "//"} {
		if err := r.Migrate(p); !errors.Is(err, stranglerfig.ErrInvalidPrefix) {
			t.Errorf("Migrate(%q) = %v", p, err)
		}
		if err := r.Shadow(p); !errors.Is(err, stranglerfig.ErrInvalidPrefix) {
			t.Errorf("Shadow(%q) = %v", p, err)
		}
	}
}

func TestStateErrors(t *testing.T) {
	r, _, _ := build()
	r.Migrate("/a")
	if err := r.Migrate("/a"); !errors.Is(err, stranglerfig.ErrAlreadyRouted) {
		t.Error(err)
	}
	if err := r.Shadow("/a"); !errors.Is(err, stranglerfig.ErrAlreadyRouted) {
		t.Error(err)
	}
	if err := r.Rollback("/b"); !errors.Is(err, stranglerfig.ErrNotRouted) {
		t.Error(err)
	}
	r.Shadow("/b")
	if err := r.Migrate("/b"); err != nil {
		t.Error("shadow -> migrated is the normal path:", err)
	}
	if !slices.Equal(r.Routes(), []string{"/a=migrated", "/b=migrated"}) {
		t.Error(r.Routes())
	}
}

func TestRoutesAreSortedByPrefix(t *testing.T) {
	r, _, _ := build()
	r.Shadow("/a/b")
	r.Migrate("/a")
	// Sorting whole strings would put "/a/b=shadow" first ('/' < '=').
	if !slices.Equal(r.Routes(), []string{"/a=migrated", "/a/b=shadow"}) {
		t.Fatal(r.Routes())
	}
}

func TestShadowAnswersFromLegacyAndLogsDifferences(t *testing.T) {
	r, _, modern := build()
	r.Shadow("/search")
	resp, _ := r.Handle(get("/search/shoes"))
	if resp.Body != "legacy /search/shoes" || modern.calls != 1 {
		t.Fatal(resp, modern.calls)
	}
	want := []string{"GET /search/shoes legacy=200:legacy /search/shoes modern=200:modern /search/shoes"}
	if !slices.Equal(r.Mismatches(), want) {
		t.Fatal(r.Mismatches())
	}
}

func TestIdenticalShadowAnswersAreNotLogged(t *testing.T) {
	same := &system{body: func(p string) string { return p }}
	r := stranglerfig.New(same, same)
	r.Shadow("/search")
	r.Handle(get("/search"))
	if len(r.Mismatches()) != 0 {
		t.Fatal(r.Mismatches())
	}
}

func TestRootPrefixCompletesTheMigration(t *testing.T) {
	r, _, _ := build()
	r.Migrate("/")
	if r.Route("/anything/at/all") != stranglerfig.Modern {
		t.Fatal("root should catch everything")
	}
}

func TestLegacyErrorsPropagate(t *testing.T) {
	down := apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{}, errors.New("monolith down")
	})
	r := stranglerfig.New(down, down)
	if _, err := r.Handle(get("/x")); err == nil {
		t.Fatal("expected the legacy error")
	}
}

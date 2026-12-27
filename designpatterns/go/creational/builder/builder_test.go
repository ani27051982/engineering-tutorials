// Unit tests for builder.go in the builder package.
//
// Author: Animesh Kumar Dubey

package builder_test

import (
	"errors"
	"testing"
	"time"

	"tutorials/designpatterns/creational/builder"
)

func TestDefaults(t *testing.T) {
	req, err := builder.NewRequest().URL("https://api.example.com/users").Build()
	if err != nil {
		t.Fatal(err)
	}
	if req.Method() != "GET" || req.Timeout() != builder.DefaultTimeout || req.Body() != "" {
		t.Fatalf("unexpected defaults: %s %v %q", req.Method(), req.Timeout(), req.Body())
	}
	if req.FullURL() != "https://api.example.com/users" {
		t.Fatalf("FullURL = %s", req.FullURL())
	}
}

func TestFullRequest(t *testing.T) {
	req, err := builder.NewRequest().
		Method("post").
		URL("https://api.example.com/orders").
		Header("content-type", "application/json").
		Query("page", "2").
		Query("tag", "b").
		Query("tag", "a").
		Body(`{"sku":"A1"}`).
		Timeout(5 * time.Second).
		Build()
	if err != nil {
		t.Fatal(err)
	}
	if req.Method() != "POST" {
		t.Fatalf("method = %s", req.Method())
	}
	if req.Header("Content-Type") != "application/json" || req.Header("content-type") != "application/json" {
		t.Fatalf("header lookup failed: %v", req.Headers())
	}
	if want := "https://api.example.com/orders?page=2&tag=b&tag=a"; req.FullURL() != want {
		t.Fatalf("FullURL = %s, want %s", req.FullURL(), want)
	}
	want := "POST https://api.example.com/orders?page=2&tag=b&tag=a\nContent-Type: application/json"
	if req.String() != want {
		t.Fatalf("String =\n%s\nwant\n%s", req, want)
	}
}

func TestQueryJoinsAnExistingQueryAndStaysBeforeTheFragment(t *testing.T) {
	for base, want := range map[string]string{
		"http://x.io/?a=1":   "http://x.io/?a=1&b=2",
		"http://x.io/#top?x": "http://x.io/?b=2#top?x",
	} {
		req, err := builder.NewRequest().URL(base).Query("b", "2").Build()
		if err != nil || req.FullURL() != want {
			t.Errorf("%s: FullURL = %s (%v), want %s", base, req.FullURL(), err, want)
		}
	}
}

func TestValidationErrors(t *testing.T) {
	cases := []struct {
		name string
		b    *builder.RequestBuilder
		want error
	}{
		{"missing url", builder.NewRequest(), builder.ErrMissingURL},
		{"relative url", builder.NewRequest().URL("/users"), builder.ErrInvalidURL},
		{"body on GET", builder.NewRequest().URL("http://x.io").Body("x"), builder.ErrBodyNotAllowed},
		{"body on HEAD", builder.NewRequest().Method("HEAD").URL("http://x.io").Body("x"), builder.ErrBodyNotAllowed},
		{"bad method", builder.NewRequest().URL("http://x.io").Method("BREW"), builder.ErrInvalidMethod},
		{"zero timeout", builder.NewRequest().URL("http://x.io").Timeout(0), builder.ErrInvalidTimeout},
		{"empty header", builder.NewRequest().URL("http://x.io").Header(" ", "v"), builder.ErrEmptyHeaderName},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			if _, err := c.b.Build(); !errors.Is(err, c.want) {
				t.Fatalf("err = %v, want %v", err, c.want)
			}
		})
	}
}

func TestBuildReportsEveryProblem(t *testing.T) {
	_, err := builder.NewRequest().Body("x").Timeout(-1).Build()
	for _, want := range []error{builder.ErrMissingURL, builder.ErrBodyNotAllowed, builder.ErrInvalidTimeout} {
		if !errors.Is(err, want) {
			t.Errorf("missing %v in %v", want, err)
		}
	}
}

func TestBuiltRequestIsIndependentOfBuilder(t *testing.T) {
	b := builder.NewRequest().URL("http://x.io").Header("X-A", "1")
	first, _ := b.Build()
	b.Header("X-A", "2").Query("q", "go")
	second, _ := b.Build()
	if first.Header("X-A") != "1" || first.FullURL() != "http://x.io" {
		t.Fatalf("builder changes leaked into first request: %s", first)
	}
	if second.Header("X-A") != "2" {
		t.Fatalf("second request = %s", second)
	}
	h := first.Headers()
	h["X-A"] = "hacked"
	if first.Header("X-A") != "1" {
		t.Fatal("Headers() exposed internal map")
	}
}

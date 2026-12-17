// Unit tests for fetch.go in the web-crawler package.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func redirectLoop() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/a" {
			http.Redirect(w, r, "/b", http.StatusFound)
			return
		}
		http.Redirect(w, r, "/a", http.StatusFound)
	})
}

func TestHandlerFetcher(t *testing.T) {
	h := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/old" {
			http.Redirect(w, r, "/new", http.StatusMovedPermanently)
			return
		}
		w.Header().Set("Content-Type", "text/html")
		_, _ = w.Write([]byte(r.Header.Get("User-Agent") + " " + r.URL.Path))
	})
	f := &HandlerFetcher{Hosts: map[string]http.Handler{"h.test": h, "loop.test": redirectLoop()}, UserAgent: "Bot/1"}
	r, err := f.Fetch(context.Background(), "http://h.test/old")
	if err != nil || r.URL != "http://h.test/new" || r.Status != 200 || string(r.Body) != "Bot/1 /new" || r.ContentType != "text/html" {
		t.Fatalf("%+v %v", r, err)
	}
	if _, err := f.Fetch(context.Background(), "http://loop.test/a"); !errors.Is(err, ErrTooManyRedirects) {
		t.Fatalf("redirect loop: %v", err)
	}
	if _, err := f.Fetch(context.Background(), "http://nowhere.test/"); err == nil {
		t.Fatal("unknown host")
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, err := f.Fetch(ctx, "http://h.test/"); err == nil {
		t.Fatal("cancelled context")
	}
}

func TestHTTPFetcherLimitsBodyAndFollowsRedirects(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/go":
			http.Redirect(w, r, "/big", http.StatusFound)
		case "/big":
			_, _ = w.Write([]byte(strings.Repeat("x", 5000)))
		default:
			redirectLoop().ServeHTTP(w, r)
		}
	}))
	defer srv.Close()
	f := &HTTPFetcher{UserAgent: "Bot/1", MaxBodyBytes: 100}
	r, err := f.Fetch(context.Background(), srv.URL+"/go")
	if err != nil || len(r.Body) != 100 || r.URL != srv.URL+"/big" {
		t.Fatalf("len=%d url=%s err=%v", len(r.Body), r.URL, err)
	}
	if _, err := f.Fetch(context.Background(), srv.URL+"/a"); !errors.Is(err, ErrTooManyRedirects) {
		t.Fatalf("loop: %v", err)
	}
	if _, err := f.Fetch(context.Background(), "http://bad host/"); err == nil {
		t.Fatal("bad URL")
	}
}

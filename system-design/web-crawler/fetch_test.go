// Unit tests for fetch.go in the web-crawler package.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func badLocation() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Location", "http://[broken/")
		w.WriteHeader(http.StatusFound)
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
	f := &HandlerFetcher{Hosts: map[string]http.Handler{"h.test": h, "bad.test": badLocation()}, UserAgent: "Bot/1"}
	r, err := f.Fetch(context.Background(), "http://h.test/old")
	if err != nil || r.URL != "http://h.test/old" || r.Status != 301 || r.Location != "http://h.test/new" {
		t.Fatalf("a redirect is returned, not followed: %+v %v", r, err)
	}
	r, err = f.Fetch(context.Background(), r.Location)
	if err != nil || r.Status != 200 || r.Location != "" || string(r.Body) != "Bot/1 /new" || r.ContentType != "text/html" {
		t.Fatalf("%+v %v", r, err)
	}
	if _, err := f.Fetch(context.Background(), "http://bad.test/"); err == nil {
		t.Fatal("a Location that is no URL")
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

func TestHTTPFetcherLimitsBodyAndReturnsRedirects(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/go":
			http.Redirect(w, r, "/big", http.StatusFound)
		case "/big":
			_, _ = w.Write([]byte(strings.Repeat("x", 5000)))
		default:
			badLocation().ServeHTTP(w, r)
		}
	}))
	defer srv.Close()
	f := &HTTPFetcher{UserAgent: "Bot/1", MaxBodyBytes: 100}
	r, err := f.Fetch(context.Background(), srv.URL+"/go")
	if err != nil || r.Status != 302 || r.URL != srv.URL+"/go" || r.Location != srv.URL+"/big" {
		t.Fatalf("a redirect is returned, not followed: %+v %v", r, err)
	}
	r, err = f.Fetch(context.Background(), r.Location)
	if err != nil || len(r.Body) != 100 || r.Location != "" {
		t.Fatalf("len=%d %+v err=%v", len(r.Body), r, err)
	}
	if _, err := f.Fetch(context.Background(), srv.URL+"/bad"); err == nil {
		t.Fatal("a Location that is no URL")
	}
	if _, err := f.Fetch(context.Background(), "http://bad host/"); err == nil {
		t.Fatal("bad URL")
	}
}

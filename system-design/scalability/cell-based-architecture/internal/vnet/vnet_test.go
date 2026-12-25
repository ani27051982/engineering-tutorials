// Tests of the network in memory.
//
// Author: Animesh Kumar Dubey

package vnet

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/scalability/cell-based-architecture/internal/vclock"
)

var ctx = context.Background()

func echo(hits *int) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		*hits++
		b, _ := io.ReadAll(r.Body)
		switch string(b) {
		case "crash":
			panic(http.ErrAbortHandler)
		case "bug":
			panic("a real bug")
		}
		w.Header().Set("X-Path", r.URL.Path)
		w.WriteHeader(201)
		w.WriteHeader(500) // the first one counts
		_, _ = w.Write(b)
	}
}

func post(t *testing.T, n *Net, ctx context.Context, url, body string) (*http.Response, error) {
	t.Helper()
	r, err := http.NewRequestWithContext(ctx, "POST", url, strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	return n.RoundTrip(r)
}

func TestCarriesRequestsAndTakesTime(t *testing.T) {
	c, hits := vclock.New(), 0
	n := New(c, time.Millisecond)
	n.PerKB = 10 * time.Millisecond
	url, kill, err := n.Listen("", echo(&hits))
	if err != nil {
		t.Fatal(err)
	}
	resp, err := post(t, n, ctx, url+"/a/b", strings.Repeat("x", 2048))
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(resp.Body)
	if resp.StatusCode != 201 || len(b) != 2048 || resp.Header.Get("X-Path") != "/a/b" || c.Since() != 42*time.Millisecond {
		t.Errorf("%d, %d bytes, %v", resp.StatusCode, len(b), c.Since())
	}
	if _, _, err := n.Listen(url[len("http://"):], nil); err == nil {
		t.Error("one address, two servers")
	}
	kill()
	var op *net.OpError
	if _, err := post(t, n, ctx, url, ""); !errors.As(err, &op) || op.Op != "dial" {
		t.Errorf("%v", err)
	}
	if _, _, err := n.Listen(url[len("http://"):], echo(&hits)); err != nil {
		t.Errorf("open again: %v", err)
	}
	get, _ := http.NewRequest("GET", url, nil)
	if resp, err := n.RoundTrip(get); err != nil || resp.StatusCode != 201 {
		t.Errorf("without a body: %v", err)
	}
}

func TestFaults(t *testing.T) {
	for _, x := range []struct {
		name string
		f    Fault
		hits int // when the caller gives up, and a minute later
		late int
	}{{"request", Fault{LoseRequest: true}, 0, 0}, {"answer", Fault{LoseAnswer: true}, 1, 1}, {"late", Fault{Late: 5 * time.Second}, 0, 1}} {
		c, hits := vclock.New(), 0
		n := New(c, time.Millisecond)
		url, _, _ := n.Listen("", echo(&hits))
		n.Judge = func(*http.Request) Fault { return x.f }
		c.Go(func() {
			short, cancel := c.WithTimeout(ctx, time.Second)
			defer cancel()
			if _, err := post(t, n, short, url, "x"); !errors.Is(err, context.DeadlineExceeded) || c.Since() != time.Second || hits != x.hits {
				t.Errorf("%s: %v at %v, %d hits", x.name, err, c.Since(), hits)
			}
		})
		c.Run()
		if hits != x.late {
			t.Errorf("%s: %d hits in the end", x.name, hits)
		}
	}
	// A caller without a deadline does not wait for ever, and a late request
	// finds the port closed.
	c, hits := vclock.New(), 0
	n := New(c, 0)
	url, kill, _ := n.Listen("", echo(&hits))
	n.Judge = func(*http.Request) Fault { return Fault{Late: time.Hour} }
	if _, err := post(t, n, ctx, url, "x"); !errors.Is(err, context.DeadlineExceeded) || c.Since() != time.Minute {
		t.Errorf("%v at %v", err, c.Since())
	}
	kill()
	c.Run()
	if hits != 0 {
		t.Error("a closed port answered")
	}
}

func TestDeadlineOnTheWay(t *testing.T) {
	c, hits := vclock.New(), 0
	n := New(c, 10*time.Millisecond)
	url, _, _ := n.Listen("", echo(&hits))
	for i, d := range []time.Duration{5 * time.Millisecond, 15 * time.Millisecond} {
		short, cancel := c.WithTimeout(ctx, d)
		if _, err := post(t, n, short, url, "x"); err == nil || hits != i {
			t.Errorf("%v: %v, %d hits", d, err, hits)
		}
		cancel()
	}
}

func TestCrashBreaksTheConnection(t *testing.T) {
	c, hits := vclock.New(), 0
	n := New(c, 0)
	url, _, _ := n.Listen("", echo(&hits))
	if _, err := post(t, n, ctx, url, "crash"); !errors.Is(err, io.ErrUnexpectedEOF) {
		t.Errorf("%v", err)
	}
	defer func() {
		if recover() != "a real bug" {
			t.Error("a bug in a handler was hidden")
		}
	}()
	_, _ = post(t, n, ctx, url, "bug")
}

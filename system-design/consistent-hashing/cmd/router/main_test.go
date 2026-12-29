// Unit tests for the server around the router: its time limits, and a stop
// that waits for the requests in flight.
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"testing"
	"time"
)

// inFlight starts serve with a handler that waits for release, sends one
// request and returns once the handler is running.
func inFlight(t *testing.T, release chan struct{}, grace time.Duration) (stop context.CancelFunc, addr string, answer chan string, served chan error) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	entered := make(chan struct{})
	srv := newServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		close(entered)
		<-release
		_, _ = io.WriteString(w, "done")
	}))
	ctx, stop := context.WithCancel(context.Background())
	t.Cleanup(stop)
	served, answer = make(chan error, 1), make(chan string, 1)
	go func() { served <- serve(ctx, srv, ln, grace) }()
	go func() {
		resp, err := http.Get("http://" + ln.Addr().String())
		if err != nil {
			answer <- err.Error()
			return
		}
		defer resp.Body.Close()
		b, _ := io.ReadAll(resp.Body)
		answer <- string(b)
	}()
	<-entered
	return stop, ln.Addr().String(), answer, served
}

func TestStopFinishesTheRequestInFlight(t *testing.T) {
	release := make(chan struct{})
	stop, addr, answer, served := inFlight(t, release, time.Minute)
	stop()
	for { // the listener is closed once the stop has begun
		c, err := net.Dial("tcp", addr)
		if err != nil {
			break
		}
		c.Close()
	}
	close(release)
	if got := <-answer; got != "done" {
		t.Fatalf("the request in flight got %q", got)
	}
	if err := <-served; err != nil {
		t.Fatal(err)
	}
}

// serve used to return the moment the stop began, and the process ended with
// it. With a request that never finishes it must use up the grace and say so.
func TestStopWaitsForTheGraceBeforeCuttingARequestOff(t *testing.T) {
	release := make(chan struct{})
	defer close(release)
	stop, _, answer, served := inFlight(t, release, 50*time.Millisecond)
	stop()
	if err := <-served; !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("serve returned %v with a request in flight", err)
	}
	if got := <-answer; got == "done" {
		t.Fatal("the request finished?")
	}
}

func TestServerLimitsSlowClients(t *testing.T) {
	s := newServer(nil)
	if s.ReadHeaderTimeout <= 0 || s.ReadTimeout <= 0 || s.WriteTimeout <= s.ReadTimeout || s.MaxHeaderBytes <= 0 {
		t.Fatalf("missing limit: %+v", s)
	}
	if s.IdleTimeout <= 60*time.Second {
		t.Fatalf("idle timeout %v: shorter than a load balancer keeps the connection", s.IdleTimeout)
	}
	if s.ReadTimeout >= shutdownGrace {
		t.Fatalf("a body may take %v but a stop waits only %v", s.ReadTimeout, shutdownGrace)
	}
}

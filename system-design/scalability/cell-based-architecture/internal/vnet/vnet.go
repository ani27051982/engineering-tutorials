// Package vnet is a network in memory for virtual time. It carries the HTTP
// requests of the real code to the real handlers, takes time for it, and can
// lose a request, lose an answer or deliver a request long after the caller
// has given up. The last two are the faults that break most hand-written
// protocols, and the ones that a loopback port never shows.
//
// Author: Animesh Kumar Dubey
package vnet

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"sync"
	"time"
)

// Fault is what happens to one request.
type Fault struct {
	LoseRequest bool          // it never arrives
	LoseAnswer  bool          // it is carried out, and the answer is lost
	Late        time.Duration // it arrives this much later, after the caller has given up
}

// Clock is the part of the virtual clock that the network needs.
type Clock interface {
	Sleep(ctx context.Context, d time.Duration) error
	Go(f func())
}

// Net is the network. It satisfies cells.Network.
type Net struct {
	clock   Clock
	Latency time.Duration // one way
	// PerKB is added for every kilobyte in either direction.
	PerKB time.Duration
	// Judge decides about each request. Nil: all is well.
	Judge func(r *http.Request) Fault

	mu    sync.Mutex
	hosts map[string]http.Handler
	n     int
}

// New creates a network without faults.
func New(clock Clock, latency time.Duration) *Net {
	return &Net{clock: clock, Latency: latency, hosts: map[string]http.Handler{}}
}

// Listen serves h at addr, or at a new address if addr is empty.
func (n *Net) Listen(addr string, h http.Handler) (string, func(), error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if addr == "" {
		n.n++
		addr = fmt.Sprintf("host-%d", n.n)
	}
	if n.hosts[addr] != nil {
		return "", nil, fmt.Errorf("address %s is in use", addr)
	}
	n.hosts[addr] = h
	return "http://" + addr, func() {
		n.mu.Lock()
		defer n.mu.Unlock()
		delete(n.hosts, addr)
	}, nil
}

func (n *Net) host(addr string) http.Handler {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.hosts[addr]
}

// recorder collects an answer.
type recorder struct {
	status int
	header http.Header
	body   bytes.Buffer
}

func (r *recorder) Header() http.Header { return r.header }

func (r *recorder) WriteHeader(status int) {
	if r.status == 0 {
		r.status = status
	}
}

func (r *recorder) Write(b []byte) (int, error) {
	r.WriteHeader(http.StatusOK)
	return r.body.Write(b)
}

// serve runs the handler. A handler that aborts breaks the connection.
func serve(h http.Handler, r *http.Request) (rec *recorder, err error) {
	rec = &recorder{header: http.Header{}}
	defer func() {
		if p := recover(); p != nil {
			if p != http.ErrAbortHandler {
				panic(p)
			}
			err = io.ErrUnexpectedEOF
		}
	}()
	h.ServeHTTP(rec, r)
	return rec, nil
}

// silence is how long a caller without a deadline waits for a lost message.
const silence = time.Minute

func (n *Net) wait(ctx context.Context) error {
	if err := n.clock.Sleep(ctx, silence); err != nil {
		return err
	}
	return context.DeadlineExceeded
}

func (n *Net) cost(bytes int) time.Duration {
	return n.Latency + time.Duration(bytes/1024)*n.PerKB
}

// RoundTrip carries one request.
func (n *Net) RoundTrip(r *http.Request) (*http.Response, error) {
	ctx, body := r.Context(), []byte(nil)
	if r.Body != nil {
		body, _ = io.ReadAll(r.Body) // always a buffer
	}
	arriving := r.Clone(context.WithoutCancel(ctx))
	arriving.Body, arriving.RequestURI = io.NopCloser(bytes.NewReader(body)), r.URL.RequestURI()
	var fault Fault
	if n.Judge != nil {
		fault = n.Judge(r)
	}
	if fault.LoseRequest {
		return nil, n.wait(ctx)
	}
	if fault.Late > 0 {
		n.clock.Go(func() {
			_ = n.clock.Sleep(context.Background(), fault.Late)
			if h := n.host(r.URL.Host); h != nil {
				_, _ = serve(h, arriving) // nobody is listening any more
			}
		})
		return nil, n.wait(ctx)
	}
	if err := n.clock.Sleep(ctx, n.cost(len(body))); err != nil {
		return nil, err
	}
	h := n.host(r.URL.Host)
	if h == nil {
		return nil, &net.OpError{Op: "dial", Net: "virtual", Err: errors.New("connection refused")}
	}
	rec, err := serve(h, arriving)
	if err != nil {
		return nil, err
	}
	if fault.LoseAnswer {
		return nil, n.wait(ctx)
	}
	if err := n.clock.Sleep(ctx, n.cost(rec.body.Len())); err != nil {
		return nil, err
	}
	return &http.Response{StatusCode: rec.status, Header: rec.header, Body: io.NopCloser(&rec.body), ContentLength: int64(rec.body.Len()), Request: r}, nil
}

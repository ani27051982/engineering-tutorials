// The network. The parts of the system talk HTTP through a Network: loopback
// ports in the running service and the integration tests, and an in-memory
// one with virtual time and faults (internal/vnet) in the examples and the
// property test. The code on both ends is the same.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptrace"
	"sync/atomic"
	"time"
)

// Network opens ports and carries requests to them.
type Network interface {
	http.RoundTripper
	// Listen serves h on addr, or on a free address if addr is empty, and
	// returns the base URL and a function that closes the port at once,
	// breaking the calls that are running.
	Listen(addr string, h http.Handler) (url string, kill func(), err error)
}

// NewServer returns an HTTP server that a slow or silent client cannot keep
// busy for ever. A request, its body included, has to arrive within fifteen
// seconds, and a connection without a request is closed after a bit more
// than a minute. Longer than the pause of the callers inside (30 s), so that
// they are the ones to close: the other way round, a request could meet a
// connection that is just being closed. The address and the headers together
// have a limit too, because the address of every request, also of one
// without a login, ends up in the log.
func NewServer(h http.Handler) *http.Server {
	return &http.Server{Handler: h, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 15 * time.Second, IdleTimeout: 75 * time.Second, MaxHeaderBytes: 16 << 10}
}

type loopback struct{ *http.Transport }

// Loopback returns a network of real ports on 127.0.0.1.
func Loopback() Network {
	return loopback{&http.Transport{MaxIdleConnsPerHost: 64, IdleConnTimeout: 30 * time.Second}}
}

func (loopback) Listen(addr string, h http.Handler) (string, func(), error) {
	if addr == "" {
		addr = "127.0.0.1:0"
	}
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return "", nil, err
	}
	srv := NewServer(h)
	go func() { _ = srv.Serve(ln) }() // always ends with ErrServerClosed
	return "http://" + ln.Addr().String(), func() { _ = srv.Close() }, nil
}

// ErrUnreachable means that no server took the connection, so nothing has
// happened there.
var ErrUnreachable = failure(http.StatusServiceUnavailable, "unreachable", "no server takes the connection")

// maxAnswer bounds what is read from another part. The largest answer is the
// map. It travels as base64, which adds a third, so a signed map may have
// about 24 MB.
const maxAnswer = 32 << 20

// errTooLong keeps an answer that was cut off from looking like a damaged one.
var errTooLong = fmt.Errorf("the answer is larger than %d MiB", maxAnswer>>20)

// send sends one request once and reads the whole answer. An error that
// neverSent reports is safe to follow up with another server. After any
// other error the request may have been carried out.
func send(rt http.RoundTripper, req *http.Request) (status int, h http.Header, body []byte, err error) {
	var wrote atomic.Bool
	req = req.WithContext(httptrace.WithClientTrace(req.Context(), &httptrace.ClientTrace{WroteHeaders: func() { wrote.Store(true) }}))
	resp, err := rt.RoundTrip(req)
	if err == nil {
		defer resp.Body.Close()
		status, h = resp.StatusCode, resp.Header
		body, err = io.ReadAll(io.LimitReader(resp.Body, maxAnswer+1))
		if len(body) > maxAnswer {
			body, err = nil, errTooLong
		}
	}
	var op *net.OpError
	if err != nil && !wrote.Load() && errors.As(err, &op) && op.Op == "dial" {
		return 0, nil, nil, fmt.Errorf("%w: %v", ErrUnreachable, err)
	}
	return status, h, body, err
}

func neverSent(err error) bool { return errors.Is(err, ErrUnreachable) }

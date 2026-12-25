// Helpers of the unit tests: a platform on a virtual clock and network, and
// small calls to it.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/scalability/cell-based-architecture/internal/vclock"
	"tutorials/system-design/scalability/cell-based-architecture/internal/vnet"
)

var ctx = context.Background()

// lab is a platform in virtual time. Its network answers at once unless a
// test asks for something else.
type lab struct {
	*Platform
	t     *testing.T
	clock *vclock.Clock
	net   *vnet.Net
	log   *bytes.Buffer
	door  string
	r     *Router
}

func newLab(t *testing.T, cfg Config) *lab {
	t.Helper()
	l := &lab{t: t, clock: vclock.New(), log: &bytes.Buffer{}}
	l.net = vnet.New(l.clock, time.Millisecond)
	cfg.Clock, cfg.Network, cfg.Log = l.clock, l.net, slog.New(slog.NewJSONHandler(l.log, nil))
	if cfg.Cells == 0 {
		cfg.Cells = 2
	}
	var err error
	if l.Platform, err = NewPlatform(cfg); err != nil {
		t.Fatal(err)
	}
	l.r = l.NewRouter("router-1")
	if l.door, _, err = l.net.Listen("", l.Handler(l.r)); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Stop(); l.clock.Run() })
	return l
}

// add places customers of size 1.
func (l *lab) add(customers ...string) {
	l.t.Helper()
	for _, c := range customers {
		if _, err := l.Placer.Add(ctx, c, 1); err != nil {
			l.t.Fatal(err)
		}
	}
	if err := l.r.Refresh(ctx); err != nil {
		l.t.Fatal(err)
	}
}

// raw sends one request and returns the answer.
func (l *lab) raw(method, url, body string, header ...string) (int, http.Header, string) {
	l.t.Helper()
	req, err := http.NewRequest(method, url, strings.NewReader(body))
	if err != nil {
		l.t.Fatal(err)
	}
	for i := 0; i < len(header); i += 2 {
		req.Header.Set(header[i], header[i+1])
	}
	resp, err := l.net.RoundTrip(req)
	if err != nil {
		l.t.Fatal(err)
	}
	text, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, resp.Header, string(text)
}

// call sends a request of customer through the router.
func (l *lab) call(customer, method, path, key, body string) (int, string) {
	l.t.Helper()
	status, _, text := l.raw(method, l.door+path, body, "Authorization", "Bearer "+l.Logins.Issue(customer, time.Hour), "Idempotency-Key", key)
	return status, text
}

// order places an order and expects it to work.
func (l *lab) order(customer, key string) string {
	l.t.Helper()
	status, text := l.call(customer, "POST", "/v1/orders", key, `{"item":"`+key+`","cents":100}`)
	var o OrderView
	if err := json.Unmarshal([]byte(text), &o); err != nil || status > 201 {
		l.t.Fatalf("order %s: %d %s", key, status, text)
	}
	return o.ID
}

// fault lets the network fail the n-th inner call (from 1) whose path ends in op.
func (l *lab) fault(op string, n int, f vnet.Fault) {
	l.net.Judge = func(r *http.Request) vnet.Fault {
		if r.Header.Get(headerTo) != "" && strings.HasSuffix(r.URL.Path, "/"+op) {
			if n--; n == 0 {
				return f
			}
		}
		return vnet.Fault{}
	}
}

// lose fails every inner call whose path ends in one of ops.
func (l *lab) lose(ops ...string) {
	l.net.Judge = func(r *http.Request) vnet.Fault {
		for _, op := range ops {
			if r.Header.Get(headerTo) != "" && strings.HasSuffix(r.URL.Path, "/"+op) {
				return vnet.Fault{LoseRequest: true}
			}
		}
		return vnet.Fault{}
	}
}

func (l *lab) state(cell, customer string) State {
	o, _ := l.Cell(cell).DB.Status(customer)
	return o.State
}

func reason(body string) string {
	var r Refusal
	_ = json.Unmarshal([]byte(body), &r)
	return r.Reason
}

func wantErr(t *testing.T, what string, got, want error) {
	t.Helper()
	if !errors.Is(got, want) || (got == nil) != (want == nil) {
		t.Errorf("%s: %v, want %v", what, got, want)
	}
}

func tok(move, term, step uint64) Token { return Token{move, term, step} }

// after wraps a judge and runs f once, after the first inner call whose path
// ends in op.
func after(judge func(*http.Request) vnet.Fault, op string, f func()) func(*http.Request) vnet.Fault {
	done := false
	return func(r *http.Request) vnet.Fault {
		if strings.HasSuffix(r.URL.Path, "/"+op) {
			if done {
				f()
			}
			done = true
		}
		return judge(r)
	}
}

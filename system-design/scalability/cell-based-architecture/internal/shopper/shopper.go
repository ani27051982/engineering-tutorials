// Package shopper is a client of the public API that behaves as a careful
// client should: every order has an idempotency key, and an order without a
// clear answer is sent again with the same key. The examples, the property
// test and the real HTTP run all use it.
//
// Author: Animesh Kumar Dubey
package shopper

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"

	cells "tutorials/system-design/scalability/cell-based-architecture"
	"tutorials/system-design/scalability/cell-based-architecture/internal/ledger"
)

// Shopper is one customer's client.
type Shopper struct {
	Customer string
	Login    string
	Base     func() string // the router to ask next
	Net      http.RoundTripper
	Clock    cells.Clock
	Ledger   *ledger.Ledger // may be nil
	Timeout  time.Duration  // of one request (5 s)
	Pause    time.Duration  // before sending again (20 ms)

	Sent    int            // requests, the repeated ones included
	Refused map[string]int // answers other than a success, by reason
}

// Answer is one answer of the API.
type Answer struct {
	Status int
	Body   []byte
	Took   time.Duration
}

// Reason returns the reason in a refusal.
func (a Answer) Reason() string {
	var r cells.Refusal
	_ = json.Unmarshal(a.Body, &r) // something else has no reason
	return r.Reason
}

// Do sends one request once. Status 0 means that there was no answer.
func (s *Shopper) Do(ctx context.Context, method, path, key, body string) Answer {
	timeout := s.Timeout
	if timeout == 0 {
		timeout = 5 * time.Second
	}
	ctx, cancel := s.Clock.WithTimeout(ctx, timeout)
	defer cancel()
	s.Sent++
	start := s.Clock.Now()
	req, err := http.NewRequestWithContext(ctx, method, s.Base()+path, strings.NewReader(body))
	if err != nil {
		panic(err) // the lesson's own code passes bad addresses to nobody
	}
	req.Header.Set("Authorization", "Bearer "+s.Login)
	if key != "" {
		req.Header.Set("Idempotency-Key", key)
	}
	var a Answer
	resp, err := s.Net.RoundTrip(req)
	if err == nil {
		defer resp.Body.Close()
		a.Body, err = io.ReadAll(resp.Body)
		a.Status = resp.StatusCode
	}
	if err != nil {
		a.Status = 0
	}
	a.Took = s.Clock.Now().Sub(start)
	if a.Status < 200 || a.Status > 299 {
		if s.Refused == nil {
			s.Refused = map[string]int{}
		}
		s.Refused[a.Reason()]++
	}
	return a
}

// Order places an order under key and sends it again until the answer is
// clear or ctx ends. It returns how long that took and whether it worked.
func (s *Shopper) Order(ctx context.Context, key string, cents int64) (took time.Duration, ok bool) {
	pause, start := s.Pause, s.Clock.Now()
	if pause == 0 {
		pause = 20 * time.Millisecond
	}
	for {
		a := s.Do(ctx, http.MethodPost, "/v1/orders", key, fmt.Sprintf(`{"item":%q,"cents":%d}`, key, cents))
		if a.Status == http.StatusOK || a.Status == http.StatusCreated {
			var o cells.OrderView
			if err := json.Unmarshal(a.Body, &o); err == nil && s.Ledger != nil {
				s.Ledger.Acked(s.Customer, key, o.ID)
			}
			return s.Clock.Now().Sub(start), true
		}
		if s.Clock.Sleep(ctx, pause) != nil {
			return s.Clock.Now().Sub(start), false
		}
	}
}

// Total asks for the sums. The status is 200 if they are valid.
func (s *Shopper) Total(ctx context.Context) (cells.OrderTotal, int) {
	a := s.Do(ctx, http.MethodGet, "/v1/total", "", "")
	var t cells.OrderTotal
	if json.Unmarshal(a.Body, &t) != nil {
		a.Status = 0
	}
	return t, a.Status
}

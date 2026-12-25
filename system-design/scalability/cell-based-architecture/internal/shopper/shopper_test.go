// Tests of the careful client.
//
// Author: Animesh Kumar Dubey

package shopper

import (
	"context"
	"errors"
	"io"
	"net/http"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/scalability/cell-based-architecture/internal/ledger"
	"tutorials/system-design/scalability/cell-based-architecture/internal/vclock"
)

// script answers one request after the other. "" breaks the connection.
type script struct {
	answers []string // status and body
	keys    []string
}

func (s *script) RoundTrip(r *http.Request) (*http.Response, error) {
	s.keys = append(s.keys, r.Header.Get("Idempotency-Key"))
	a := s.answers[0]
	s.answers = s.answers[1:]
	if a == "" {
		return nil, errors.New("broken")
	}
	status := map[byte]int{'1': 201, '2': 200, '5': 503}[a[0]]
	return &http.Response{StatusCode: status, Body: io.NopCloser(strings.NewReader(a[1:]))}, nil
}

func TestOrderIsSentUntilTheAnswerIsClear(t *testing.T) {
	net := &script{answers: []string{"", `5{"reason":"paused"}`, `5oops`, `1{"id":"acme-1"}`}}
	l := ledger.New()
	s := Shopper{Customer: "acme", Base: func() string { return "http://x" }, Net: net, Clock: vclock.New(), Ledger: l}
	took, ok := s.Order(context.Background(), "k", 5)
	if !ok || took != 60*time.Millisecond || s.Sent != 4 || strings.Join(net.keys, " ") != "k k k k" || s.Refused["paused"] != 1 || s.Refused[""] != 2 {
		t.Errorf("%v %v %+v", took, ok, s)
	}
	s.Pause, s.Timeout = time.Second, time.Second
	net.answers = []string{""}
	short, cancel := s.Clock.WithTimeout(context.Background(), 100*time.Millisecond)
	defer cancel()
	if took, ok = s.Order(short, "k2", 5); ok || took != 100*time.Millisecond {
		t.Errorf("gave up too late or too early: %v %v", took, ok)
	}
}

func TestTotal(t *testing.T) {
	net := &script{answers: []string{`2{"orders":3,"cents":5}`, `5[]`, ""}}
	s := Shopper{Base: func() string { return "http://x" }, Net: net, Clock: vclock.New()}
	if got, status := s.Total(context.Background()); status != 200 || got.Orders != 3 {
		t.Errorf("%+v %d", got, status)
	}
	for i := 0; i < 2; i++ {
		if _, status := s.Total(context.Background()); status != 0 {
			t.Errorf("%d", status)
		}
	}
	defer func() {
		if recover() == nil {
			t.Error("an address that cannot be is a bug in the caller")
		}
	}()
	s.Base = func() string { return "http://a b" }
	s.Do(context.Background(), "GET", "/", "", "")
}

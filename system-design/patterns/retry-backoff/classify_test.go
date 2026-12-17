// Unit tests for classify.go: which failures are retried, Retry-After and
// push-back parsing, and idempotency rules.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"os"
	"syscall"
	"testing"
	"time"
)

var t0 = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

func header(kv ...string) http.Header {
	h := http.Header{}
	for i := 0; i+1 < len(kv); i += 2 {
		h.Set(kv[i], kv[i+1])
	}
	return h
}

func TestIdempotent(t *testing.T) {
	for _, m := range []string{"GET", "HEAD", "OPTIONS", "TRACE", "PUT", "DELETE"} {
		if !Idempotent(m, "") {
			t.Fatalf("%s should be idempotent", m)
		}
	}
	if Idempotent("POST", "") || Idempotent("PATCH", "") {
		t.Fatal("POST and PATCH are not idempotent without a key")
	}
	if !Idempotent("POST", "k") {
		t.Fatal("a POST with an Idempotency-Key may be retried")
	}
}

func TestClassifyStatuses(t *testing.T) {
	cases := []struct {
		idem   bool
		status int
		retry  bool
		reason string
	}{
		{true, 200, false, "ok"},
		{true, 503, true, "status_503"},
		{false, 503, false, "not_idempotent"},
		{true, 502, true, "status_502"},
		{true, 504, true, "status_504"},
		{true, 408, true, "status_408"},
		{false, 429, true, "status_429"},
		{true, 500, false, "status_500"},
		{true, 501, false, "status_501"},
		{true, 400, false, "status_400"},
		{true, 401, false, "status_401"},
		{true, 404, false, "status_404"},
		{true, 409, false, "status_409"},
	}
	for _, c := range cases {
		v := Classify(c.idem, Attempt{Status: c.status}, t0)
		if v.Retry != c.retry || v.Reason != c.reason {
			t.Fatalf("%d idem=%v: got %+v", c.status, c.idem, v)
		}
	}
}

func TestClassifyErrors(t *testing.T) {
	reset := &net.OpError{Op: "read", Net: "tcp", Err: os.NewSyscallError("read", syscall.ECONNRESET)}
	refused := &net.OpError{Op: "dial", Net: "tcp", Err: os.NewSyscallError("connect", syscall.ECONNREFUSED)}
	cases := []struct {
		err    error
		idem   bool
		retry  bool
		reason string
	}{
		{reset, true, true, "connection_reset"},
		{reset, false, false, "not_idempotent"},
		{fmt.Errorf("wrapped: %w", refused), false, true, "connection_refused"},
		{fmt.Errorf("%w: x", ErrPerTryTimeout), true, true, "per_try_timeout"},
		{fmt.Errorf("%w: x", ErrPerTryTimeout), false, false, "not_idempotent"},
		{context.Canceled, true, false, "canceled"},
		{context.DeadlineExceeded, true, false, "deadline"},
		{errors.New("tls: bad certificate"), true, false, "error"},
	}
	for _, c := range cases {
		v := Classify(c.idem, Attempt{Err: c.err}, t0)
		if v.Retry != c.retry || v.Reason != c.reason {
			t.Fatalf("%v idem=%v: got %+v", c.err, c.idem, v)
		}
	}
}

func TestRealConnectionRefusedIsRetryableEvenForPost(t *testing.T) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := l.Addr().String()
	l.Close() // nothing listens there any more
	_, err = http.Post("http://"+addr+"/orders", "application/json", nil)
	if err == nil {
		t.Skip("something answered on a closed port")
	}
	if v := Classify(false, Attempt{Err: err}, t0); !v.Retry || v.Reason != "connection_refused" {
		t.Fatalf("got %+v for %v", v, err)
	}
}

func TestRetryAfterParsing(t *testing.T) {
	cases := []struct {
		value string
		want  time.Duration
		ok    bool
	}{
		{"3", 3 * time.Second, true},
		{"0", 0, true},
		{"-1", 0, false},
		{"soon", 0, false},
		{t0.Add(90 * time.Second).Format(http.TimeFormat), 90 * time.Second, true},
		{t0.Add(-time.Hour).Format(http.TimeFormat), 0, true}, // in the past: no wait
	}
	for _, c := range cases {
		got, ok := RetryAfter(header("Retry-After", c.value), t0)
		if got != c.want || ok != c.ok {
			t.Fatalf("%q: got %v %v", c.value, got, ok)
		}
	}
	if _, ok := RetryAfter(nil, t0); ok {
		t.Fatal("nil header")
	}
}

func TestPushbackHeader(t *testing.T) {
	v := Classify(true, Attempt{Status: 503, Header: header(PushbackHeader, "-1")}, t0)
	if v.Retry || !v.Pushback {
		t.Fatalf("-1 must stop retries: %+v", v)
	}
	v = Classify(true, Attempt{Status: 503, Header: header(PushbackHeader, "nonsense")}, t0)
	if v.Retry || !v.Pushback {
		t.Fatalf("malformed push-back must stop retries (gRPC rule): %+v", v)
	}
	v = Classify(true, Attempt{Status: 503, Header: header(PushbackHeader, "1500")}, t0)
	if !v.Retry || v.RetryAfter != 1500*time.Millisecond {
		t.Fatalf("push-back of 1500 ms: %+v", v)
	}
	// The longer of push-back and Retry-After wins.
	v = Classify(true, Attempt{Status: 503, Header: header(PushbackHeader, "1500", "Retry-After", "2")}, t0)
	if v.RetryAfter != 2*time.Second {
		t.Fatalf("got %v", v.RetryAfter)
	}
}

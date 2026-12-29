//go:build regression

// Package regression holds the golden-file tests and the named bug
// regressions for the retry lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"math"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"reflect"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	retry "tutorials/system-design/patterns/retry-backoff"
	"tutorials/system-design/patterns/retry-backoff/internal/scenarios"
	"tutorials/system-design/patterns/retry-backoff/internal/sim"
)

var t0 = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// TestGoldenFiles re-runs every scenario and compares with the committed
// JSON. A failure means behaviour changed; if that was intended, run
// `make golden` and review the diff.
func TestGoldenFiles(t *testing.T) {
	for name, value := range scenarios.All() {
		t.Run(name, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("missing golden file (run `make golden`): %v", err)
			}
			var want, got any
			if err := json.Unmarshal(raw, &want); err != nil {
				t.Fatal(err)
			}
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

// Bug: Base << (n-1) overflowed int64 after about 37 retries of 100 ms and
// produced a negative delay, which a timer treats as zero: a client stuck
// in a long outage suddenly retried in a tight loop.
func TestRegression_ExponentialBackoffOverflowedToANegativeDelay(t *testing.T) {
	for n := 1; n <= 300; n++ {
		if d := (retry.Exponential{Base: 100 * time.Millisecond}).Delay(n, 0, nil); d <= 0 {
			t.Fatalf("retry %d: delay %v", n, d)
		}
		if d := (retry.FullJitter{Base: 100 * time.Millisecond, Cap: time.Minute}).Delay(n, 0, retry.NewRand(1)); d < 0 || d > time.Minute {
			t.Fatalf("retry %d: full jitter %v", n, d)
		}
	}
}

// Bug: the client replaced its backoff with Retry-After even when the
// server's value was shorter, so "Retry-After: 0" from an overloaded proxy
// turned exponential backoff into immediate retries.
func TestRegression_ShortRetryAfterShortenedTheBackoff(t *testing.T) {
	p := &retry.Policy{MaxAttempts: 5, Backoff: retry.Fixed{D: 800 * time.Millisecond}}
	v := retry.Classify(true, retry.Attempt{Status: 503, Header: http.Header{"Retry-After": {"0"}}}, t0)
	if d := p.Next(1, v, 0, t0, time.Time{}); d.Delay != 800*time.Millisecond {
		t.Fatalf("delay %v", d.Delay)
	}
}

// Bug: an HTTP-date Retry-After in the past (clock skew) gave a negative
// wait.
func TestRegression_RetryAfterDateInThePastGaveANegativeDelay(t *testing.T) {
	h := http.Header{"Retry-After": {t0.Add(-time.Hour).Format(http.TimeFormat)}}
	if d, ok := retry.RetryAfter(h, t0); !ok || d != 0 {
		t.Fatalf("got %v %v", d, ok)
	}
}

// Bug: every error was treated as retryable, so a POST whose connection
// was reset after the server had read it was sent again and the customer
// was charged twice.
func TestRegression_PostRetriedAfterConnectionResetCreatedADuplicateOrder(t *testing.T) {
	reset := &net.OpError{Op: "read", Net: "tcp", Err: os.NewSyscallError("read", syscall.ECONNRESET)}
	if v := retry.Classify(retry.Idempotent("POST", ""), retry.Attempt{Err: reset}, t0); v.Retry {
		t.Fatalf("a reset POST must not be retried: %+v", v)
	}
	srv := retry.NewServer(retry.ServerConfig{})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()
	srv.Inject(retry.Fault{Mode: "after-commit", Count: 1})
	c := &retry.Client{HTTP: &http.Client{Transport: &http.Transport{DisableKeepAlives: true}}, Policy: &retry.Policy{MaxAttempts: 3, Sleep: retry.NoSleep}}
	c.Do(context.Background(), nil, "POST", ts.URL+"/orders", []byte("{}"), http.Header{})
	if srv.Orders() != 1 {
		t.Fatalf("%d orders", srv.Orders())
	}
}

// Bug: the client slept and then checked the deadline, so the last retry
// started after the caller had already given up: pure wasted load.
func TestRegression_RetrySleptPastTheDeadline(t *testing.T) {
	p := &retry.Policy{MaxAttempts: 10, Backoff: retry.Fixed{D: time.Second}}
	if d := p.Next(1, retry.Verdict{Retry: true, Reason: "status_503"}, 0, t0, t0.Add(500*time.Millisecond)); d.Retry {
		t.Fatalf("retry scheduled after the deadline: %+v", d)
	}
}

// Bug: the per-try timeout was applied as is, so the last attempt could
// run past the caller's deadline.
func TestRegression_PerTryTimeoutLongerThanWhatWasLeftOfTheDeadline(t *testing.T) {
	p := &retry.Policy{PerTryTimeout: time.Second}
	if got := p.TryTimeout(t0, t0.Add(200*time.Millisecond)); got != 200*time.Millisecond {
		t.Fatal(got)
	}
}

// Bug: the budget kept a float balance; ten deposits of 0.1 summed to
// 0.9999999 and the tenth request's retry was denied.
func TestRegression_BudgetFloatDriftDeniedTheRetryEarned(t *testing.T) {
	b := retry.NewBudget(0.1, 10, 0)
	for i := 0; i < 10; i++ {
		b.Deposit()
	}
	if !b.TryWithdraw(t0) {
		t.Fatal("ten requests at 10% earn exactly one retry")
	}
}

// Bug: decorrelated jitter drew from [base, 3 * prev] without applying the
// cap, so delays grew without bound.
func TestRegression_DecorrelatedJitterGrewPastTheCap(t *testing.T) {
	b := retry.DecorrelatedJitter{Base: 100 * time.Millisecond, Cap: time.Second}
	rng := retry.NewRand(2)
	prev := time.Duration(0)
	for n := 1; n < 200; n++ {
		prev = b.Delay(n, prev, rng)
		if prev > time.Second {
			t.Fatalf("retry %d: %v", n, prev)
		}
	}
}

// Bug: each attempt got a fresh request id, so the logs of one call were
// scattered over several ids; and the body reader was consumed by the
// first attempt, so the retry sent an empty body.
func TestRegression_RetryChangedTheRequestIDAndLostTheBody(t *testing.T) {
	var mu sync.Mutex
	var ids, bodies []string
	n := 0
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		b, _ := io.ReadAll(r.Body)
		mu.Lock()
		ids, bodies = append(ids, r.Header.Get(retry.RequestIDHeader)), append(bodies, string(b))
		n++
		first := n == 1
		mu.Unlock()
		if first {
			w.WriteHeader(503)
		}
	}))
	defer ts.Close()
	c := &retry.Client{Policy: &retry.Policy{MaxAttempts: 2, Sleep: retry.NoSleep}}
	c.Do(context.Background(), nil, "PUT", ts.URL, []byte("v=1"), http.Header{})
	if len(ids) != 2 || ids[0] != ids[1] || bodies[1] != "v=1" {
		t.Fatalf("ids %v bodies %q", ids, bodies)
	}
}

// Bug: every layer retried on its own, so one user request reached a
// failing database 27 times; push-back from the layer that gave up fixes it.
func TestRegression_EveryLayerRetriedTurningOneRequestInto27(t *testing.T) {
	calls := 0
	down := func() retry.Attempt { calls++; return retry.Attempt{Status: 503} }
	layers := make([]retry.Layer, 3)
	for i := range layers {
		layers[i] = retry.Layer{Policy: &retry.Policy{MaxAttempts: 3, Sleep: retry.NoSleep}, Pushback: true}
	}
	retry.CallChain(context.Background(), layers, down)
	if calls != 3 {
		t.Fatalf("%d calls reached the bottom", calls)
	}
}

// Bug: plain exponential backoff without jitter; 1,000 clients that failed
// together retried together, every wave overloaded the server again, and
// 820 of them gave up although the server could serve them all in 0.5 s.
func TestRegression_RetriesWithoutJitterStayedSynchronised(t *testing.T) {
	rs := sim.RunHerds(sim.HerdConfigs())
	if rs[0].GaveUp == 0 {
		t.Fatal("the no-jitter herd should show the bug")
	}
	if rs[2].Name != "full jitter" || rs[2].Succeeded != 1000 {
		t.Fatalf("full jitter: %+v", rs[2])
	}
}

// Bug: the hedge's loser was not cancelled and kept a server busy for its
// full latency, doubling the load of every hedged request.
func TestRegression_HedgeLoserWasNotCancelled(t *testing.T) {
	cancelled := make(chan bool, 1)
	h := &retry.Hedger{MinDelay: 5 * time.Millisecond}
	retry.Do(context.Background(), h, nil, func(ctx context.Context, which int) (int, error) {
		if which == 1 {
			select {
			case <-ctx.Done():
				cancelled <- true
			case <-time.After(3 * time.Second):
				cancelled <- false
			}
			return 0, ctx.Err()
		}
		return 2, nil
	})
	if !<-cancelled {
		t.Fatal("loser kept running")
	}
}

// Bug: one shared budget for every shard: a dead shard spent the tokens
// and the healthy shards' transient failures were no longer retried.
func TestRegression_DeadShardStarvedTheSharedRetryBudget(t *testing.T) {
	rows := scenarios.PartitionedBudgets()["rows"].([]scenarios.PartitionRow)
	if rows[0].HealthySuccessPct >= rows[1].HealthySuccessPct || rows[1].HealthySuccessPct < 99.9 {
		t.Fatalf("shared %.2f%%, per shard %.2f%%", rows[0].HealthySuccessPct, rows[1].HealthySuccessPct)
	}
}

// serve starts the demo server and returns it with its host:port.
func serve(t *testing.T, cfg retry.ServerConfig) (*retry.Server, string) {
	t.Helper()
	srv := retry.NewServer(cfg)
	ts := httptest.NewServer(srv.Handler())
	t.Cleanup(ts.Close)
	return srv, strings.TrimPrefix(ts.URL, "http://")
}

// raw sends bytes on a new connection; with cut it then closes the sending
// half, as a client that dies in the middle of an upload does. It returns
// the status of the answer.
func raw(t *testing.T, addr, data string, cut bool) int {
	t.Helper()
	conn, err := net.Dial("tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(30 * time.Second))
	io.WriteString(conn, data)
	if cut {
		conn.(*net.TCPConn).CloseWrite()
	}
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil {
		t.Fatalf("no answer: %v", err)
	}
	defer resp.Body.Close()
	return resp.StatusCode
}

func post(t *testing.T, addr, path, key, body string) (int, string) {
	t.Helper()
	req, _ := http.NewRequest(http.MethodPost, "http://"+addr+path, strings.NewReader(body))
	if key != "" {
		req.Header.Set(retry.IdempotencyKeyHeader, key)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, string(b)
}

func get(t *testing.T, addr, path string) (int, string) {
	t.Helper()
	resp, err := http.Get("http://" + addr + path)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, string(b)
}

// Bug: the server ignored the error of reading the body, so an upload that
// broke off half way created an order from the half, and the client's retry
// with the same key was refused with 422 for ever.
func TestRegression_CutUploadCreatedAnOrderAndPoisonedTheKey(t *testing.T) {
	srv, addr := serve(t, retry.ServerConfig{})
	body := `{"item":"book","quantity":10}`
	head := fmt.Sprintf("POST /orders HTTP/1.1\r\nHost: x\r\nIdempotency-Key: k1\r\nContent-Length: %d\r\n\r\n", len(body))
	if code := raw(t, addr, head+body[:12], true); code != 400 || srv.Orders() != 0 {
		t.Fatalf("cut upload: status %d, %d orders", code, srv.Orders())
	}
	if code, b := post(t, addr, "/orders", "k1", body); code != 201 || srv.Orders() != 1 {
		t.Fatalf("retry with the whole body: status %d %s, %d orders", code, b, srv.Orders())
	}
}

// Bug: a body over 1 MiB was cut to 1 MiB without a word, so two different
// large orders with one key looked the same and the second was "replayed".
func TestRegression_TooLargeBodyWasCutSilently(t *testing.T) {
	srv, addr := serve(t, retry.ServerConfig{})
	mib := strings.Repeat("a", 1<<20)
	if code, b := post(t, addr, "/orders", "ok", mib); code != 201 {
		t.Fatalf("exactly 1 MiB: status %d %s", code, b)
	}
	if code, b := post(t, addr, "/orders", "big", mib+"x"); code != 413 || srv.Orders() != 1 {
		t.Fatalf("1 MiB + 1 byte: status %d %s, %d orders", code, b, srv.Orders())
	}
}

// Bug: a client that sent one byte of its body and then nothing kept a place
// in the server for ever; as many of them as the capacity shut out everybody.
func TestRegression_UnfinishedUploadHeldACapacitySlotForEver(t *testing.T) {
	srv, addr := serve(t, retry.ServerConfig{Capacity: 1, BodyTimeout: 200 * time.Millisecond})
	if code := raw(t, addr, "POST /orders HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\nx", false); code != 408 {
		t.Fatalf("unfinished body: status %d", code)
	}
	if code, b := get(t, addr, "/work"); code != 200 || srv.Orders() != 0 {
		t.Fatalf("after it: status %d %s, %d orders", code, b, srv.Orders())
	}
}

// Bug: jitter without a Rand came from a fixed seed, so every process drew
// the same delays and clients that failed together retried together.
func TestRegression_DefaultJitterWasTheSameInEveryProcess(t *testing.T) {
	if os.Getenv("PRINT_DEFAULT_JITTER") == "1" {
		fmt.Println("delay", retry.FullJitter{Base: time.Hour}.Delay(1, 0, retry.DefaultRand).Nanoseconds())
		return
	}
	process := func() string {
		cmd := exec.Command(os.Args[0], "-test.run", "^"+t.Name()+"$")
		cmd.Env = append(os.Environ(), "PRINT_DEFAULT_JITTER=1")
		out, err := cmd.Output()
		if err != nil || !strings.HasPrefix(string(out), "delay ") {
			t.Fatalf("%v: %s", err, out)
		}
		return strings.SplitN(string(out), "\n", 2)[0]
	}
	if a, b := process(), process(); a == b {
		t.Fatalf("two processes drew the same first %s", a)
	}
}

// Bug: a very long push-back overflowed into a negative wait and was
// ignored, and a Retry-After that does not fit in an int64 was ignored too:
// the client retried at once although the server had asked for silence.
func TestRegression_HugePushbackOrRetryAfterWasIgnored(t *testing.T) {
	p := &retry.Policy{MaxAttempts: 5, Backoff: retry.Fixed{D: 10 * time.Millisecond}}
	for name, values := range map[string][]string{
		retry.PushbackHeader: {"9223372036854", "9223372036855", "9223372036854775807"},
		"Retry-After":        {"9223372036854775807", "9223372036854775808", "99999999999999999999999"},
	} {
		for _, value := range values {
			h := http.Header{}
			h.Set(name, value)
			v := retry.Classify(true, retry.Attempt{Status: 503, Header: h}, t0)
			if d := p.Next(1, v, 0, t0, time.Time{}); d.Retry || d.Reason != retry.StopRetryAfter {
				t.Errorf("%s: %s -> %+v", name, value, d)
			}
		}
	}
}

// Bug: when the work panicked, its key stayed "in flight" and every retry
// with that key waited for ever.
func TestRegression_PanicInTheWorkBlockedItsKeyForEver(t *testing.T) {
	s := retry.NewIdempotencyStore()
	func() {
		defer func() {
			if recover() == nil {
				t.Error("the panic must reach the caller")
			}
		}()
		s.Do("k", nil, func() retry.StoredResponse { panic("database driver") })
	}()
	done := make(chan retry.StoredResponse, 1)
	go func() {
		r, _, _ := s.Do("k", nil, func() retry.StoredResponse { return retry.StoredResponse{Status: 201} })
		done <- r
	}()
	select {
	case r := <-done:
		if r.Status != 201 {
			t.Fatalf("%+v", r)
		}
	case <-time.After(20 * time.Second):
		t.Fatal("the retry is still waiting")
	}
}

// Bug: a layer turned every failure of the service below into a 503, so the
// layers above retried a 400 and it reached the bottom 9 times.
func TestRegression_LayerTurnedA400IntoARetryable503(t *testing.T) {
	var calls atomic.Int32
	bottom := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		calls.Add(1)
		w.WriteHeader(400)
	}))
	defer bottom.Close()
	policy := func() *retry.Policy { return &retry.Policy{MaxAttempts: 3, Sleep: retry.NoSleep} }
	next := bottom.URL
	for i := 0; i < 3; i++ {
		layer := httptest.NewServer(retry.LayerHandler(&retry.Client{Policy: policy()}, next, false))
		defer layer.Close()
		next = layer.URL
	}
	if code, _ := get(t, strings.TrimPrefix(next, "http://"), "/"); code != 400 || calls.Load() != 1 {
		t.Fatalf("over HTTP: status %d after %d calls to the bottom", code, calls.Load())
	}
	n := 0
	layers := []retry.Layer{{Policy: policy()}, {Policy: policy()}, {Policy: policy()}}
	a := retry.CallChain(context.Background(), layers, func() retry.Attempt { n++; return retry.Attempt{Status: 400} })
	if a.Status != 400 || n != 1 {
		t.Fatalf("in memory: status %d after %d calls to the bottom", a.Status, n)
	}
}

// Bug: a caller that cancelled during the back-off was counted as a missed
// deadline, although no deadline was set.
func TestRegression_CancelDuringTheBackoffWasReportedAsDeadline(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	p := &retry.Policy{MaxAttempts: 3, Backoff: retry.Fixed{D: time.Second},
		Sleep: func(ctx context.Context, _ time.Duration) error { cancel(); return ctx.Err() }}
	res := p.Do(ctx, true, func(context.Context, int) retry.Attempt { return retry.Attempt{Status: 503} })
	if res.StopReason != "canceled" || res.Attempts != 1 {
		t.Fatalf("%+v", res)
	}
}

// Bug: an answer that arrived just as the deadline passed was used, but its
// attempt was logged and reported as "deadline".
func TestRegression_SuccessAtTheDeadlineHadTheVerdictDeadline(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	res := (&retry.Policy{}).Do(ctx, true, func(context.Context, int) retry.Attempt { cancel(); return retry.Attempt{Status: 200} })
	if res.StopReason != retry.StopOK || res.Verdicts[0].Reason != "ok" {
		t.Fatalf("%+v", res)
	}
}

// Bug: all attempts of a call were counted and logged when the call was
// over, so nothing showed while a client was stuck in retries.
func TestRegression_AttemptsShowedOnlyAfterTheCallEnded(t *testing.T) {
	srv, addr := serve(t, retry.ServerConfig{})
	srv.Inject(retry.Fault{Mode: "503", Count: 2})
	var logs bytes.Buffer
	c := &retry.Client{Metrics: retry.NewClientMetrics(retry.NewRegistry(), nil), Logger: slog.New(slog.NewJSONHandler(&logs, nil))}
	waits := 0
	policy := &retry.Policy{MaxAttempts: 3, Sleep: func(context.Context, time.Duration) error {
		waits++
		if n := c.Metrics.Attempts.Value("503"); n != float64(waits) || strings.Count(logs.String(), `"msg":"attempt"`) != waits {
			t.Errorf("in back-off %d: %v attempts counted, logs:\n%s", waits, n, logs.String())
		}
		if n := c.Metrics.Retries.Total(); n != float64(waits-1) {
			t.Errorf("in back-off %d: %v retries counted, but only %d were sent", waits, n, waits-1)
		}
		return nil
	}}
	c.Do(context.Background(), policy, "GET", "http://"+addr+"/work", nil, nil)
	if waits != 2 || c.Metrics.Retries.Value("status_503") != 2 {
		t.Fatalf("%d waits, %v retries", waits, c.Metrics.Retries.Total())
	}
}

// Bug: an error of a POST without a key was counted as "not_idempotent", so
// the metric did not say whether it was a reset or a timeout.
func TestRegression_PostErrorHidTheKindOfFailure(t *testing.T) {
	srv, addr := serve(t, retry.ServerConfig{})
	srv.Inject(retry.Fault{Mode: "reset"})
	c := &retry.Client{Metrics: retry.NewClientMetrics(retry.NewRegistry(), nil), Policy: &retry.Policy{MaxAttempts: 3}}
	r, _ := c.Do(context.Background(), nil, "POST", "http://"+addr+"/orders", nil, nil)
	if n := c.Metrics.Attempts.Value("connection_reset"); n != 1 || r.Result.StopReason != "not_idempotent" {
		t.Fatalf("connection_reset %v, stop reason %s", n, r.Result.StopReason)
	}
}

// Bug: every failed dial was called connection_refused, also a name that
// does not resolve and a connect timeout.
func TestRegression_UnknownHostWasCalledConnectionRefused(t *testing.T) {
	noHost := &net.OpError{Op: "dial", Net: "tcp", Err: &net.DNSError{Err: "no such host", Name: "db.example", IsNotFound: true}}
	if v := retry.Classify(false, retry.Attempt{Err: noHost}, t0); !v.Retry || v.Reason != "dial_error" {
		t.Fatalf("%+v", v)
	}
}

// Bug: FullJitter with the largest possible cap (a way to write "no cap")
// panicked once the exponential reached it.
func TestRegression_JitterWithTheLargestCapPanicked(t *testing.T) {
	rng := retry.NewRand(1)
	for _, b := range []retry.Backoff{
		retry.FullJitter{Base: 100 * time.Millisecond, Cap: math.MaxInt64},
		retry.EqualJitter{Base: 100 * time.Millisecond, Cap: math.MaxInt64},
		retry.DecorrelatedJitter{Base: 100 * time.Millisecond, Cap: math.MaxInt64},
	} {
		prev := time.Duration(0)
		for n := 1; n <= 200; n++ {
			if prev = b.Delay(n, prev, rng); prev < 0 {
				t.Fatalf("%s retry %d: %v", b.Name(), n, prev)
			}
		}
	}
}

// Bug: a call whose clock was read a moment before another's, but which got
// the lock after it, started the second again and with it the floor.
func TestRegression_BudgetFloorStartedAgainForASlightlyOlderTime(t *testing.T) {
	b := retry.NewBudget(0, 1, 5)
	n := 0
	for i := 100; i > 0; i-- {
		if b.TryWithdraw(t0.Add(time.Duration(i) * time.Microsecond)) {
			n++
		}
	}
	if n != 5 {
		t.Fatalf("a floor of 5 retries a second allowed %d in 100 microseconds", n)
	}
}

// Bug: /admin/fault took any mode and any number: mode=1000 made every
// request panic, a typo became a 503 and count=-1 failed every request.
func TestRegression_UnknownFaultModesAndNegativeNumbersWereAccepted(t *testing.T) {
	_, addr := serve(t, retry.ServerConfig{})
	for _, q := range []string{"mode=1000", "mode=resett", "mode=200", "mode=%2B503", "count=-1", "every=-2", "retry_after=-5", "for=-1s", "mode=slow&delay=-1s", "mode=slow&delay=2h"} {
		if code, b := post(t, addr, "/admin/fault?"+q, "", ""); code != 400 {
			t.Errorf("%s: status %d %s", q, code, b)
		}
		if code, _ := get(t, addr, "/work"); code != 200 {
			t.Errorf("%s: GET /work then answers %d", q, code)
		}
	}
	if code, _ := post(t, addr, "/admin/fault?mode=502&count=1", "", ""); code != 200 {
		t.Errorf("mode=502 refused with %d", code)
	}
}

// Bug: GET /call compared the path as text, so other spellings of /call made
// the client half call itself; and numbers that overflow or make no sense
// were replaced by a default or wrapped around.
func TestRegression_CallEndpointCalledItselfAndWrappedNumbers(t *testing.T) {
	front := &retry.Client{Policy: &retry.Policy{}}
	srv, addr := serve(t, retry.ServerConfig{Front: front})
	srv.SetFrontTarget("http://" + addr)
	for _, q := range []string{"path=/call", "path=//call", "path=/x/../call", "path=/%2563all", "path=/call%23x", "path=/call%3Fpolicy=fixed", "path=work", "path=/%25zz",
		"timeout_ms=9223372036855", "attempts=0", "attempts=101", "base_ms=-1", "cap_ms=soon"} {
		if code, b := get(t, addr, "/call?"+q); code != 400 {
			t.Errorf("%s: status %d %s", q, code, b)
		}
	}
	for _, p := range []string{"/work", "/health", "/work%3Fx=1"} {
		if code, b := get(t, addr, "/call?path="+p); code != 200 {
			t.Errorf("%s: status %d %s", p, code, b)
		}
	}
}

// stuckWriter is a scraper that asked for /metrics and stopped reading.
type stuckWriter struct{ entered, release chan struct{} }

func (w stuckWriter) Write(b []byte) (int, error) {
	select {
	case w.entered <- struct{}{}:
	default:
	}
	<-w.release
	return len(b), nil
}

// Bug: /metrics was written to the connection with a counter's lock held, so
// one scraper that stopped reading blocked every request that counts.
func TestRegression_StuckScraperBlockedEveryCounter(t *testing.T) {
	reg := retry.NewRegistry()
	c := reg.NewCounterVec("demo_total", "Demo.", "code")
	w := stuckWriter{entered: make(chan struct{}, 1), release: make(chan struct{})}
	scraped := make(chan struct{})
	go func() { reg.WritePrometheus(w); close(scraped) }()
	<-w.entered // the scrape is now stuck in a write
	counted := make(chan struct{})
	go func() { c.Inc("200"); close(counted) }()
	select {
	case <-counted:
	case <-time.After(20 * time.Second):
		t.Error("Inc waits for the scraper")
	}
	close(w.release)
	<-scraped
}

// Bug: the server kept every idempotency key for ever and took keys of any
// length, so its memory only grew.
func TestRegression_IdempotencyKeysWereKeptForEver(t *testing.T) {
	now := t0
	s := retry.NewIdempotencyStore()
	s.TTL, s.MaxKeys, s.Now = time.Hour, 2, func() time.Time { return now }
	orders := 0
	order := func(key string) (bool, error) {
		_, replayed, err := s.Do(key, nil, func() retry.StoredResponse { orders++; return retry.StoredResponse{Status: 201} })
		return replayed, err
	}
	order("a")
	now = now.Add(40 * time.Minute)
	order("b")
	if replayed, err := order("a"); !replayed || err != nil { // used again: kept for another hour
		t.Fatal(replayed, err)
	}
	if _, err := order("c"); !errors.Is(err, retry.ErrStoreFull) || orders != 2 {
		t.Fatalf("a full store must refuse a new key, not forget a valid one: %v, %d orders", err, orders)
	}
	now = now.Add(30 * time.Minute) // 70 minutes after a's first use, 30 after its last
	if replayed, err := order("a"); !replayed || err != nil {
		t.Fatal("a key in use was forgotten")
	}
	now = now.Add(35 * time.Minute) // b was last used 65 minutes ago
	if replayed, err := order("c"); replayed || err != nil || s.Len() != 2 || orders != 3 {
		t.Fatalf("%v %v, %d keys, %d orders", replayed, err, s.Len(), orders)
	}
	_, addr := serve(t, retry.ServerConfig{})
	if code, _ := post(t, addr, "/orders", strings.Repeat("k", 256), "{}"); code != 400 {
		t.Fatalf("a key of 256 bytes: status %d", code)
	}
}

type panicTransport struct{}

func (panicTransport) RoundTrip(*http.Request) (*http.Response, error) { panic("bug in a transport") }

// Bug: a panic in a handler closed the connection without an answer, which a
// retrying client takes for a reset and repeats.
func TestRegression_PanicInAHandlerGaveNoAnswer(t *testing.T) {
	var logs bytes.Buffer
	_, addr := serve(t, retry.ServerConfig{Logger: slog.New(slog.NewJSONHandler(&logs, nil)), FrontTarget: "http://x",
		Front: &retry.Client{HTTP: &http.Client{Transport: panicTransport{}}}})
	if code, b := get(t, addr, "/call"); code != 500 || !strings.Contains(b, "internal error") {
		t.Fatalf("status %d %s", code, b)
	}
	if !strings.Contains(logs.String(), "bug in a transport") {
		t.Fatalf("not logged: %s", logs.String())
	}
}

// The anomalies retries cause and the tools that prevent them: a retried
// POST creates a duplicate (at-least-once), an Idempotency-Key makes it
// exactly-once in effect, and a delayed retry of an idempotent PUT
// overwrites a newer write unless the write is conditional.
//
// Author: Animesh Kumar Dubey

package retry

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"testing"
)

// orderServer commits an order, but loses the reply of the first call.
func orderServer(store *IdempotencyStore, key string, orders *int64) func() Attempt {
	calls := 0
	return func() Attempt {
		calls++
		work := func() StoredResponse { *orders++; return StoredResponse{Status: 201} }
		if key != "" {
			store.Do(key, []byte("book"), work)
		} else {
			work()
		}
		if calls == 1 {
			return Attempt{Status: 503}
		}
		return Attempt{Status: 201}
	}
}

func TestAnomalyRetriedPostCreatesADuplicateOrder(t *testing.T) {
	var orders int64
	srv := orderServer(nil, "", &orders)
	p := &Policy{MaxAttempts: 3, Sleep: NoSleep}
	// A naive client that treats the POST as safe to repeat.
	res := p.Do(context.Background(), true, func(context.Context, int) Attempt { return srv() })
	if res.StopReason != StopOK || orders != 2 {
		t.Fatalf("expected the duplicate: %d orders, %+v", orders, res)
	}
}

func TestPostWithoutKeyIsNotRetried(t *testing.T) {
	var orders int64
	srv := orderServer(nil, "", &orders)
	p := &Policy{MaxAttempts: 3, Sleep: NoSleep}
	res := p.Do(context.Background(), Idempotent("POST", ""), func(context.Context, int) Attempt { return srv() })
	if orders != 1 || res.Attempts != 1 || res.StopReason != "not_idempotent" {
		t.Fatalf("%d orders %+v", orders, res)
	}
}

func TestIdempotencyKeyMakesTheRetryExactlyOnceInEffect(t *testing.T) {
	var orders int64
	srv := orderServer(NewIdempotencyStore(), "order-42", &orders)
	p := &Policy{MaxAttempts: 3, Sleep: NoSleep}
	res := p.Do(context.Background(), Idempotent("POST", "order-42"), func(context.Context, int) Attempt { return srv() })
	if orders != 1 || res.StopReason != StopOK || res.Attempts != 2 {
		t.Fatalf("%d orders %+v", orders, res)
	}
}

func TestIdempotencyKeyReusedWithAnotherBody(t *testing.T) {
	s := NewIdempotencyStore()
	work := func() StoredResponse { return StoredResponse{Status: 201, Body: "1"} }
	if _, replayed, err := s.Do("k", []byte("a"), work); err != nil || replayed {
		t.Fatal(err)
	}
	if r, replayed, err := s.Do("k", []byte("a"), work); err != nil || !replayed || r.Body != "1" {
		t.Fatal("same key and body must replay")
	}
	if _, _, err := s.Do("k", []byte("b"), work); !errors.Is(err, ErrKeyReused) {
		t.Fatalf("got %v", err)
	}
}

func TestIdempotencyStoreRunsConcurrentRetriesOnce(t *testing.T) {
	s := NewIdempotencyStore()
	var runs atomic.Int64
	release := make(chan struct{})
	var wg sync.WaitGroup
	for i := 0; i < 10; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			s.Do("k", nil, func() StoredResponse { runs.Add(1); <-release; return StoredResponse{Status: 201} })
		}()
	}
	close(release)
	wg.Wait()
	if runs.Load() != 1 || s.Len() != 1 {
		t.Fatalf("work ran %d times", runs.Load())
	}
}

func TestAnomalyDelayedRetryOfPutLosesANewerWrite(t *testing.T) {
	s := NewVersionedStore()
	s.Put("x", "initial")
	s.Put("x", "A") // A's write; its reply is lost
	s.Put("x", "B") // B writes after A
	s.Put("x", "A") // A's retry lands late
	if v, _ := s.Get("x"); v != "A" {
		t.Fatalf("got %q", v)
	} // B's update is lost: the anomaly
}

func TestConditionalPutMakesTheRetrySafe(t *testing.T) {
	s := NewVersionedStore()
	s.Put("x", "initial")
	_, v := s.Get("x")
	if _, err := s.PutIf("x", "A", v); err != nil {
		t.Fatal(err)
	}
	_, vb := s.Get("x")
	if _, err := s.PutIf("x", "B", vb); err != nil {
		t.Fatal(err)
	}
	if _, err := s.PutIf("x", "A", v); !errors.Is(err, ErrVersionMismatch) {
		t.Fatalf("the late retry must be rejected, got %v", err)
	}
	if val, ver := s.Get("x"); val != "B" || ver != 3 {
		t.Fatalf("got %q v%d", val, ver)
	}
}

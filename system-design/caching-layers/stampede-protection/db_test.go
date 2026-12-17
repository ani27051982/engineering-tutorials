// Unit tests for the fake database used by the service and its tests.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"context"
	"errors"
	"sync"
	"testing"
	"time"
)

func TestDBVersionsAndFailures(t *testing.T) {
	db := NewDB(0)
	ctx := context.Background()
	v, ver, err := db.Read(ctx, "k")
	if err != nil || ver != 1 || v != "value of k (v1)" {
		t.Fatalf("read %q %d %v", v, ver, err)
	}
	if got := db.Write("k"); got != 2 {
		t.Fatalf("write version %d", got)
	}
	if _, ver, _ := db.Read(ctx, "k"); ver != 2 {
		t.Fatalf("version after write %d", ver)
	}
	db.SetFailing(true)
	if _, _, err := db.Read(ctx, "k"); !errors.Is(err, ErrDBDown) {
		t.Fatalf("err %v", err)
	}
	if db.Queries() != 3 {
		t.Fatalf("queries %d", db.Queries())
	}
}

func TestDBHoldLinesUpConcurrentReads(t *testing.T) {
	db := NewDB(time.Hour) // the gate, not the latency, decides
	release := db.Hold()
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if _, _, err := db.Read(context.Background(), "k"); err != nil {
				t.Error(err)
			}
		}()
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := db.WaitInflight(ctx, 8); err != nil {
		t.Fatal(err)
	}
	release()
	wg.Wait()
	if db.Peak() != 8 || db.Inflight() != 0 {
		t.Fatalf("peak %d inflight %d", db.Peak(), db.Inflight())
	}
}

func TestDBReadStopsWhenContextEnds(t *testing.T) {
	db := NewDB(0)
	defer db.Hold()()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if _, _, err := db.Read(ctx, "k"); !errors.Is(err, context.Canceled) {
		t.Fatalf("err %v", err)
	}
}

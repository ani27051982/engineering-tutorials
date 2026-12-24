// Tests for the lock table: sharing, cancelled leaders, failed reads, hot groups.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"fmt"
	"sync"
	"testing"
	"time"
)

// slowStore answers when it is told to.
type slowStore struct {
	*Tuples
	arrived chan []Query
	release chan error
}

func (s slowStore) Read(ctx context.Context, v Version, qs []Query) ([]Result, error) {
	s.arrived <- qs
	select {
	case err := <-s.release:
		if err != nil {
			return nil, err
		}
	case <-ctx.Done(): // like any store, it stops working for a caller that is gone
		return nil, ctx.Err()
	}
	return s.Tuples.Read(ctx, v, qs)
}

func slow(tuples ...string) slowStore {
	s := slowStore{NewTuples(), make(chan []Query, 100), make(chan error, 100)}
	s.Apply(1, adds(tuples...))
	return s
}

func TestOneReadForManyRequests(t *testing.T) {
	s := slow("doc:x#viewer@user:bob")
	table := NewLockTable(s, 10, 16)
	q := []Query{direct(t, "doc:x#viewer@user:bob")}
	var wg sync.WaitGroup
	for i := 0; i < 50; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if res, err := table.Read(ctx0, 1, q); err != nil || !res[0].Found {
				t.Errorf("%v %v", res, err)
			}
		}()
	}
	eventually(t, "49 wait", func() bool { return table.Stats().Joined == 49 })
	s.release <- nil
	wg.Wait()
	if _, err := table.Read(ctx0, 1, q); err != nil {
		t.Error(err)
	}
	if st := table.Stats(); st.Reads != 1 || st.Trips != 1 || st.Hits != 1 || len(table.flights) != 0 || len(table.singles) != 0 {
		t.Errorf("%+v", st)
	}
}

// The request that started the read goes away. The others used to fail with
// its cancelled context.
func TestWaitersSurviveTheLeadersCancellation(t *testing.T) {
	s := slow("doc:x#viewer@user:bob")
	table := NewLockTable(s, 10, 16)
	q := []Query{direct(t, "doc:x#viewer@user:bob")}
	leader, cancel := context.WithCancel(ctx0)
	gone := make(chan error)
	go func() { _, err := table.Read(leader, 1, q); gone <- err }()
	<-s.arrived
	got := make(chan error)
	go func() {
		res, err := table.Read(ctx0, 1, q)
		if err == nil && !res[0].Found {
			err = fmt.Errorf("wrong answer")
		}
		got <- err
	}()
	eventually(t, "the second request waits", func() bool { return table.Stats().Joined == 1 })
	cancel()
	wantErr(t, <-gone, context.Canceled)
	s.release <- nil
	if err := <-got; err != nil {
		t.Errorf("the waiter got %v", err)
	}
}

func TestWaitersOfAFailedReadAllFail(t *testing.T) {
	s := slow()
	table := NewLockTable(s, 10, 16)
	q := []Query{direct(t, "doc:x#viewer@user:bob")}
	errs := make(chan error, 10)
	for i := 0; i < 10; i++ {
		go func() { _, err := table.Read(ctx0, 1, q); errs <- err }()
	}
	eventually(t, "nine wait", func() bool { return table.Stats().Joined == 9 })
	s.release <- ErrStoreDown
	for i := 0; i < 10; i++ {
		select {
		case err := <-errs:
			wantErr(t, err, ErrStoreDown)
		case <-time.After(10 * time.Second):
			t.Fatal("a waiter hangs")
		}
	}
	// The failure is not kept: the next request asks again.
	go func() { s.release <- nil }()
	if _, err := table.Read(ctx0, 1, q); err != nil {
		t.Error(err)
	}
}

func TestVersionsAreNeverMixedInTheLockTable(t *testing.T) {
	s := slow("doc:x#viewer@user:bob")
	s.Apply(2, removes("doc:x#viewer@user:bob"))
	table := NewLockTable(s, 10, 16)
	q := []Query{direct(t, "doc:x#viewer@user:bob")}
	found := map[Version]bool{}
	var mu sync.Mutex
	var wg sync.WaitGroup
	for _, v := range []Version{1, 2} {
		wg.Add(1)
		go func() {
			defer wg.Done()
			res, err := table.Read(ctx0, v, q)
			if err != nil {
				t.Error(err)
				return
			}
			mu.Lock()
			found[v] = res[0].Found
			mu.Unlock()
		}()
	}
	<-s.arrived
	<-s.arrived // two reads, although it is the same question
	s.release <- nil
	s.release <- nil
	wg.Wait()
	if !found[1] || found[2] {
		t.Errorf("%v", found)
	}
}

func TestHotGroupIsReadOnce(t *testing.T) {
	s := slow("group:g#member@user:1", "group:g#member@user:9", "group:g#member@group:h#member")
	table := NewLockTable(s, 100, 3)
	var wg sync.WaitGroup
	for i := 0; i < 30; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			res, err := table.Read(ctx0, 1, []Query{direct(t, fmt.Sprintf("group:g#member@user:%d", i))})
			if err != nil || res[0].Found != (i == 1 || i == 9) {
				t.Errorf("user %d: %v %v", i, res, err)
			}
		}()
	}
	eventually(t, "26 wait", func() bool { return table.Stats().Joined == 26 })
	for i := 0; i < 4; i++ {
		s.release <- nil
	}
	wg.Wait()
	// Now the whole set is here and answers everything about it.
	res, err := table.Read(ctx0, 1, []Query{direct(t, "group:g#member@user:77"), {Set: set(t, "group:g#member"), Kind: KindUsersets}, {Set: set(t, "group:g#member"), Kind: KindAll}})
	if err != nil || res[0].Found || len(res[1].Subjects) != 1 || len(res[2].Subjects) != 3 {
		t.Errorf("%v %v", res, err)
	}
	if st := table.Stats(); st.Reads != 4 || st.Hot != 1 {
		t.Errorf("%+v", st)
	}
}

func TestLockTableOff(t *testing.T) {
	s := NewTuples()
	s.Apply(1, adds("doc:x#viewer@user:bob"))
	table := NewLockTable(s, -1, 0) // keeps nothing
	table.Off = true
	q := direct(t, "doc:x#viewer@user:bob")
	if _, err := table.Read(ctx0, 1, []Query{q, q}); err != nil {
		t.Error(err)
	}
	if st := table.Stats(); st.Reads != 2 || st.Joined != 0 || st.Hits != 0 {
		t.Errorf("%+v", st)
	}
}

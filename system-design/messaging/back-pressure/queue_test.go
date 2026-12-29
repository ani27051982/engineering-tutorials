// Unit tests for queue.go and spill.go: every overflow policy, waiting
// Put and Take, and the spill queue's FIFO order across memory and disk.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"context"
	"errors"
	"io"
	"math/rand/v2"
	"reflect"
	"strings"
	"testing"
	"time"
)

func fill(q *Queue[int], n int) []OfferResult {
	var out []OfferResult
	for i := 1; i <= n; i++ {
		r, _ := q.Offer(i)
		out = append(out, r)
	}
	return out
}

func drain(q *Queue[int]) []int {
	var out []int
	for {
		v, ok := q.Poll()
		if !ok {
			return out
		}
		out = append(out, v)
	}
}

func TestBlockQueueRefusesWhenFullAndLosesNothing(t *testing.T) {
	q := NewQueue[int](QueueConfig{Capacity: 3, Policy: Block})
	res := fill(q, 5)
	if res[2] != Accepted || res[3] != Full || res[4] != Full {
		t.Fatalf("results %v", res)
	}
	if got := drain(q); !reflect.DeepEqual(got, []int{1, 2, 3}) {
		t.Fatalf("drained %v", got)
	}
	if s := q.Stats(); s.Dropped() != 0 || s.Refused != 2 || s.PeakDepth != 3 {
		t.Fatalf("stats %+v", s)
	}
}

func TestDropNewestKeepsTheOldest(t *testing.T) {
	q := NewQueue[int](QueueConfig{Capacity: 3, Policy: DropNewest})
	fill(q, 5)
	if got := drain(q); !reflect.DeepEqual(got, []int{1, 2, 3}) {
		t.Fatalf("drained %v", got)
	}
	if q.Stats().DroppedNewest != 2 {
		t.Fatalf("stats %+v", q.Stats())
	}
}

func TestDropOldestKeepsTheNewestAndReturnsTheEvicted(t *testing.T) {
	q := NewQueue[int](QueueConfig{Capacity: 3, Policy: DropOldest})
	fill(q, 3)
	r, evicted := q.Offer(4)
	if r != AcceptedDroppedOldest || evicted != 1 || !r.Admitted() {
		t.Fatalf("offer 4: %v evicted %d", r, evicted)
	}
	q.Offer(5)
	if got := drain(q); !reflect.DeepEqual(got, []int{3, 4, 5}) {
		t.Fatalf("drained %v", got)
	}
}

func TestSampleThinsPastTheWatermark(t *testing.T) {
	q := NewQueue[int](QueueConfig{Capacity: 8, Policy: Sample, SampleWatermark: 0.5, SampleEvery: 2})
	fill(q, 12)
	// 1-4 fill to the watermark, then every 2nd is kept until full.
	if got := drain(q); !reflect.DeepEqual(got, []int{1, 2, 3, 4, 6, 8, 10, 12}) {
		t.Fatalf("drained %v", got)
	}
	if s := q.Stats(); s.Sampled != 4 || s.DroppedNewest != 0 {
		t.Fatalf("stats %+v", s)
	}
}

func TestUnboundedNeverRefuses(t *testing.T) {
	q := NewQueue[int](QueueConfig{Capacity: 2, Policy: Unbounded})
	for _, r := range fill(q, 100) {
		if r != Accepted {
			t.Fatal(r)
		}
	}
	if q.Len() != 100 || q.Stats().PeakDepth != 100 {
		t.Fatalf("len %d", q.Len())
	}
}

func TestPutWaitsForRoomAndTakeWaitsForItems(t *testing.T) {
	q := NewQueue[int](QueueConfig{Capacity: 1, Policy: Block})
	q.Offer(1)
	done := make(chan OfferResult)
	go func() {
		r, _ := q.Put(context.Background(), 2)
		done <- r
	}()
	select {
	case <-done:
		t.Fatal("Put returned while the queue was full")
	case <-time.After(20 * time.Millisecond):
	}
	if v, _ := q.Take(context.Background()); v != 1 {
		t.Fatal(v)
	}
	if r := <-done; r != Accepted {
		t.Fatal(r)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Millisecond)
	defer cancel()
	if r, err := q.Put(ctx, 3); r != Full || !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("Put on a full queue: %v %v", r, err)
	}
	q.Poll()
	ctx2, cancel2 := context.WithTimeout(context.Background(), 10*time.Millisecond)
	defer cancel2()
	if _, err := q.Take(ctx2); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatal(err)
	}
}

func TestParsePolicyRoundTrips(t *testing.T) {
	for _, p := range []Policy{Unbounded, Block, DropNewest, DropOldest, Sample} {
		got, err := ParsePolicy(p.String())
		if err != nil || got != p {
			t.Fatalf("%v: %v %v", p, got, err)
		}
	}
	if _, err := ParsePolicy("lifo"); err == nil {
		t.Fatal("want an error")
	}
}

func msgs(ids ...uint64) []Message {
	out := make([]Message, len(ids))
	for i, id := range ids {
		out[i] = Message{ID: id, Key: "k"}
	}
	return out
}

func spillDrain(q *SpillQueue) []uint64 {
	var out []uint64
	for {
		m, ok := q.Poll()
		if !ok {
			return out
		}
		out = append(out, m.ID)
	}
}

func testSpill(t *testing.T, store SpillStore) {
	t.Helper()
	q := NewSpillQueue(2, 3, store)
	var res []OfferResult
	for _, m := range msgs(1, 2, 3, 4, 5, 6) {
		r, _ := q.Offer(m)
		res = append(res, r)
	}
	if res[4] != Accepted || res[5] != DroppedNewest {
		t.Fatalf("results %v", res)
	}
	if q.Len() != 5 || q.MemLen() != 2 || q.Stats().PeakDisk != 3 {
		t.Fatalf("len %d mem %d stats %+v", q.Len(), q.MemLen(), q.Stats())
	}
	// Take one, then offer: the new one must queue behind the spilled ones.
	if m, _ := q.Poll(); m.ID != 1 {
		t.Fatal(m.ID)
	}
	q.Offer(Message{ID: 7})
	if got := spillDrain(q); !reflect.DeepEqual(got, []uint64{2, 3, 4, 5, 7}) {
		t.Fatalf("drained %v", got)
	}
	if store.Len() != 0 || store.Bytes() != 0 {
		t.Fatalf("store not empty: %d messages, %d bytes", store.Len(), store.Bytes())
	}
}

func TestSpillQueueKeepsFIFOOrderInMemory(t *testing.T) { testSpill(t, NewMemStore()) }

func TestSpillQueueKeepsFIFOOrderOnDisk(t *testing.T) {
	fs, err := NewFileStore(t.TempDir(), "spill.log")
	if err != nil {
		t.Fatal(err)
	}
	defer fs.Close()
	testSpill(t, fs)
}

func TestFileStoreRoundTripsMessages(t *testing.T) {
	fs, err := NewFileStore(t.TempDir(), "spill.log")
	if err != nil {
		t.Fatal(err)
	}
	defer fs.Close()
	in := Message{ID: 9, Tenant: "a", Key: "order-9", Partition: 3, Seq: 4, Created: Epoch, Payload: "hello"}
	if err := fs.Append(in); err != nil {
		t.Fatal(err)
	}
	if fs.Bytes() <= 0 || fs.Len() != 1 {
		t.Fatalf("bytes %d len %d", fs.Bytes(), fs.Len())
	}
	out, err := fs.Pop()
	if err != nil || !reflect.DeepEqual(in, out) {
		t.Fatalf("got %+v %v", out, err)
	}
	if _, err := fs.Pop(); !errors.Is(err, io.EOF) {
		t.Fatalf("empty store: %v", err)
	}
}

// failingStore is a disk that refuses every write.
type failingStore struct{ *MemStore }

func (failingStore) Append(Message) error { return errors.New("no space left on device") }

func TestSpillQueueTellsADiskErrorFromAFullDisk(t *testing.T) {
	q := NewSpillQueue(1, 10, failingStore{NewMemStore()})
	q.Offer(Message{ID: 1})
	if r, _ := q.Offer(Message{ID: 2}); r != DroppedDiskError || r.Admitted() {
		t.Fatal(r)
	}
	if s := q.Stats(); s.DiskErrors != 1 || s.DroppedNewest != 0 || s.Accepted != 1 {
		t.Fatalf("stats %+v", s)
	}
}

// TestFileStoreCompactsWithoutLosingAnything mixes appends and reads of
// records of many sizes, so that the file is compacted at many depths.
func TestFileStoreCompactsWithoutLosingAnything(t *testing.T) {
	fs, err := NewFileStore(t.TempDir(), "spill.log")
	if err != nil {
		t.Fatal(err)
	}
	defer fs.Close()
	rng := rand.New(rand.NewPCG(1, 2))
	payload := strings.Repeat("p", 9000)
	appended, popped := uint64(0), uint64(0)
	unread, unreadBytes := deque[int64]{}, int64(0)
	compactions := 0
	for i := 0; i < 4000; i++ {
		if fs.Len() == 0 || rng.IntN(100) < 52 {
			before := fs.Bytes()
			appended++
			if err := fs.Append(Message{ID: appended, Payload: payload[:rng.IntN(len(payload))]}); err != nil {
				t.Fatal(err)
			}
			unread.pushBack(fs.Bytes() - before)
			unreadBytes += fs.Bytes() - before
		} else {
			before := fs.Bytes()
			m, err := fs.Pop()
			popped++
			if err != nil || m.ID != popped {
				t.Fatalf("got message %d %v, want %d", m.ID, err, popped)
			}
			unreadBytes -= unread.popFront()
			if fs.Len() > 0 && fs.Bytes() < before {
				compactions++
			}
		}
		if fs.Bytes() > 2*unreadBytes+compactAfter+int64(len(payload)+500) {
			t.Fatalf("file of %d bytes for %d unread", fs.Bytes(), unreadBytes)
		}
	}
	if compactions == 0 {
		t.Fatal("the file was never compacted")
	}
}

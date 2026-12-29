// Unit tests for wal.go: LSNs as byte offsets, reading from an LSN,
// retention and recycled WAL, rewind (truncate and undo with before
// images), snapshots.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"errors"
	"testing"
	"time"
)

// appendN appends n records of key "k<i>" (value "v") and returns them.
func appendN(w *WAL, n int) []Record {
	var out []Record
	for i := 0; i < n; i++ {
		key := "k" + string(rune('a'+i))
		r := Record{Start: w.End(), Epoch: 1, Key: key, Value: "v", Committed: Epoch.Add(time.Duration(i) * time.Millisecond)}
		r.LSN = r.Start + r.Size()
		w.Append(r)
		out = append(out, r)
	}
	return out
}

func TestLSNIsTheByteOffsetOfTheRecordEnd(t *testing.T) {
	w := NewWAL(0)
	rs := appendN(w, 3)
	// Each record is 32 bytes of header + 2 bytes of key + 1 byte of value.
	for i, r := range rs {
		if r.Size() != 35 || r.LSN != uint64(35*(i+1)) {
			t.Fatalf("record %d: size %d LSN %d", i, r.Size(), r.LSN)
		}
	}
	if w.End() != 105 || w.RetainedBytes() != 105 || w.Len() != 3 {
		t.Fatalf("end %d retained %d len %d", w.End(), w.RetainedBytes(), w.Len())
	}
	if r, ok := w.At(70); !ok || r.Key != "kb" {
		t.Fatalf("At(70) = %+v %v", r, ok)
	}
	if _, ok := w.At(71); ok {
		t.Fatal("At must only find record ends")
	}
}

func TestAppendOutOfOrderPanics(t *testing.T) {
	defer func() {
		if recover() == nil {
			t.Fatal("expected a panic")
		}
	}()
	w := NewWAL(0)
	w.Append(Record{Start: 10, LSN: 50})
}

func TestFromReturnsRecordsAfterAnLSN(t *testing.T) {
	w := NewWAL(0)
	appendN(w, 5)
	rs, err := w.From(70, 0)
	if err != nil || len(rs) != 3 || rs[0].Key != "kc" {
		t.Fatalf("From(70) = %v, %v", rs, err)
	}
	rs, _ = w.From(70, 2)
	if len(rs) != 2 {
		t.Fatalf("max ignored: %d", len(rs))
	}
	rs, _ = w.From(w.End(), 0)
	if len(rs) != 0 {
		t.Fatal("nothing after the tip")
	}
	if at, ok := w.CommitTimeAfter(70); !ok || !at.Equal(Epoch.Add(2*time.Millisecond)) {
		t.Fatalf("CommitTimeAfter(70) = %v %v", at, ok)
	}
	if _, ok := w.CommitTimeAfter(w.End()); ok {
		t.Fatal("a reader at the tip has nothing unseen")
	}
}

func TestRetentionRecyclesOldWALButNotWhatTheNodeStillNeeds(t *testing.T) {
	w := NewWAL(100) // fewer than 3 records of 35 bytes
	appendN(w, 5)    // 175 bytes
	// The node has only applied up to 35: nothing after that may go.
	if n := w.Trim(35); n != 35 || w.Start() != 35 {
		t.Fatalf("trimmed %d, start %d", n, w.Start())
	}
	// Then it keeps at most 100 bytes: the newest 2 records (70 bytes).
	if n := w.Trim(w.End()); n != 70 || w.Start() != 105 || w.RetainedBytes() != 70 {
		t.Fatalf("trimmed %d, start %d, retained %d", n, w.Start(), w.RetainedBytes())
	}
	if _, err := w.From(70, 0); !errors.Is(err, ErrWALRecycled) {
		t.Fatalf("reading recycled WAL: %v", err)
	}
	if rs, err := w.From(105, 0); err != nil || len(rs) != 2 {
		t.Fatalf("From(start) = %d records, %v", len(rs), err)
	}
	if NewWAL(0).Trim(1<<60) != 0 {
		t.Fatal("retain 0 keeps everything")
	}
}

func TestLastEpochSurvivesRecycling(t *testing.T) {
	w := NewWAL(10) // less than one record
	w.Append(Record{Start: 0, LSN: 40, Epoch: 3})
	w.Append(Record{Start: 40, LSN: 80, Epoch: 5})
	if w.Trim(80); w.Len() != 0 || w.LastEpoch() != 5 {
		t.Fatalf("%d records left, last epoch %d", w.Len(), w.LastEpoch())
	}
}

// A full WAL is trimmed after every flush, so trimming must not copy what
// stays: with 4 MB of small records that was megabytes per write.
func TestTrimmingDoesNotCopyTheWAL(t *testing.T) {
	w := NewWAL(1 << 20)
	for i := 0; w.End() < 2<<20; i++ {
		w.Append(Record{Start: w.End(), LSN: w.End() + 40, Epoch: 1})
	}
	w.Trim(w.End())
	w.retain -= 40 * 200
	if n := testing.AllocsPerRun(100, func() { w.retain -= 40; w.Trim(w.End()) }); n != 0 {
		t.Fatalf("%v allocations per trim of one record", n)
	}
}

func TestTruncateAfterAndUndoRewindADivergentTail(t *testing.T) {
	w := NewWAL(0)
	e := NewEngine()
	e.Load("ka", "v0")
	var rs []Record
	for i, val := range []string{"v1", "v2", "v3"} {
		key := "ka"
		if i == 2 {
			key = "new"
		}
		prev, found := e.Get(key)
		r := Record{Start: w.End(), Epoch: 1, Key: key, Value: val, PrevValue: prev.Value, PrevLSN: prev.LSN,
			PrevEpoch: prev.Epoch, PrevFound: found}
		r.LSN = r.Start + r.Size()
		w.Append(r)
		e.Apply(r)
		rs = append(rs, r)
	}
	w.MarkAcked(rs[2].LSN)
	cut := w.TruncateAfter(rs[0].LSN)
	if len(cut) != 2 || w.End() != rs[0].LSN || !cut[1].Acked {
		t.Fatalf("cut %d records, end %d", len(cut), w.End())
	}
	// Undo newest first.
	for i := len(cut) - 1; i >= 0; i-- {
		e.Undo(cut[i])
	}
	if v, _ := e.Get("ka"); v.Value != "v1" || v.LSN != rs[0].LSN {
		t.Fatalf("ka = %+v", v)
	}
	if _, ok := e.Get("new"); ok {
		t.Fatal("a key the tail created must be gone")
	}
	if e.Applied() != rs[0].LSN || e.Rows() != 1 {
		t.Fatalf("applied %d rows %d", e.Applied(), e.Rows())
	}
}

func TestSnapshotRestoreAndReset(t *testing.T) {
	e := NewEngine()
	e.Load("a", "1")
	r := Record{Start: 0, LSN: 40, Epoch: 2, Key: "b", Value: "22"}
	e.Apply(r)
	if e.Bytes() != uint64(1+1+16+1+2+16) {
		t.Fatalf("bytes %d", e.Bytes())
	}
	s := e.Snapshot()
	e.Apply(Record{Start: 40, LSN: 80, Key: "c", Value: "x"})
	f := NewEngine()
	f.Restore(s)
	if f.Applied() != 40 || f.Rows() != 2 || f.Bytes() != s.Bytes {
		t.Fatalf("restored applied %d rows %d", f.Applied(), f.Rows())
	}
	if v, _ := f.Get("b"); v.Epoch != 2 || v.LSN != 40 {
		t.Fatalf("b = %+v", v)
	}
	w := NewWAL(0)
	w.Reset(s.LSN)
	if w.Start() != 40 || w.End() != 40 || w.Len() != 0 {
		t.Fatal("reset")
	}
	// The next record starts where the snapshot ends.
	w.Append(Record{Start: 40, LSN: 75})
}

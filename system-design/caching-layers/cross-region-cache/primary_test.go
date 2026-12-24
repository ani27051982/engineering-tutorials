// Unit tests for primary.go: the main database, its log and a replica that follows it.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"testing"
	"time"
)

func at(d time.Duration) time.Time { return Epoch.Add(d) }

func TestMainNumbersEveryCommitAndReadsAtAPosition(t *testing.T) {
	m := NewMain()
	if row, pos := m.Read("a"); row.Version != 0 || pos != 0 {
		t.Fatalf("empty database: %+v at %d", row, pos)
	}
	m.Write("a", "1", at(0))
	c := m.Write("b", "2", at(time.Second))
	if c.Pos != 2 || c.Key != "b" || c.Value != "2" || !c.At.Equal(at(time.Second)) {
		t.Fatalf("change %+v", c)
	}
	if row, pos := m.Read("a"); row.Version != 1 || row.Value != "1" || pos != 2 || m.Pos() != 2 {
		t.Fatalf("a = %+v at %d", row, pos)
	}
}

func TestMainNextWalksTheLogAndSurvivesATrim(t *testing.T) {
	m := NewMain()
	for _, v := range []string{"1", "2", "3"} {
		m.Write("k", v, at(0))
	}
	m.Trim(2)
	m.Trim(1) // a slower region reporting later must not bring records back
	if m.LogLen() != 1 {
		t.Fatalf("log holds %d records after a trim to 2 of 3", m.LogLen())
	}
	if c, ok := m.Next(2); !ok || c.Pos != 3 || c.Value != "3" {
		t.Fatalf("record after 2: %+v %v", c, ok)
	}
	if _, ok := m.Next(3); ok {
		t.Fatal("a record after the last one")
	}
}

func TestSnapshotIsACopyAndAReplicaFollowsFromIt(t *testing.T) {
	m := NewMain()
	m.Write("a", "1", at(0))
	rows, pos := m.Snapshot()
	c := m.Write("a", "2", at(0))
	r := NewReplica(rows, pos)
	if row, p := r.Read("a"); row.Value != "1" || p != 1 {
		t.Fatalf("replica from the snapshot has %+v at %d", row, p)
	}
	r.Apply(c)
	if row, _ := r.Read("a"); row.Value != "2" || row.Version != 2 || r.Pos() != 2 {
		t.Fatalf("after the record: %+v at %d", row, r.Pos())
	}
}

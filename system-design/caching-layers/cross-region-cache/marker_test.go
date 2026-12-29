// Unit tests for marker.go: remote markers.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"testing"
	"time"
)

func TestMarkerLivesFromBeginUntilTheReplicaHasTheWrite(t *testing.T) {
	m := NewMarkers(time.Minute, false)
	if m.Has("k", at(0)) {
		t.Fatal("a marker out of nowhere")
	}
	id := m.Begin("k", at(0))
	if !m.Has("k", at(0)) {
		t.Fatal("no marker while the write is on its way")
	}
	m.Commit("k", id, 7, 3)
	m.Applied("k", 6)
	if !m.Has("k", at(0)) {
		t.Fatal("an older write of the key cleared the marker")
	}
	m.Applied("other", 7)
	m.Applied("k", 7)
	if m.Has("k", at(0)) || m.Len() != 0 {
		t.Fatal("the marker outlived the write it waited for")
	}
}

func TestMarkerOfAWriteTheStreamDeliveredFirst(t *testing.T) {
	m := NewMarkers(time.Minute, false)
	id := m.Begin("k", at(0))
	m.Applied("k", 7) // faster than the answer to the writer
	if !m.Has("k", at(0)) {
		t.Fatal("the outcome is not known yet")
	}
	m.Commit("k", id, 7, 7)
	if m.Len() != 0 {
		t.Fatal("a marker that waits for something already there never clears")
	}
}

func TestMarkerWaitsForTheLatestOfTwoWrites(t *testing.T) {
	m := NewMarkers(time.Minute, false)
	a, b := m.Begin("k", at(0)), m.Begin("k", at(0))
	m.Commit("k", b, 9, 0)
	m.Commit("k", a, 8, 0) // answers can arrive in either order
	m.Applied("k", 8)
	if !m.Has("k", at(0)) {
		t.Fatal("cleared by the first of two writes")
	}
	m.Applied("k", 9)
	if m.Has("k", at(0)) {
		t.Fatal("not cleared by the second")
	}
}

func TestAbortedAndForgottenWrites(t *testing.T) {
	m := NewMarkers(10*time.Second, false)
	id := m.Begin("k", at(0))
	other := m.Begin("k", at(0))
	m.Abort("k", id)
	if !m.Has("k", at(0)) {
		t.Fatal("aborting one write cleared the other's marker")
	}
	m.Abort("k", other)
	m.Abort("k", other)
	if m.Len() != 0 {
		t.Fatal("aborted marker still there")
	}
	m.Begin("k", at(0)) // its server crashes: no Commit, no Abort
	if !m.Has("k", at(9*time.Second)) || m.Has("k", at(10*time.Second)) {
		t.Fatal("a marker with an unknown outcome lasts exactly its TTL")
	}
}

func TestExpireGivesUpInOrderAndOnlyOnWritesWithoutAnOutcome(t *testing.T) {
	m := NewMarkers(10*time.Second, false)
	m.Commit("answered", m.Begin("answered", at(0)), 5, 0) // waits for position 5, however long that takes
	m.Begin("lost", at(0))
	m.Abort("refused", m.Begin("refused", at(0)))
	m.Begin("later", at(3*time.Second))
	m.Expire(at(10 * time.Second))
	if m.Len() != 2 || m.Want("answered") != 5 || len(m.begun) != 1 {
		t.Fatalf("%d markers, answered waits for %d, %d writes remembered", m.Len(), m.Want("answered"), len(m.begun))
	}
	m.Expire(at(13 * time.Second))
	if m.Len() != 1 || len(m.begun) != 0 {
		t.Fatalf("%d markers and %d writes left", m.Len(), len(m.begun))
	}
}

func TestLostPoolForgetsAndIgnoresLateCommits(t *testing.T) {
	m := NewMarkers(time.Minute, false)
	id := m.Begin("k", at(0))
	if n := m.Lose(); n != 1 {
		t.Fatalf("lost %d markers", n)
	}
	m.Commit("k", id, 5, 0)
	if m.Has("k", at(0)) {
		t.Fatal("the lost pool remembers")
	}
}

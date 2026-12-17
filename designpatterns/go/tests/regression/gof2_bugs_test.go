//go:build regression

// Regression tests: gof2 bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"reflect"
	"testing"

	cor "tutorials/designpatterns/behavioral/chainofresponsibility"
	"tutorials/designpatterns/behavioral/iterator"
	"tutorials/designpatterns/behavioral/mediator"
	"tutorials/designpatterns/behavioral/memento"
)

// Bug: `amount < limit` escalated a claim of exactly the limit.
func TestChainLimitIsInclusiveSoExactLimitIsNotEscalated(t *testing.T) {
	for amount, want := range map[int64]string{100_000: "TeamLead", 500_000: "Manager"} {
		if got, _ := cor.Approve(cor.DefaultChain(), amount); got.ApprovedBy != want {
			t.Errorf("%d approved by %s, want %s", amount, got.ApprovedBy, want)
		}
	}
}

// Bug: the end of the chain returned an empty path when rejecting.
func TestChainRejectionStillReportsEveryHandlerWalked(t *testing.T) {
	got, _ := cor.Approve(cor.DefaultChain(), 1_000_000_000)
	if got.ApprovedBy != cor.Rejected || !reflect.DeepEqual(got.Path, []string{"TeamLead", "Manager", "Director"}) {
		t.Fatalf("got %+v", got)
	}
}

// Bug: FilterIterator.HasNext pulled a match from the source and dropped it.
func TestFilterHasNextMustNotConsumeAMatch(t *testing.T) {
	p := &iterator.Playlist{}
	for _, title := range []string{"A", "B", "C"} {
		p.Add(title, "rock")
	}
	it := p.GenreIterator("rock")
	var seen []string
	for it.HasNext() && it.HasNext() {
		s, _ := it.Next()
		seen = append(seen, s.Title)
	}
	if !reflect.DeepEqual(seen, []string{"A", "B", "C"}) {
		t.Fatalf("seen %v", seen)
	}
}

// Bug: stopping the reverse walk at pos > 0 skipped the first element.
func TestReverseIteratorMustIncludeTheFirstElement(t *testing.T) {
	if got := iterator.Collect[string](iterator.NewReverseIterator([]string{"first", "second"})); !reflect.DeepEqual(got, []string{"second", "first"}) {
		t.Fatalf("got %v", got)
	}
}

// Bug: loading every page on creation, or asking for one more empty page.
func TestPaginatedIteratorMustNotFetchEagerlyOrPastTheEnd(t *testing.T) {
	api, _ := iterator.NewPagedSongAPI(make([]iterator.Song, 4), 2)
	it := iterator.NewPaginatedIterator(api)
	if api.FetchCount() != 0 {
		t.Fatal("fetched on creation")
	}
	if n := len(iterator.Collect[iterator.Song](it)); n != 4 || it.HasNext() || api.FetchCount() != 2 {
		t.Fatalf("n=%d fetches=%d", n, api.FetchCount())
	}
}

// Bug: looping over every member echoed a broadcast back to its sender.
func TestBroadcastMustNotEchoToTheSender(t *testing.T) {
	room := mediator.NewChatRoom()
	alice, bob := mediator.NewUser("alice", room), mediator.NewUser("bob", room)
	room.Join(alice)
	room.Join(bob)
	if n, _ := alice.Send("hi"); n != 1 || len(alice.Received()) != 0 {
		t.Fatalf("n=%d alice=%v", n, alice.Received())
	}
}

// Bug: a full history dropped the newest snapshot instead of the oldest.
func TestHistoryOverflowDropsTheOldestNotTheNewest(t *testing.T) {
	e := memento.NewEditor()
	h, _ := memento.NewHistory[memento.Snapshot](2)
	for _, w := range []string{"one ", "two ", "three"} {
		e.Type(w)
		h.Push(e.Save())
	}
	e.Type("!")
	s, _ := h.Pop()
	e.Restore(s)
	if e.Text() != "one two three" {
		t.Fatalf("text %q", e.Text())
	}
}

// Bug: storing the editor's []rune buffer in the snapshot made it alias the
// live buffer, so later typing changed the saved text.
func TestSnapshotMustNotChangeWhenTheEditorChanges(t *testing.T) {
	e := memento.NewEditor()
	e.Type("draft")
	s := e.Save()
	e.Backspace(5)
	e.Type("rewritten")
	e.Restore(s)
	if e.Text() != "draft" || e.Cursor() != 5 {
		t.Fatalf("got %q %d", e.Text(), e.Cursor())
	}
}

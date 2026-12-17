//go:build integration

// Integration tests: chat memento.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/behavioral/mediator"
	"tutorials/designpatterns/behavioral/memento"
)

// composeBox is a user's message box: editing with undo (memento), then
// send-and-clear through the room (mediator). A rejected send restores the
// draft from the snapshot taken just before it.
type composeBox struct {
	user    *mediator.User
	editor  *memento.Editor
	history *memento.History[memento.Snapshot]
}

func newComposeBox(u *mediator.User) *composeBox {
	h, _ := memento.NewHistory[memento.Snapshot](10)
	return &composeBox{user: u, editor: memento.NewEditor(), history: h}
}

func (b *composeBox) checkpoint() { b.history.Push(b.editor.Save()) }

func (b *composeBox) undo() error {
	s, err := b.history.Pop()
	if err != nil {
		return err
	}
	return b.editor.Restore(s)
}

func (b *composeBox) sendTo(recipient string) error {
	beforeSend := b.editor.Save()
	text := b.editor.Text()
	b.editor.MoveTo(len([]rune(text)))
	b.editor.Backspace(len([]rune(text))) // clear the box, as chat apps do
	if err := b.user.SendTo(recipient, text); err != nil {
		b.editor.Restore(beforeSend) // the draft is not lost
		return err
	}
	return nil
}

func makeRoom(t *testing.T) (*mediator.ChatRoom, *mediator.User, *mediator.User) {
	t.Helper()
	room := mediator.NewChatRoom()
	alice, bob := mediator.NewUser("alice", room), mediator.NewUser("bob", room)
	if room.Join(alice) != nil || room.Join(bob) != nil {
		t.Fatal("join failed")
	}
	return room, alice, bob
}

func TestUndoATypoThenBroadcastTheCorrectedDraft(t *testing.T) {
	_, alice, bob := makeRoom(t)
	box := newComposeBox(alice)
	box.editor.Type("Meeting at ")
	box.checkpoint()
	box.editor.Type("13:00 sharp")
	if err := box.undo(); err != nil {
		t.Fatal(err)
	}
	box.editor.Type("14:00")
	if n, err := alice.Send(box.editor.Text()); n != 1 || err != nil {
		t.Fatalf("Send = %d, %v", n, err)
	}
	if got := bob.Received(); !reflect.DeepEqual(got, []string{"alice: Meeting at 14:00"}) {
		t.Fatalf("bob got %v", got)
	}
}

func TestRejectedDirectMessageRestoresTheDraft(t *testing.T) {
	_, alice, bob := makeRoom(t)
	box := newComposeBox(alice)
	box.editor.Type("see you soon")
	if err := box.sendTo("carol"); !errors.Is(err, mediator.ErrNotMember) {
		t.Fatalf("err = %v", err)
	}
	if box.editor.Text() != "see you soon" || box.editor.Cursor() != len("see you soon") {
		t.Fatalf("draft lost: %q %d", box.editor.Text(), box.editor.Cursor())
	}
	if err := box.sendTo("bob"); err != nil {
		t.Fatal(err)
	}
	if got := bob.Received(); !reflect.DeepEqual(got, []string{"alice (direct): see you soon"}) || box.editor.Text() != "" {
		t.Fatalf("bob got %v, box %q", got, box.editor.Text())
	}
}

func TestRecipientLeavingMidConversationKeepsTheDraft(t *testing.T) {
	room, alice, bob := makeRoom(t)
	box := newComposeBox(alice)
	box.editor.Type("first")
	box.sendTo("bob")
	room.Leave(bob)
	box.editor.Type("second")
	if err := box.sendTo("bob"); !errors.Is(err, mediator.ErrNotMember) {
		t.Fatalf("err = %v", err)
	}
	if box.editor.Text() != "second" || !reflect.DeepEqual(bob.Received(), []string{"alice (direct): first"}) {
		t.Fatalf("box %q, bob %v", box.editor.Text(), bob.Received())
	}
}

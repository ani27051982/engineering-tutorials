// Unit tests for mediator.go in the mediator package.
//
// Author: Animesh Kumar Dubey

package mediator_test

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/behavioral/mediator"
)

func roomWith(t *testing.T, names ...string) (*mediator.ChatRoom, map[string]*mediator.User) {
	t.Helper()
	room := mediator.NewChatRoom()
	users := map[string]*mediator.User{}
	for _, n := range names {
		users[n] = mediator.NewUser(n, room)
		if err := room.Join(users[n]); err != nil {
			t.Fatal(err)
		}
	}
	return room, users
}

func TestBroadcastReachesEveryoneButTheSender(t *testing.T) {
	_, u := roomWith(t, "alice", "bob", "carol")
	if n, err := u["alice"].Send("hi"); n != 2 || err != nil {
		t.Fatalf("Send = %d, %v", n, err)
	}
	if len(u["alice"].Received()) != 0 {
		t.Fatal("sender received its own message")
	}
	for _, name := range []string{"bob", "carol"} {
		if got := u[name].Received(); !reflect.DeepEqual(got, []string{"alice: hi"}) {
			t.Fatalf("%s got %v", name, got)
		}
	}
}

func TestDirectMessageReachesOnlyTheRecipient(t *testing.T) {
	_, u := roomWith(t, "alice", "bob", "carol")
	if err := u["alice"].SendTo("bob", "psst"); err != nil {
		t.Fatal(err)
	}
	if got := u["bob"].Received(); !reflect.DeepEqual(got, []string{"alice (direct): psst"}) {
		t.Fatalf("bob got %v", got)
	}
	if len(u["carol"].Received()) != 0 {
		t.Fatal("carol received a direct message")
	}
}

func TestJoinTwiceAndLeaveTwiceAreErrors(t *testing.T) {
	room, u := roomWith(t, "alice")
	if err := room.Join(u["alice"]); !errors.Is(err, mediator.ErrAlreadyMember) {
		t.Fatalf("err = %v", err)
	}
	if err := room.Join(mediator.NewUser("alice", room)); !errors.Is(err, mediator.ErrAlreadyMember) {
		t.Fatalf("err = %v", err)
	}
	if err := room.Leave(u["alice"]); err != nil {
		t.Fatal(err)
	}
	if err := room.Leave(u["alice"]); !errors.Is(err, mediator.ErrNotMember) {
		t.Fatalf("err = %v", err)
	}
}

func TestOutsiderCannotSendOrBeMessaged(t *testing.T) {
	room, u := roomWith(t, "alice")
	mallory := mediator.NewUser("mallory", room)
	if _, err := mallory.Send("spam"); !errors.Is(err, mediator.ErrNotMember) {
		t.Fatalf("err = %v", err)
	}
	if err := mallory.SendTo("alice", "spam"); !errors.Is(err, mediator.ErrNotMember) {
		t.Fatalf("err = %v", err)
	}
	if err := u["alice"].SendTo("mallory", "hello?"); !errors.Is(err, mediator.ErrNotMember) {
		t.Fatalf("err = %v", err)
	}
	if len(u["alice"].Received()) != 0 {
		t.Fatal("alice received spam")
	}
}

func TestImpostorCannotSpeakForAMember(t *testing.T) {
	room, u := roomWith(t, "alice", "bob")
	impostor := mediator.NewUser("alice", room)
	if _, err := impostor.Send("I am alice"); !errors.Is(err, mediator.ErrNotMember) {
		t.Fatalf("err = %v", err)
	}
	if err := room.Leave(impostor); !errors.Is(err, mediator.ErrNotMember) {
		t.Fatalf("err = %v", err)
	}
	if len(u["bob"].Received()) != 0 {
		t.Fatal("bob received the impostor's message")
	}
}

func TestDirectMessageToYourselfIsRejected(t *testing.T) {
	_, u := roomWith(t, "alice")
	if err := u["alice"].SendTo("alice", "note"); !errors.Is(err, mediator.ErrSelfMessage) {
		t.Fatalf("err = %v", err)
	}
}

func TestLeftUserKeepsHistoryAndRejoinsAtTheEnd(t *testing.T) {
	room, u := roomWith(t, "alice", "bob", "carol")
	u["bob"].Send("one")
	room.Leave(u["alice"])
	u["bob"].Send("two")
	room.Join(u["alice"])
	if got := room.Members(); !reflect.DeepEqual(got, []string{"bob", "carol", "alice"}) {
		t.Fatalf("members = %v", got)
	}
	u["bob"].Send("three")
	if got := u["alice"].Received(); !reflect.DeepEqual(got, []string{"bob: one", "bob: three"}) {
		t.Fatalf("alice got %v", got)
	}
}

func TestReceivedReturnsACopy(t *testing.T) {
	_, u := roomWith(t, "alice", "bob")
	u["alice"].Send("x")
	u["bob"].Received()[0] = "tampered"
	if got := u["bob"].Received(); got[0] != "alice: x" {
		t.Fatalf("got %v", got)
	}
}

// echoRoom is another mediator: User depends only on the ChatMediator
// interface, so swapping the room needs no change to User.
type echoRoom struct{ sent []string }

func (e *echoRoom) Broadcast(sender *mediator.User, text string) (int, error) {
	e.sent = append(e.sent, sender.Name()+":"+text)
	return 0, nil
}

func (e *echoRoom) Direct(*mediator.User, string, string) error { return nil }

func TestUserDependsOnlyOnTheMediatorInterface(t *testing.T) {
	room := &echoRoom{}
	if _, err := mediator.NewUser("alice", room).Send("hi"); err != nil || !reflect.DeepEqual(room.sent, []string{"alice:hi"}) {
		t.Fatalf("sent = %v, %v", room.sent, err)
	}
}

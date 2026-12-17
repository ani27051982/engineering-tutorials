// Package mediator shows the Mediator pattern: users talk to a chat room,
// never to each other.
//
//   - ChatMediator is what a User may ask of its room.
//   - ChatRoom is the concrete mediator: it owns membership and decides who
//     receives what.
//   - User is a colleague: it knows its name, its mediator and its inbox, and
//     holds no reference to any other user.
//
// Behaviour matches fixtures/regression/mediator.json. Not safe for
// concurrent use; a real chat server would guard ChatRoom with a mutex.
//
// Author: Animesh Kumar Dubey
package mediator

import (
	"errors"
	"fmt"
)

var (
	// ErrNotMember is returned when the sender or recipient is not in the room.
	ErrNotMember = errors.New("mediator: not a member of the room")
	// ErrAlreadyMember is returned when a user with that name already joined.
	ErrAlreadyMember = errors.New("mediator: already a member of the room")
	// ErrSelfMessage is returned for a direct message to yourself.
	ErrSelfMessage = errors.New("mediator: cannot send a direct message to yourself")
)

// ChatMediator is the mediator interface the users depend on.
type ChatMediator interface {
	// Broadcast delivers text to every other member and returns how many received it.
	Broadcast(sender *User, text string) (int, error)
	// Direct delivers text to one member, identified by name.
	Direct(sender *User, recipientName, text string) error
}

// User is a chat participant. It only talks to its mediator.
type User struct {
	name  string
	room  ChatMediator
	inbox []string
}

// NewUser creates a user bound to room. Joining is a separate step.
func NewUser(name string, room ChatMediator) *User {
	return &User{name: name, room: room}
}

// Name returns the user's name.
func (u *User) Name() string { return u.name }

// Send broadcasts text through the room.
func (u *User) Send(text string) (int, error) { return u.room.Broadcast(u, text) }

// SendTo sends text to one member, named rather than referenced.
func (u *User) SendTo(recipientName, text string) error {
	return u.room.Direct(u, recipientName, text)
}

// Receive is called by the room to deliver a message. Not for other users.
func (u *User) Receive(message string) { u.inbox = append(u.inbox, message) }

// Received returns a copy of every message delivered so far, oldest first.
func (u *User) Received() []string { return append([]string{}, u.inbox...) }

// ChatRoom is the concrete mediator. Members are kept in join order, which is
// also delivery order; the zero value is an empty room.
type ChatRoom struct {
	members []*User
}

// NewChatRoom returns an empty room.
func NewChatRoom() *ChatRoom { return &ChatRoom{} }

func (r *ChatRoom) indexOf(name string) int {
	for i, m := range r.members {
		if m.name == name {
			return i
		}
	}
	return -1
}

// isMember compares identity, not just the name: an outsider who shares a
// member's name must not be able to speak for that member.
func (r *ChatRoom) isMember(u *User) bool {
	i := r.indexOf(u.name)
	return i >= 0 && r.members[i] == u
}

// Join adds u, or returns ErrAlreadyMember if a member has that name.
func (r *ChatRoom) Join(u *User) error {
	if r.indexOf(u.name) >= 0 {
		return fmt.Errorf("%w: %s", ErrAlreadyMember, u.name)
	}
	r.members = append(r.members, u)
	return nil
}

// Leave removes u; it keeps the messages it already received.
func (r *ChatRoom) Leave(u *User) error {
	if !r.isMember(u) {
		return fmt.Errorf("%w: %s", ErrNotMember, u.name)
	}
	i := r.indexOf(u.name)
	// Build a new slice instead of shifting in place, so a Broadcast that is
	// iterating the old slice is never disturbed.
	r.members = append(append([]*User{}, r.members[:i]...), r.members[i+1:]...)
	return nil
}

// Members returns member names in join order.
func (r *ChatRoom) Members() []string {
	names := make([]string, len(r.members))
	for i, m := range r.members {
		names[i] = m.name
	}
	return names
}

// Broadcast delivers "<sender>: <text>" to every member except the sender.
func (r *ChatRoom) Broadcast(sender *User, text string) (int, error) {
	if !r.isMember(sender) {
		return 0, fmt.Errorf("%w: %s", ErrNotMember, sender.name)
	}
	delivered := 0
	for _, m := range r.members {
		if m != sender {
			m.Receive(sender.name + ": " + text)
			delivered++
		}
	}
	return delivered, nil
}

// Direct delivers "<sender> (direct): <text>" to recipientName only.
func (r *ChatRoom) Direct(sender *User, recipientName, text string) error {
	if !r.isMember(sender) {
		return fmt.Errorf("%w: %s", ErrNotMember, sender.name)
	}
	i := r.indexOf(recipientName)
	if i < 0 {
		return fmt.Errorf("%w: %s", ErrNotMember, recipientName)
	}
	recipient := r.members[i]
	if recipient == sender {
		return ErrSelfMessage
	}
	recipient.Receive(sender.name + " (direct): " + text)
	return nil
}

# Mediator (Go)

**What it is.** Objects talk through one coordinator instead of to each
other. Users in a chat never hold references to other users: they send to
the `ChatRoom`, and the room decides who receives what.

Behaviour matches `fixtures/regression/mediator.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

* `ChatMediator` is the interface a `User` depends on (`Broadcast`, `Direct`);
  `ChatRoom` implements it. A test swaps in another mediator without
  changing `User`.
* `Join` / `Leave` manage membership (`ErrAlreadyMember`, `ErrNotMember`).
* `u.Send(text)` delivers `"alice: text"` to every other member in join order
  and returns the count; `u.SendTo("bob", text)` delivers
  `"alice (direct): text"` to bob only.
* The room rejects senders that are not members (by pointer identity, so a
  second `NewUser("alice", room)` cannot speak for the real one), messages to
  absent users and to yourself (`ErrSelfMessage`).
* A user who leaves keeps its inbox; a user who rejoins goes to the end of
  the delivery order. `Leave` builds a new slice, so a broadcast walking the
  old one is never disturbed.

## When to use it

* Many-to-many interaction: chat, UI widgets that enable each other, game
  entities, air-traffic control.
* Interaction rules should live in one place.

## Trade-offs

* Pro: n links to the mediator instead of n² links; rules change in one type.
* Con: the mediator can grow into a god object and a hot spot for changes.
* Not safe for concurrent use; a real chat server guards `ChatRoom` with a
  `sync.Mutex` and delivers through channels.
* Observer is the close cousin: an event bus broadcasts but has no rules about
  who may talk to whom.

## API

```go
var ErrNotMember, ErrAlreadyMember, ErrSelfMessage error
type ChatMediator interface {
    Broadcast(sender *User, text string) (int, error)
    Direct(sender *User, recipientName, text string) error
}
func NewChatRoom() *ChatRoom  // Join, Leave, Members, Broadcast, Direct
func NewUser(name string, room ChatMediator) *User
func (u *User) Name() string
func (u *User) Send(text string) (int, error)
func (u *User) SendTo(recipientName, text string) error
func (u *User) Receive(message string)   // called by the room
func (u *User) Received() []string       // copy
```

## Usage

```go
room := mediator.NewChatRoom()
alice, bob := mediator.NewUser("alice", room), mediator.NewUser("bob", room)
room.Join(alice)
room.Join(bob)
alice.Send("hi")           // bob.Received() == ["alice: hi"]
bob.SendTo("alice", "hey") // alice.Received() == ["bob (direct): hey"]
```

## Common mistakes

* Letting users keep pointers to each other "just this once".
* Echoing a broadcast back to its sender.
* Checking membership by name only, so an impostor can speak for a member.
* Removing from the members slice in place while a broadcast ranges over it.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./behavioral/mediator/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.

# Mediator

**Let objects talk through one coordinator instead of to each other.**
Users in a chat never hold references to other users: they send to the
`ChatRoom`, and the room decides who receives what.

Behaviour matches `fixtures/regression/mediator.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

| Role | Class |
|---|---|
| Mediator interface | `ChatMediator` (Protocol): `broadcast`, `direct` |
| Concrete mediator | `ChatRoom` |
| Colleague | `User(name, room)` |

- `room.join(user)` / `room.leave(user)` manage membership; joining twice or
  leaving when not a member raises `MembershipError` (a `LookupError`).
- `user.send(text)` asks the room to broadcast `"alice: text"` to every other
  member in join order and returns how many received it.
- `user.send_to("bob", text)` names the recipient instead of referencing it;
  the room delivers `"alice (direct): text"` to bob only.
- The room rejects senders that are not members (compared by identity, so a
  second `User("alice")` cannot speak for the real one), direct messages to
  absent users, and direct messages to yourself (`ValueError`).
- A user who leaves keeps its inbox; a user who rejoins goes to the end of
  the delivery order.

## When to use it

- Many objects interact in many-to-many ways (chat, form widgets that
  enable each other, air-traffic control).
- You want to change interaction rules in one place.

## Trade-offs

| Pro | Con |
|---|---|
| Colleagues are decoupled: n links to the mediator instead of n² links | The mediator can grow into a god object holding all the logic |
| Interaction rules live in one class | A single point of failure and a hot spot for changes |
| Colleagues are easy to reuse and test alone | Indirection makes the message flow less obvious |

Observer is the close cousin: an event bus broadcasts to subscribers but has
no rules about who may talk to whom. A mediator owns those rules.

## API

| Member | Meaning |
|---|---|
| `ChatRoom()` | `join(user)`, `leave(user)`, `members() -> list[str]` |
| `ChatRoom.broadcast(sender, text) -> int` | recipients count |
| `ChatRoom.direct(sender, recipient_name, text) -> None` | one recipient |
| `User(name, room)` | `send(text) -> int`, `send_to(name, text)`, `received() -> list[str]` (copy) |
| `User.receive(message)` | called by the room only |

## Usage

```python
from behavioral.mediator import ChatRoom, User

room = ChatRoom()
alice, bob = User("alice", room), User("bob", room)
room.join(alice)
room.join(bob)
alice.send("hi")             # bob: ["alice: hi"]
bob.send_to("alice", "hey")  # alice: ["bob (direct): hey"]
```

## Common mistakes

- Letting colleagues keep references to each other "just for this one case",
  which brings back the coupling the mediator removed.
- Echoing a broadcast back to its sender.
- Checking membership by name only, so an impostor can speak for a member.
- Iterating the live member list while a delivery makes someone leave.

## How to run

The `main()` at the end of [chat_room.py](chat_room.py) is a runnable demo
(users broadcast and send direct messages through a room, join and leave); run
it from the language folder:

```bash
cd designpatterns/python
python3 -m behavioral.mediator.chat_room
```

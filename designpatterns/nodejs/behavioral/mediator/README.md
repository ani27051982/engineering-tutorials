# Mediator (Node.js)

**What it is.** Objects talk through one coordinator instead of to each
other. Users in a chat never hold references to other users: they send to
the `ChatRoom`, and the room decides who receives what.

Behaviour matches `fixtures/regression/mediator.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

| Role | Code |
|---|---|
| Mediator interface | `ChatMediator` (JSDoc typedef): `broadcast`, `direct` |
| Concrete mediator | `ChatRoom` (members in a `Map`, join order) |
| Colleague | `User(name, room)` |

- `join(user)` / `leave(user)` manage membership; joining twice or leaving
  when not a member throws `MembershipError`.
- `user.send(text)` asks the room to deliver `"alice: text"` to every other
  member in join order, and returns how many received it.
- `user.sendTo('bob', text)` names the recipient; the room delivers
  `"alice (direct): text"` to bob only.
- The room rejects senders that are not members (by identity, so a second
  `new User('alice', room)` cannot speak for the real one), direct messages
  to absent users and to yourself (`RangeError`).
- A user who leaves keeps its inbox; a user who rejoins goes to the end of
  the delivery order.

## When to use it

- Many-to-many interaction between objects: chat, form widgets that enable
  each other, game entities, air-traffic control.
- Interaction rules should live in one place.

## Trade-offs

| Pro | Con |
|---|---|
| n links to the mediator instead of n² links between colleagues | The mediator can grow into a god object |
| Rules change in one class | One hot spot for changes and failures |
| Colleagues are easy to reuse and test | Message flow is less obvious |

Observer is the close cousin: an event bus broadcasts but has no rules about
who may talk to whom. A mediator owns those rules.

## API

| Member | Description |
|---|---|
| `new ChatRoom()` | `join(user)`, `leave(user)`, `members()` |
| `room.broadcast(sender, text)` | recipients count |
| `room.direct(sender, recipientName, text)` | `undefined` |
| `new User(name, room)` | `send(text)`, `sendTo(name, text)`, `received()` (copy) |
| `user.receive(message)` | called by the room only |

## Usage

```js
const room = new ChatRoom();
const alice = new User('alice', room);
const bob = new User('bob', room);
room.join(alice);
room.join(bob);
alice.send('hi');            // bob.received() -> ['alice: hi']
bob.sendTo('alice', 'hey');  // alice.received() -> ['bob (direct): hey']
```

## Common mistakes

- Letting colleagues keep references to each other "just this once".
- Echoing a broadcast back to its sender.
- Checking membership by name only, so an impostor can speak for a member.
- Walking the live member collection while a delivery makes someone leave.

## How to run

`chat-room.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node behavioral/mediator/chat-room.js
```

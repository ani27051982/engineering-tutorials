# Mediator

Package `behavioral.mediator` · tests: `tests/unit/behavioral/mediator/`, plus the integration and regression suites.

## How to run

`ChatRoom.java` has a `main` that runs this lesson on a small example and prints one line per step: users never hold references to each other; every message goes through the room, which broadcasts or routes it. Shows join, broadcast, a direct message, leaving, and the errors for a non-member recipient and a duplicate join.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=behavioral.mediator.ChatRoom
# or without make:
mvn -q compile && java -cp target/classes behavioral.mediator.ChatRoom
```

## Concept
Objects talk to one mediator instead of to each other. In this chat room a `User` holds only its name, its room and its own inbox; it never references another user. The `ChatRoom` keeps the membership list and delivers every message, so users can join and leave without anyone else changing. Behaviour matches `mediator.json` (contract: `designpatterns/contracts/gof2.md`).

| Role | Class |
|---|---|
| Mediator interface | `ChatMediator` (`broadcast`, `direct`) |
| Concrete mediator | `ChatRoom` |
| Colleague | `User` |

Rules: `broadcast` delivers `"<sender>: <text>"` to every other member in join order and returns how many received it (never the sender). `direct` delivers `"<sender> (direct): <text>"` to the named recipient only. Messages from users who are not members, direct messages to absent users and joining twice throw `MembershipException` (an `IllegalStateException`); a direct message to yourself throws `IllegalArgumentException`. A user keeps what it received after leaving, and a user who rejoins goes to the end of the delivery order.

## When to use it
- Many objects interact and the "who talks to whom" wiring has become a web (chat rooms, form widgets that enable each other, air-traffic control).
- The interaction rules should live in one place that can be changed or replaced.

## Trade-offs
| Pro | Con |
|---|---|
| Colleagues are decoupled; adding a user changes nobody else | The mediator can grow into a god object that knows everything |
| Membership and delivery rules live in one class | Every message goes through one object (one place to fail or to lock) |
| Colleagues are easy to test with a fake mediator | Behaviour is harder to see from a colleague alone |

## API
| Member | Meaning |
|---|---|
| `ChatMediator` | `int broadcast(User sender, String text)`, `void direct(User sender, String recipientName, String text)` |
| `ChatRoom` | `join(user)`, `leave(user)`, `members()` (names in join order), plus the mediator methods |
| `User(name, room)` | `name()`, `send(text)` returns the delivered count, `sendTo(recipientName, text)`, `received()` (copy), `receive(message)` (called by the room) |
| `MembershipException` | not a member, or already a member |

## Usage
```java
ChatRoom room = new ChatRoom();
User alice = new User("alice", room);
User bob = new User("bob", room);
room.join(alice);
room.join(bob);
alice.send("hi");            // 1
bob.sendTo("alice", "psst");
alice.received();            // [bob (direct): psst]
```

## Common mistakes
- Letting colleagues keep references to each other "for speed", which brings back the web the mediator removed.
- Echoing a broadcast to its sender.
- Checking membership by name only, so an outsider with a member's name can speak for them (`ChatRoom` compares identity).
- Iterating over the live member list while a `receive` makes someone leave.

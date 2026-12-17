# Mediator (Rust)

**Concept.** Objects talk to one mediator instead of to each other. In this
chat room a `User` knows only its name, its room and its own inbox; the
`ChatRoom` keeps the membership list and delivers every message, so users can
join and leave without anyone else changing.

Rules (`fixtures/regression/mediator.json`, contract in
`designpatterns/contracts/gof2.md`): `broadcast` delivers `"<sender>: <text>"`
to every other member in join order and returns how many received it (never
the sender, 0 when alone); `direct` delivers `"<sender> (direct): <text>"` to
the named recipient only. Errors: `ChatError::NotMember` (sender or recipient
not in the room, leaving when absent), `AlreadyMember` (joining twice, or a
second user with a member's name), `SelfMessage`. A user keeps its messages
after leaving and goes to the end of the order when it rejoins.

**When to use.** Many objects interact and the "who talks to whom" wiring has
become a web: chat rooms, form widgets that enable each other, traffic
control. The interaction rules should live in one replaceable place.

## Trade-offs

* Pro: colleagues are decoupled; membership and delivery rules live in one
  type; a user is easy to test against the room alone.
* Con: the mediator can grow into a god object; every message goes through it.
* Rust: users and room refer to each other, so this needs shared ownership.
  `ChatRoom` is a clonable handle (`Rc<RefCell<..>>`), a user holds a handle
  to its room, and the room holds only `Weak<User>`. That avoids an `Rc`
  cycle (dropping a user really frees it) and still lets the room check
  identity with `Rc::ptr_eq`, so an outsider with a member's name cannot
  speak for that member. `User::receive` is private to the module: only the
  room can deliver, and the compiler enforces it.

## API

| Item | Meaning |
|---|---|
| `ChatRoom::{new, join, leave, members, broadcast, direct}` | the mediator; `broadcast -> Result<usize, ChatError>`, `direct -> Result<(), ChatError>` |
| `User::new(name, &room) -> Rc<User>` | a colleague bound to a room |
| `User::{name, send, send_to, received}` | `send` returns the delivered count; `received` is a copy of the inbox |
| `ChatError::{NotMember(String), AlreadyMember(String), SelfMessage}` | errors |

## Usage

```rust
use designpatterns::behavioral::mediator::{ChatRoom, User};

let room = ChatRoom::new();
let alice = User::new("alice", &room);
let bob = User::new("bob", &room);
room.join(&alice).unwrap();
room.join(&bob).unwrap();
assert_eq!(alice.send("hi").unwrap(), 1);
bob.send_to("alice", "psst").unwrap();
assert_eq!(alice.received(), ["bob (direct): psst"]);
```

## Common mistakes

* Letting users keep references to each other "for speed", which rebuilds the web.
* Echoing a broadcast to its sender.
* Checking membership by name only, so an impostor can send as a member.
* Strong references in both directions (`Rc` cycle): users are never freed.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example behavioral_mediator
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.

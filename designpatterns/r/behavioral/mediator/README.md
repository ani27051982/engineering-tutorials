# Mediator (R)

**What it is.** Objects talk to one mediator instead of to each other. In this chat room a
`User` knows only its name, its room and its own inbox; the `ChatRoom` keeps the membership
list and delivers every message, so users can join and leave without anyone else changing.

**When to use it.** Many objects interact and the "who talks to whom" wiring has become a
web: chat rooms, form widgets that enable each other, traffic control. The interaction
rules should live in one replaceable place.

## Trade-offs

| Pros | Cons |
|---|---|
| Users are decoupled; adding one changes nobody else | The mediator can grow into a god object |
| Membership and delivery rules live in one class | Every message goes through one object |
| A user is easy to test with a fake room | Behaviour is harder to see from a user alone |

## Rules (match `fixtures/regression/mediator.json`)

* `broadcast` delivers `"<sender>: <text>"` to every other member in join order and returns
  how many received it (never the sender; 0 when alone).
* `direct` delivers `"<sender> (direct): <text>"` to the named member only.
* A sender or recipient who is not a member, joining twice and leaving when absent raise
  `membership_error`; a direct message to yourself raises `self_message_error`.
* Membership is checked by identity (`identical()` on R6 objects), not only by name, so an
  outsider with a member's name cannot speak for them.
* A user keeps what it received after leaving; rejoining puts it last.

## API

| Name | Purpose |
|---|---|
| `ChatRoom$new()`: `join(user)`, `leave(user)`, `members()`, `broadcast(sender, text)`, `direct(sender, recipient_name, text)` | Mediator |
| `User$new(name, room)`: field `name`, `send(text)`, `send_to(recipient_name, text)`, `received()`, `receive(message)` (called by the room) | Colleague |

## Usage

```r
room <- ChatRoom$new()
alice <- User$new("alice", room); bob <- User$new("bob", room)
room$join(alice); room$join(bob)
alice$send("hi")            # 1
bob$send_to("alice", "psst")
alice$received()            # "bob (direct): psst"
```

## Common mistakes

* Letting users keep references to each other, which rebuilds the web.
* Echoing a broadcast to its sender.
* Checking membership by name only.
* Walking the live member list while a `receive()` makes someone leave (deliver to a copy).

## How to run

`mediator.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript behavioral/mediator/mediator.R
```

# Contract: second group of Gang-of-Four lessons (`gof2`)

Four behavioral patterns, implemented in all six languages under
`designpatterns/<lang>/behavioral/<pattern>/`:

| Folder | Fixture | Example |
|---|---|---|
| `chainofresponsibility` | `fixtures/regression/chainofresponsibility.json` | expense approval: team lead → manager → director |
| `iterator` | `fixtures/regression/iterator.json` | playlist iterators and a lazily paged API |
| `mediator` | `fixtures/regression/mediator.json` | chat room that routes every message |
| `memento` | `fixtures/regression/memento.json` | editor snapshots with a bounded undo history |

The reference implementation is `tools/reference/designpatterns_gof2.py`
(`extend(files)`); run `python3 tools/generate_fixtures.py` after changing it.
When this contract and the generated fixture disagree, the fixture wins.

Names below are given in the "concept" form; each language uses its own casing
(`has_next` → `hasNext` in Java and Node.js, `HasNext` in Go). Where a
language cannot use a name, the table says so. Every fixture follows the repo
encoding: integers only (money in cents), `null` = the operation returns
nothing, `"error"` = the operation must fail.

---

## 1. `chainofresponsibility`: expense approval

**Scenario.** An expense claim in cents is passed along a chain of approvers.
Each approver either approves it (the amount is within its limit) or passes
it to its successor. Nobody in the chain knows who comes after its successor,
and the client only knows the head of the chain.

| Concept | Name | Notes |
|---|---|---|
| handler (abstract) | `Approver` | has a name, a limit, an optional successor |
| concrete handlers | `TeamLead`, `Manager`, `Director` | limits 100000, 500000, 2000000 cents |
| result | `ApprovalResult` | `approved_by` (string), `path` (list of strings) |
| marker for "nobody approved" | `REJECTED` = `"rejected"` | value of `approved_by` |
| link two handlers | `set_next(next)` returns `next` | so `a.set_next(b).set_next(c)` builds a→b→c. Rust: `with_next(next)` consumes and returns `self` (ownership); build inside-out |
| successor | `next_handler()` | `None`/`null`/`nil` at the end of the chain. Rust: `successor()`. |
| can this handler approve? | `can_approve(amount)` | `amount <= limit` (inclusive) |
| entry point | `approve(amount_cents)` → `ApprovalResult` | called on any handler; that handler is the start of the walk |
| default chain | `default_chain()` | `TeamLead → Manager → Director`, returns the head |

Rules:

* `approve` fails for a negative amount before any handler looks at it
  (Java `IllegalArgumentException`, Python `InvalidAmountError(ValueError)`,
  Node.js `InvalidAmountError extends RangeError`, Go `ErrNegativeAmount`,
  Rust `ApprovalError::NegativeAmount`, R condition class `invalid_amount_error`).
  Zero is a valid amount.
* Each handler appends its own name to `path`, then approves if
  `amount <= limit`; otherwise it forwards to its successor.
* If the last handler cannot approve, the result is
  `approved_by = "rejected"` and `path` lists every handler walked.
* A limit is inclusive: exactly 100000 is approved by `TeamLead`.

Fixture shape:

```json
{"limits": {"TeamLead": 100000, "Manager": 500000, "Director": 2000000},
 "order": ["TeamLead", "Manager", "Director"],
 "cases": [{"name": "...", "inputs": {"amount_cents": 100001},
            "expected": {"approved_by": "Manager", "path": ["TeamLead", "Manager"]}}]}
```

`expected` is `"error"` for a negative amount. Runners build `default_chain()`
and should also check `limits` and `order` against their constants.

---

## 2. `iterator`: playlist iterators and a paged API

**Scenario.** A `Playlist` of songs hands out iterators that walk it in
different ways without exposing its storage. A second source, a fake paged
web API, is walked with the same interface while fetching pages lazily.

| Concept | Name | Notes |
|---|---|---|
| element | `Song` | `title`, `genre` |
| iterator interface | `has_next()`, `next()` | Rust and R: `next_item()` (`next` is the std `Iterator` method in Rust and a reserved word in R) |
| collection | `Playlist` | `add(title, genre)`, `size()`, `iterator()`, `reverse_iterator()`, `genre_iterator(genre)` |
| forward iterator | `ForwardIterator` | over any list, first to last |
| reverse iterator | `ReverseIterator` | over any list, last to first |
| filtered iterator | `FilterIterator(source_iterator, predicate)` | wraps another iterator; yields matching items |
| one page of results | `SongPage` | `items` (list of `Song`), `has_more` (bool) |
| fake paged API | `PagedSongApi(songs, page_size)` | `fetch_page(index)`, `fetch_count()` |
| lazy paged iterator | `PaginatedIterator(api)` | fetches page `i` only when item `i * page_size` is needed |

Rules:

* `next()` on an exhausted iterator fails (Java `NoSuchElementException`,
  Python `IteratorExhaustedError(LookupError)`, Node.js
  `IteratorExhaustedError extends Error`, Go `ErrExhausted`, Rust
  `IteratorError::Exhausted`, R condition class `iterator_exhausted_error`)
  and does not change the iterator.
* `has_next()` never advances. Calling it any number of times returns the
  same answer and does not skip an element. `FilterIterator` looks ahead by
  one element and keeps it until `next()` returns it.
* Playlist iterators work on a snapshot of the songs taken when the iterator
  is created; adding a song later does not change an existing iterator.
* `PagedSongApi.fetch_page(i)` returns the songs
  `[i*k, (i+1)*k)` and `has_more = (i+1)*k < total`; every call adds one to
  `fetch_count()`. `page_size < 1` is an error at construction (Java
  `IllegalArgumentException`, Python `ValueError`, Node.js `RangeError`,
  Go `ErrInvalidPageSize`, Rust `IteratorError::InvalidPageSize`, R
  `invalid_page_size_error`).
* `PaginatedIterator` fetches nothing when it is created. It fetches the
  next page only when `has_next()`/`next()` needs an element that is not
  loaded yet, and never after a page said `has_more = false`. So an empty
  API costs one fetch (to learn it is empty) and four songs with page size
  two cost exactly two fetches.

Fixture shape: operation scripts on one iterator.

```json
{"name": "...", "songs": [{"title": "Blue Train", "genre": "jazz"}],
 "iterator": {"kind": "forward" | "reverse" | "genre" | "paged", "genre": "rock", "page_size": 2},
 "ops": [["has_next"], ["next"], ["drain"], ["fetches"]],
 "expected": [true, "Blue Train", ["..."], 1]}
```

* `has_next` → bool; `next` → the song's title or `"error"`;
  `drain` → titles of every remaining song (calls `next` until `has_next`
  is false); `fetches` → `fetch_count()` of the paged API (paged only).
* `forward` = `playlist.iterator()`, `reverse` = `playlist.reverse_iterator()`,
  `genre` = `playlist.genre_iterator(genre)`,
  `paged` = `PaginatedIterator(PagedSongApi(songs, page_size))`.

---

## 3. `mediator`: chat room

**Scenario.** Users talk only to the chat room. The room keeps the
membership list and delivers every message, so users never hold references
to each other and can join and leave freely.

| Concept | Name | Notes |
|---|---|---|
| mediator interface | `ChatMediator` | `broadcast(sender, text)`, `direct(sender, recipient_name, text)` (Java, Go, Node.js JSDoc typedef, Python Protocol; Rust and R use the concrete room) |
| concrete mediator | `ChatRoom` | `join(user)`, `leave(user)`, `broadcast`, `direct`, `members()` (names in join order) |
| colleague | `User(name, room)` | `name`, `send(text)`, `send_to(recipient_name, text)`, `received()` (copy of its log) and `receive(message)` (called by the room only) |

Rules:

* `join(user)` fails if a member with that name is already in the room.
* `leave(user)` fails if the user is not a member.
* `broadcast(sender, text)` fails if the sender is not a member. Otherwise it
  delivers `"<sender>: <text>"` to every other member, in join order, and
  returns how many members received it (0 when the sender is alone). It is
  never delivered back to the sender.
* `direct(sender, recipient_name, text)` fails if the sender is not a member,
  the recipient is not a member, or the recipient is the sender. Otherwise it
  delivers `"<sender> (direct): <text>"` to the recipient only and returns
  nothing.
* A user keeps the messages it received before leaving. A user who rejoins
  goes to the end of the delivery order.
* Errors: Java `MembershipException extends IllegalStateException`
  (and `IllegalArgumentException` for a message to yourself), Python
  `MembershipError(LookupError)` / `ValueError`, Node.js `MembershipError` /
  `RangeError`, Go `ErrNotMember`, `ErrAlreadyMember`, `ErrSelfMessage`,
  Rust `ChatError::{NotMember, AlreadyMember, SelfMessage}`, R condition
  classes `membership_error` / `self_message_error`.

Fixture shape:

```json
{"name": "...", "ops": [["join", "alice"], ["leave", "bob"], ["send", "alice", "hi"],
                        ["send_to", "alice", "bob", "psst"]],
 "expected": {"results": [null, "error", 0, "error"], "logs": {"alice": [], "bob": []}}}
```

* The runner creates one `User(name, room)` per distinct name the first time
  the name appears anywhere in an op, and reuses it afterwards.
* `join`/`leave` → `room.join(user)` / `room.leave(user)` (`null` or `"error"`);
  `send` → `user.send(text)` (count or `"error"`);
  `send_to` → `user.send_to(recipient, text)` (`null` or `"error"`).
* `expected.logs` has one entry per user created by the script:
  `user.received()` after the last op.

---

## 4. `memento`: editor snapshots

**Scenario.** A text `Editor` (the originator) can save its state as an
opaque `Snapshot` and restore it later. A `History` (the caretaker) keeps
snapshots on an undo stack of bounded size but cannot read or change them.

| Concept | Name | Notes |
|---|---|---|
| originator | `Editor` | `text()`, `cursor()`, `type(s)`, `move_to(pos)`, `backspace(n)`, `save()`, `restore(snapshot)` (Rust: `type_text`, since `type` is a keyword) |
| memento | `Snapshot` | opaque: no public way to read or change its text or cursor |
| caretaker | `History` | `History(max_size)`, `push(snapshot)`, `pop()`, `size()`, `is_empty()`. In the typed languages it is generic (`History<S>`), so it cannot know what a snapshot holds |

Rules:

* `type(s)` inserts `s` at the cursor and moves the cursor to the end of the
  inserted text. Positions count characters (fixtures are ASCII).
* `move_to(pos)` fails unless `0 <= pos <= len(text)`; the editor is unchanged.
* `backspace(n)` deletes up to `n` characters before the cursor (fewer if the
  cursor is closer to the start) and moves the cursor back; `n < 0` fails.
* `save()` returns a `Snapshot` of text and cursor. Later edits never change
  a snapshot.
* `restore(snapshot)` puts text and cursor back exactly. Restoring a
  snapshot taken from a different editor fails.
* `History(max_size)`: `max_size < 1` fails. `push` drops the **oldest**
  snapshot when the stack already holds `max_size`. `pop` returns the newest
  and removes it; `pop` on an empty history fails ("restoring with nothing
  saved is an error").
* Errors: Java `IllegalArgumentException` (bad position/count/size, foreign
  snapshot) and `IllegalStateException` (empty history); Python
  `ValueError` / `EmptyHistoryError(LookupError)`; Node.js `RangeError` /
  `EmptyHistoryError`; Go `ErrInvalidPosition`, `ErrNegativeCount`,
  `ErrForeignSnapshot`, `ErrEmptyHistory`, `ErrInvalidMaxSize`; Rust
  `MementoError::{InvalidPosition, NegativeCount, ForeignSnapshot,
  EmptyHistory, InvalidMaxSize}` (count is `usize`, so the negative case is
  the fixture runner's check); R condition classes
  `invalid_position_error`, `invalid_count_error`, `foreign_snapshot_error`,
  `empty_history_error`, `invalid_max_size_error`.

How each language keeps the snapshot opaque: Java nests `Snapshot` in
`Editor` with private fields; Go and Rust use unexported/private fields and a
generic caretaker; Python uses `__slots__`, name-mangled storage and a
`__setattr__` that refuses changes (a convention, as everything in Python);
Node.js keeps the state in a module-private `WeakMap`; R seals the state
behind a key that only the owning editor holds.

Fixture shape:

```json
{"name": "...", "max_history": 2,
 "ops": [["type", "a"], ["move", 0], ["backspace", 1], ["save"], ["undo"], ["text"], ["cursor"], ["history_size"]],
 "expected": [null, null, null, 1, null, "a", 1, 0]}
```

* `type`, `move`, `backspace` → `null` or `"error"`;
  `save` → `history.push(editor.save())`, then `history.size()`;
  `undo` → `editor.restore(history.pop())`, `null` or `"error"`;
  `text`, `cursor`, `history_size` → the current value.

---

## Integration tests (every language)

* chain + iterator: the chain's handlers, collected by following
  `next_handler()`, are walked with `ForwardIterator` and `FilterIterator`;
  the first handler the filter yields must be the one the chain picks.
* mediator + memento: a user composes a message in an `Editor`, undoes a
  typo through `History`, sends it through the `ChatRoom`; a draft that the
  room rejects is restored from its snapshot instead of being lost.
* memento + command: the existing command `CommandHistory`/`History` drives
  snapshot-based commands on the memento `Editor` (undo restores a snapshot,
  redo re-runs the command).

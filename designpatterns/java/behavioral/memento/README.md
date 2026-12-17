# Memento

Package `behavioral.memento` · tests: `tests/unit/behavioral/memento/`, plus the integration and regression suites.

## How to run

`Editor.java` has a `main` that runs this lesson on a small example and prints one line per step: the editor saves opaque snapshots of its text and cursor, a bounded `History` keeps the newest ones, and restoring brings back an exact earlier state. Shows the size bound dropping the oldest snapshot and the errors for an empty history and a snapshot from another editor.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=behavioral.memento.Editor
# or without make:
mvn -q compile && java -cp target/classes behavioral.memento.Editor
```

## Concept
Captures an object's state so it can be restored later, without exposing that state to anyone else. The `Editor` (originator) saves its text and cursor into an `Editor.Snapshot` (memento); `History<S>` (caretaker) keeps snapshots on a bounded undo stack. Behaviour matches `memento.json` (contract: `designpatterns/contracts/gof2.md`).

| Role | Class |
|---|---|
| Originator | `Editor` |
| Memento | `Editor.Snapshot` |
| Caretaker | `History<S>` |

Why the caretaker cannot read or change a snapshot: `Snapshot` is nested in `Editor`, its fields are `private final` and it has no accessors. The Java language lets the enclosing `Editor` read those private fields and nobody else. `History` is generic over `S`, so it does not even know the type it stores; it can only push and pop. A snapshot also remembers its editor, and restoring a snapshot taken from another editor fails.

Rules: `type(s)` inserts at the cursor; `moveTo(pos)` requires `0 <= pos <= length`; `backspace(n)` deletes up to `n` characters before the cursor (`n < 0` fails). `History(maxSize)` requires `maxSize >= 1`; `push` drops the **oldest** snapshot when full; `pop` on an empty history throws `IllegalStateException` (restoring with nothing saved is an error).

## When to use it
- Undo, checkpoints, "cancel" in a dialog, rollback of a failed multi-step change.
- The state is private and should stay private even while someone else stores it.

## Trade-offs
| Pro | Con |
|---|---|
| Undo without breaking encapsulation | Each snapshot holds a full copy: memory grows with document size and history depth |
| Restore is exact and simple, no inverse operation to get right | Mutable state inside a snapshot must be deep-copied |
| The caretaker works for any originator | A bounded history forgets the oldest states |

Compare with `behavioral.command`, which stores only the change (a delta) and must compute the inverse; the integration test `MementoDrivenByCommandTest` combines the two.

## API
| Member | Meaning |
|---|---|
| `Editor` | `text()`, `cursor()`, `type(s)`, `moveTo(pos)`, `backspace(n)`, `save()`, `restore(snapshot)` |
| `Editor.Snapshot` | opaque; only `toString()` ("Snapshot") is public |
| `History<S>(maxSize)` | `push(s)`, `pop()`, `size()`, `isEmpty()` |

## Usage
```java
Editor editor = new Editor();
History<Editor.Snapshot> history = new History<>(10);
editor.type("Hello");
history.push(editor.save());
editor.type(" World");
editor.restore(history.pop());
editor.text(); // "Hello"
```

## Common mistakes
- Giving the snapshot getters "just for the tests", which lets the caretaker depend on its contents.
- Storing a reference to mutable state instead of a copy, so later edits change the saved snapshot.
- Dropping the newest snapshot instead of the oldest when the history is full.
- Restoring without popping, so every undo returns to the same state.

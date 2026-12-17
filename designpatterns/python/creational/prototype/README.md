# Prototype

**Create new objects by cloning a configured example instead of building from scratch.**
`Document.clone()` returns a deep copy; `PrototypeRegistry` stores named
templates and hands out fresh clones.

## When to use

- Setting an object up is expensive or long-winded, and many objects start
  out nearly the same (report templates, game units, default configurations).
- You want to create objects whose class you do not know at the call site:
  "give me another one of these".

## Trade-offs

- Pro: cheap creation of pre-configured objects; templates are data, so they
  can be registered at run time.
- Con: deep copies cost time and memory proportional to the object graph.
- Con: objects holding resources (open files, sockets, locks) cannot be
  copied blindly; implement `__deepcopy__` for those.

## Shallow vs deep

```text
shallow copy:  original.tags ──► [ "finance" ] ◄── clone.tags      (shared!)
deep copy:     original.tags ──► [ "finance" ]
               clone.tags    ──► [ "finance" ]                      (independent)
```

`shallow_clone()` exists only to demonstrate the bug.

## API

| Member | Meaning |
|---|---|
| `Document(title, tags, sections, metadata)` | Dataclass with nested mutable parts; `Section(heading, paragraphs)` |
| `Document.clone()` | Independent deep copy |
| `PrototypeRegistry.register(name, doc)` | Stores a *clone* of `doc` |
| `PrototypeRegistry.create(name)` | Fresh clone; unknown -> `UnknownPrototypeError` (a `LookupError`) |
| `names()` | Registered names, sorted |

## Usage

```python
from creational.prototype import Document, PrototypeRegistry, Section

registry = PrototypeRegistry()
registry.register("report", Document("Report", tags=["finance"], sections=[Section("Summary")]))
mine = registry.create("report")
mine.tags.append("draft")
assert registry.create("report").tags == ["finance"]
```

## Common mistakes

- Using `copy.copy` (shallow) and then mutating a nested list: both objects change.
- Storing the caller's object in the registry instead of a clone, so later
  edits to that object silently change the template.
- Cloning objects that wrap OS resources.

## How to run

The `main()` at the end of [document.py](document.py) is a runnable demo (deep
clones are independent, shallow clones share state, and the registry); run it
from the language folder:

```bash
cd designpatterns/python
python3 -m creational.prototype.document
```

# Prototype (Rust)

**Concept.** Create new objects by copying a configured template instead of
building them from scratch. A `PrototypeRegistry` stores named templates and
hands out independent copies of a `Document` (title, tags, sections,
metadata and a shared `Style`).

**When to use.** Objects are expensive or fiddly to configure, and you need
many similar ones (document templates, game units, default configs).

## The Rust twist

`#[derive(Clone)]` on owned data (`String`, `Vec`, `BTreeMap`) is already a
deep copy. Shared ownership is the trap: cloning an `Rc<RefCell<Style>>`
copies the pointer, so the "copy" edits the original's style.
`Prototype::deep_clone` clones the value inside the `Rc` instead. The unit
tests show both behaviours side by side.

## Trade-offs

* Pro: cheap creation of pre-configured objects; the registry decouples
  callers from how templates are made.
* Con: every type with shared or external state needs a hand-written deep
  copy, and forgetting one field creates a subtle aliasing bug.

## API

| Item | Meaning |
|---|---|
| `trait Prototype { fn deep_clone(&self) -> Self }` | fully independent copy |
| `Document::new(title, font, size)`, `.with_section(..)`, `.with_tag(..)` | build a template |
| `Document::{font, set_font}` | read / write through the shared style |
| `PrototypeRegistry::<T>::{new, register, create, names}` | named templates; `create` returns a deep copy |

## Usage

```rust
use designpatterns::creational::prototype::{Document, Prototype, PrototypeRegistry};

let mut registry = PrototypeRegistry::new();
registry.register("memo", Document::new("Memo", "Sans", 11));
let copy = registry.create("memo").unwrap();
copy.set_font("Mono");                       // the template is unaffected
assert_eq!(registry.create("memo").unwrap().font(), "Sans");
```

## Common mistakes

* Using `.clone()` and assuming it is deep when the type holds `Rc`/`Arc`.
* Handing out the stored template itself, so callers can change it.
* Copying handles to external resources (files, sockets) as if they were data.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example creational_prototype
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.

# Flyweight (Rust)

**What it is.** Share the common, immutable part of many objects instead of
copying it into each one. A forest has many trees but few kinds: every oak
shares one `Rc<TreeType>` for `("Oak", "green", "rough")`, and each `Tree`
keeps only its `x`, `y` and that `Rc`.

## How it works

* *Intrinsic* state (the same for many objects) lives in the flyweight,
  `TreeType`. Its fields are private with getters only, and it is shared
  through `Rc`, which gives out no `&mut` while it is shared.
* *Extrinsic* state (unique per object) stays in the context value, `Tree`,
  or is passed in: `TreeType::draw(x, y)`.
* `TreeFactory::get_tree_type(name, color, texture)` returns a clone of the
  cached `Rc` for a known combination and creates one only for a new one. The
  key is a `(String, String, String)` tuple, so `("ab", "c", "d")` and
  `("a", "bc", "d")` stay different. A `RefCell` inside lets several forests
  share one `Rc<TreeFactory>`.
* `Forest` plants trees through the factory and reports the saving with
  `memory_estimate()`: with sharing each tree costs 16 bytes of coordinates
  plus an 8-byte `Rc` and each type is stored once; without sharing each tree
  carries its own copy of the type's data.

Five oaks: 5 × 24 + 13 = 133 bytes shared versus 5 × (16 + 13) = 145 bytes
copied. One oak alone costs *more* with the flyweight (37 vs 29): the pattern
pays off only through sharing.

## When to use it

* Very many objects, most of whose state repeats (map tiles, glyphs,
  particles, sprites, interned strings).
* The repeated state can be made immutable and separated from the rest.

## Trade-offs

* Pro: memory drops from objects × shared data to kinds × shared data.
* Pro: comparing types is `Rc::ptr_eq`.
* Con: code is split between intrinsic and extrinsic state.
* Con: `Rc` and `RefCell` are single-threaded; a factory shared across threads
  needs `Arc<TreeType>` and a `Mutex`. An unbounded cache never shrinks.

## API

| Item | Meaning |
|---|---|
| `TreeType` | `name()`, `color()`, `texture()`, `draw(x, y)`, `intrinsic_bytes()` |
| `TreeFactory::new()` | `get_tree_type(name, color, texture) -> Result<Rc<TreeType>, TreeTypeError>`, `type_count()`, `types()` (creation order) |
| `Tree` | `x()`, `y()`, `tree_type()`, `draw()` |
| `Forest::new()` / `Forest::with_factory(Rc<TreeFactory>)` | `plant_tree(x, y, name, color, texture)`, `tree_count()`, `type_count()`, `draw()`, `memory_estimate()`, `factory()` |
| `MemoryEstimate` | `with_flyweight`, `without_flyweight`, `saved` (`i64`) |
| `COORDINATE_BYTES`, `REFERENCE_BYTES` | 16 and 8 |
| `TreeTypeError::BlankField(field)` | a blank field; nothing is created or planted |

## Usage

```rust
use designpatterns::structural::flyweight::Forest;

let mut forest = Forest::new();
for x in 0..1000 {
    forest.plant_tree(x, 0, "Oak", "green", "rough")?;
}
assert_eq!(forest.type_count(), 1);
assert_eq!(forest.draw()[0], "Oak [green, rough] at (0, 0)");
assert_eq!(forest.memory_estimate().saved, 4987);
```

## Common mistakes

* Cloning the `TreeType` itself instead of the `Rc`: every tree owns a copy
  again.
* A cache key built with `format!("{name}{color}{texture}")`, which merges
  different types; or validating after caching, which leaves bad types behind.
* Storing position inside the flyweight, which defeats the sharing.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example structural_flyweight
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.

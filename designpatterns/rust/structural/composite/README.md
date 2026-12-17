# Composite (Rust)

**What it is.** Treat single objects and trees of objects through the same
interface. A `File` (leaf) and a `Directory` (composite) both implement the
`Node` trait: ask either for its `size()`, `file_count()`,
`find_by_extension(ext)` or `listing()`, and a directory answers by asking its
children.

## How it works

* Nodes live in `Rc`s. A directory owns its children as
  `RefCell<Vec<Rc<dyn Node>>>`, so `add(&self, child)` works through a shared
  handle and a caller may keep its own handle to a node it added.
* This is the *transparent* variant: `add` is on the trait, so callers need no
  downcast, and `File::add` returns `FsError::NotADirectory`.
* `Directory::add` keeps the structure a tree, and a failed add changes
  nothing. Checks, in order: `FsError::Cycle` (the child is the directory or
  one of its ancestors, found with `child.contains(self)`), `HasParent`,
  `DuplicateName`. Because it stays a tree, no `Rc` cycle can leak memory.
* `contains` compares *addresses* (`std::ptr::addr_eq`), not names and not fat
  pointers (two `&dyn Node` to one object may carry different vtables).
* The trait is *sealed* (a private supertrait holds the parent flag), because
  `add` relies on every node keeping the rules.
* `listing`, `find_by_extension` and `contains` are provided methods built on
  `children()`, which returns the children sorted by `str` order, that is code
  point order: `Build` < `README` < `app.bin`, the same in every language.

```text
project/ (2205 B)
  Build/ (2048 B)
    app.bin (2048 B)
  README (7 B)
  src/ (150 B)
    main.go (120 B)
    util.go (30 B)
```

## When to use it

* The data is a part-whole hierarchy: file systems, UI trees, menus,
  organisation charts, expression trees, bills of materials.
* Clients should not care whether they hold one item or a group.

## Trade-offs

* Pro: client code is uniform; recursive operations are one method each.
* Con: shared, mutable trees in Rust need `Rc<RefCell<..>>`, so the borrow
  rules move from compile time to run time. (An owned `enum Node { File, Dir }`
  is simpler when nobody needs a handle into the middle of the tree.)
* Con: the trait is as wide as the widest node (`add` on a file only fails).
* Con: rules such as "no cycles" must be enforced by hand.

## API

| Item | Meaning |
|---|---|
| `trait Node` | `name()`, `is_directory()`, `size() -> u64`, `file_count()`, `children()`, `add(Rc<dyn Node>)`, `has_parent()`, `contains(&dyn Node)`, `find_by_extension(ext)`, `listing()` |
| `File::new(name, size_bytes: u64)` | `Result<Rc<File>, FsError>` |
| `Directory::new(name)` | `Result<Rc<Directory>, FsError>` |
| `FsError` | `InvalidName`, `NotADirectory`, `Cycle`, `HasParent`, `DuplicateName` (each with the name) |

A name must be non-blank and without `/`; a size is a `u64`, so a negative
size cannot be written at all. The extension is the text after the last dot;
`.txt` and `Makefile` have none, and the match is case-sensitive.

## Usage

```rust
use designpatterns::structural::composite::{Directory, File, Node};

let root = Directory::new("root")?;
let docs = Directory::new("docs")?;
docs.add(File::new("a.txt", 40)?)?;
root.add(docs)?;
root.add(File::new("c.txt", 5)?)?;
assert_eq!(root.size(), 45);
assert_eq!(root.find_by_extension("txt"), ["root/c.txt", "root/docs/a.txt"]);
```

## Common mistakes

* Checking only "child is self": adding an ancestor still closes a cycle,
  `size()` overflows the stack, and the `Rc` cycle leaks.
* Comparing `&dyn Node` with `std::ptr::eq`, which also compares vtables.
* Matching with `name.contains(".txt")`, which finds `notes.txt.bak`.
* Holding a `borrow()` of the children while calling `add` on the same
  directory: `RefCell` panics at run time.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example structural_composite
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.

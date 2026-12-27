# Composite

**Treat single objects and trees of objects through the same interface.**
A `File` (leaf) and a `Directory` (composite) are both a `Node`: ask either
for its `size()`, `file_count()`, `find_by_extension(ext)` or `listing()`, and
a directory answers by asking its children.

## How it works

- `Node` is the component interface; `File` implements it directly and
  `Directory` implements it by recursing over its children.
- This is the *transparent* variant: `add()` is on `Node`, so callers need no
  type checks, and `File.add()` refuses at run time (`NotADirectoryError`).
- `Directory.add()` keeps the structure a tree, and a failed add changes
  nothing:
  1. a directory cannot contain itself, directly or through a descendant
     (`child.contains(self)` would close a cycle);
  2. a node has at most one parent;
  3. names are unique within a directory.
- Children are visited in ordinal name order (`Build` < `README` < `app.bin`),
  so listings and search results are deterministic.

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

- The data is a part-whole hierarchy: file systems, UI component trees, menus,
  organisation charts, expression trees, bills of materials.
- Clients should not care whether they hold one item or a group.

## Trade-offs

- Pro: client code is simple and uniform; new node kinds slot in.
- Pro: recursive operations (totals, searches, rendering) are one method each.
- Con: the interface is as wide as the widest node (`add` on a file only fails).
- Con: harder to restrict which children a composite may hold; rules such as
  "no cycles" must be enforced by hand.

## API

| Member | Meaning |
|---|---|
| `Node` | `name`, `is_directory()`, `size()`, `file_count()`, `find_by_extension(ext)`, `listing()`, `add(child)`, `has_parent()`, `contains(node)` |
| `File(name, size_bytes)` | leaf; blank name, `/` in the name or negative size -> `ValueError` |
| `Directory(name)` | composite; `children()` (sorted copy) |
| `TreeError` | a `ValueError`: cycle, second parent or duplicate name |

The extension of a name is the text after its last dot; `.txt` and
`Makefile` have none. Paths from `find_by_extension` start with the name of
the node you searched (`home/notes/todo.txt`).

## Usage

```python
from structural.composite import Directory, File

root, docs = Directory("root"), Directory("docs")
docs.add(File("a.txt", 40))
root.add(docs)
root.add(File("c.txt", 5))
assert root.size() == 45
assert root.find_by_extension("txt") == ["root/c.txt", "root/docs/a.txt"]
```

## Common mistakes

- Checking only `child is self`: `c.add(a)` where `a` is an ancestor still
  closes a cycle, and `size()` recurses until a `RecursionError`.
- Matching extensions with `".txt" in name`, which also finds `notes.txt.bak`.
- Returning the internal children list: callers can then bypass `add()` and
  its checks.
- Sorting with the locale (or case-insensitively): output then differs between
  machines and languages.

## How to run

The `main()` at the end of [filesystem.py](filesystem.py) is a runnable demo
(build a small tree, ask files and directories the same questions, and break
the rules); run it from the language folder:

```bash
cd designpatterns/python
python3 -m structural.composite.filesystem
```

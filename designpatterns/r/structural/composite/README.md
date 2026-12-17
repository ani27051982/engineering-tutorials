# Composite (R)

**What it is.** Treat single objects and trees of objects through the same interface. A
`File` (leaf) and a `Directory` (composite) are both a `Node`: ask either for its
`size()`, `file_count()`, `find_by_extension(ext)` or `listing()`, and a directory
answers by asking its children.

## How it works

* `Node` is the component class; `File` and `Directory` inherit from it.
* This is the *transparent* variant: `add()` is on `Node`, so callers need no type
  checks, and `File$add()` raises `not_a_directory_error`.
* `Directory$add()` keeps the structure a tree, and a failed add changes nothing; each
  rule raises `tree_error`: a directory cannot contain itself (directly or through a
  descendant, found with `child$contains(self)`), a node has at most one parent, and
  names are unique within a directory.
* R6 objects are references, so `contains()` compares with `identical()`, which is
  object identity for R6 objects, not equal names.
* A directory's listing is its own line plus every child's listing indented by two
  spaces; a search prefixes the children's paths with the directory's name. Only the
  public `Node` interface is used for the recursion.
* Children are ordered with `order(method = "radix")`, which ignores the locale:
  `Build` < `README` < `app.bin` on every machine and in every language.
* Sizes are doubles, because R integers overflow at 2^31 - 1 (about 2 GB).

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

* The data is a part-whole hierarchy: file systems, menus, organisation charts,
  expression trees, nested reports.
* Clients should not care whether they hold one item or a group.

## Trade-offs

| Pros | Cons |
|---|---|
| Uniform client code; recursive operations are one method each | The interface is as wide as the widest node (`add` on a file only fails) |
| New node kinds slot in | Rules such as "no cycles" must be enforced by hand |

## API

| Name | Purpose |
|---|---|
| `Node` | `name()`, `is_directory()`, `size()`, `file_count()`, `children()`, `find_by_extension(ext)`, `listing()`, `add(child)`, `has_parent()`, `contains(node)` |
| `File$new(name, size_bytes)` | Leaf; blank name, `/` in the name or a negative / fractional size → `invalid_node_error` |
| `Directory$new(name)` | Composite; `children()` returns a sorted list |

The extension of a name is the text after its last dot; `.txt` and `Makefile` have none,
and the match is case-sensitive. Search paths start with the name of the node searched:
`home/notes/todo.txt`.

## Usage

```r
root <- Directory$new("root")
docs <- Directory$new("docs")
docs$add(File$new("a.txt", 40))
root$add(docs)
root$add(File$new("c.txt", 5))
root$size()                    # 45
root$find_by_extension("txt")  # "root/c.txt" "root/docs/a.txt"
```

## Common mistakes

* Checking only `identical(child, self)`: adding an ancestor still closes a cycle and
  `size()` recurses until R stops with "evaluation nested too deeply".
* `paste0("dir/", character())` returns `"dir/"`, not `character()`: an empty subtree
  turns into a bogus match unless the code checks the length first.
* `grepl(".txt", name)`: the dot is a regex wildcard and the match is anywhere, so
  `notes.txt.bak` and `atxt` both match.
* `sort()` / `order()` without `method = "radix"`: the order follows the locale.

## How to run

`composite.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript structural/composite/composite.R
```

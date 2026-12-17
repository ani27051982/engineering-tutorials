# Composite

Package `structural.composite` · tests: `tests/unit/structural/composite/`, plus the integration and regression suites.

## How to run

`Directory.java` has a `main` that runs this lesson on a small example and prints one line per step: files and directories are treated alike through `Node`, so size, file count, search and listing recurse without the caller checking types. Also shows a leaf refusing children and a cycle being rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=structural.composite.Directory
# or without make:
mvn -q compile && java -cp target/classes structural.composite.Directory
```

## Concept
Treats single objects and trees of objects through one interface. A `File` (leaf) and a `Directory` (composite) are both a `Node`: ask either for `size()`, `fileCount()`, `findByExtension(ext)` or `listing()`, and a directory answers by asking its children. Behaviour matches `fixtures/regression/composite.json`.

## How it works
- `Node` is a sealed abstract class (`permits File, Directory`); the recursion lives in the overridden methods.
- Transparent variant: `add()` is declared on `Node`, so callers need no casts; `File.add()` throws `UnsupportedOperationException`.
- `Directory.add()` keeps the structure a tree; a failed add changes nothing:
  1. a directory cannot contain itself, directly or through a descendant (`child.contains(this)`);
  2. a node has at most one parent;
  3. names are unique within a directory.
- Children are visited in ordinal name order (`String.compareTo`): `Build < README < app.bin`.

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
- Part-whole hierarchies: file systems, UI component trees, menus, org charts, expression trees.
- Clients should not care whether they hold one item or a group.

## Trade-offs
| Pro | Con |
|---|---|
| Uniform, simple client code | The interface is as wide as the widest node (`add` on a file only throws) |
| Recursive totals, searches and rendering are one method each | Tree rules (no cycles, one parent) must be enforced by hand |
| New node kinds slot in | Deep trees mean deep recursion |

## API
| Member | Meaning |
|---|---|
| `Node` | `name()`, `isDirectory()`, `size()`, `fileCount()`, `findByExtension(ext)`, `listing()`, `add(child)`, `hasParent()`, `contains(node)` |
| `File(name, sizeBytes)` | leaf; blank name, `/` in the name or negative size: `IllegalArgumentException` |
| `Directory(name)` | composite; `children()` (sorted copy); `add` throws `IllegalStateException` for a cycle, a second parent or a duplicate name |

The extension is the text after the last dot (`.txt` and `Makefile` have none). Paths start with the name of the node searched: `home/notes/todo.txt`.

## Usage
```java
Directory root = new Directory("root");
Directory docs = new Directory("docs");
docs.add(new File("a.txt", 40));
root.add(docs);
root.add(new File("c.txt", 5));
root.size();                 // 45
root.findByExtension("txt"); // [root/c.txt, root/docs/a.txt]
```

## Common mistakes
- Checking only `child == this`: `c.add(a)` with `a` an ancestor still closes a cycle and `size()` overflows the stack.
- `name.contains(".txt")` for an extension test: it also matches `notes.txt.bak`.
- Returning the internal children list: callers then bypass `add()` and its checks.
- Sorting with a `Collator` or case-insensitively: output then differs between machines and languages.

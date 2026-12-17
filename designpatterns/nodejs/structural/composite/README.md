# Composite (Node.js)

**What it is.** Treat single objects and trees of objects through the same
interface. A `File` (leaf) and a `Directory` (composite) are both a `Node`:
ask either for its `size()`, `fileCount()`, `findByExtension(ext)` or
`listing()`, and a directory answers by asking its children.

## How it works

- `Node` is the component; `File` implements it directly and `Directory`
  implements it by recursing over its children.
- This is the *transparent* variant: `add()` is on `Node`, so callers need no
  type checks, and `File#add()` throws `NotADirectoryError` at run time.
- `Directory#add()` keeps the structure a tree, and a failed add changes
  nothing (`TreeError`):
  1. a directory cannot contain itself, directly or through a descendant
     (`child.contains(this)` would close a cycle);
  2. a node has at most one parent;
  3. names are unique within a directory.
- Children are visited in ordinal (code unit) name order, never
  `localeCompare`, so `Build` < `README` < `app.bin` on every machine.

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

- **Pro:** client code is simple and uniform; new node kinds slot in.
- **Pro:** recursive operations (totals, searches, rendering) are one method each.
- **Con:** the interface is as wide as the widest node (`add` on a file only throws).
- **Con:** rules such as "no cycles" must be enforced by hand.

## API

| Member | Description |
|---|---|
| `Node` | `name`, `isDirectory()`, `size()`, `fileCount()`, `findByExtension(ext)`, `listing()`, `add(child)`, `hasParent()`, `contains(node)` |
| `File(name, sizeBytes)` | leaf; blank name, `/` in the name or a negative or non-integer size → `InvalidNodeError` |
| `Directory(name)` | composite; `children()` returns a sorted copy |
| `NotADirectoryError`, `TreeError` | adding to a file; cycle, second parent or duplicate name |

The extension of a name is the text after its last dot; `.txt` and `Makefile`
have none. Paths from `findByExtension` start with the name of the node you
searched (`home/notes/todo.txt`).

## Usage

```js
import { Directory, File } from './file-system.js';

const root = new Directory('root');
const docs = new Directory('docs');
docs.add(new File('a.txt', 40));
root.add(docs);
root.add(new File('c.txt', 5));
root.size();                  // 45
root.findByExtension('txt');  // ['root/c.txt', 'root/docs/a.txt']
```

## Common mistakes

- Checking only `child === this`: adding an ancestor still closes a cycle and
  `size()` recurses until the stack overflows.
- Matching extensions with `name.includes('.txt')`, which also finds
  `notes.txt.bak`.
- Returning the internal children array: callers can then push into it and
  bypass the checks in `add()`.
- Sorting with `localeCompare`: output then differs between machines and from
  the other languages.

## How to run

`file-system.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node structural/composite/file-system.js
```

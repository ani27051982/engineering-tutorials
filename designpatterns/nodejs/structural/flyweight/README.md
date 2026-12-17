# Flyweight (Node.js)

**What it is.** Share the common, immutable part of many objects instead of
copying it into each one. A forest has many trees but few kinds: every oak
shares one `TreeType('Oak', 'green', 'rough')`, and each `Tree` keeps only its
`x`, `y` and a reference to that type.

## How it works

- *Intrinsic* state (the same for many objects) lives in the flyweight,
  `TreeType`. It is frozen (`Object.freeze`), because every tree of that kind
  sees it.
- *Extrinsic* state (unique per object) stays in the context object, `Tree`,
  or is passed in: `TreeType#draw(x, y)`.
- `TreeFactory#getTreeType(name, color, texture)` returns the cached type for a
  known combination and creates one only for a new one. The cache key is
  `JSON.stringify([name, color, texture])`, so `('ab', 'c', 'd')` and
  `('a', 'bc', 'd')` stay different.
- `Forest` plants trees through the factory and reports the saving with
  `memoryEstimate()`: with sharing each tree costs 16 bytes of coordinates plus
  an 8-byte reference and each type is stored once; without sharing each tree
  carries its own copy of the type's data.

Five oaks: 5 × 24 + 13 = 133 bytes shared versus 5 × (16 + 13) = 145 bytes
copied. One oak alone costs *more* with the flyweight (37 vs 29): the pattern
pays off only through sharing.

## When to use it

- Very many objects, most of whose state repeats (map tiles, glyphs in a text
  editor, particles, game sprites, interned strings).
- The repeated state can be made immutable and separated from the rest.

## Trade-offs

- **Pro:** memory drops from objects × shared data to kinds × shared data.
- **Pro:** comparing types is a cheap identity check (`a.type === b.type`).
- **Con:** code is split between intrinsic and extrinsic state; callers must
  pass the extrinsic part.
- **Con:** the factory cache is long-lived state; with few objects it costs
  more than it saves, and an unbounded cache never shrinks.

## API

| Member | Description |
|---|---|
| `TreeType(name, color, texture)` | frozen; `draw(x, y)`, `intrinsicBytes()` |
| `TreeFactory` | `getTreeType(name, color, texture)` (blank field → `InvalidTreeTypeError`, nothing cached), `typeCount()`, `types()` |
| `Tree(x, y, type)` | frozen; `draw()` |
| `Forest(factory?)` | `plantTree(x, y, name, color, texture)`, `treeCount()`, `typeCount()`, `draw()`, `memoryEstimate()`, `factory` |
| `memoryEstimate()` result | `{ withFlyweight, withoutFlyweight, saved }` |
| `COORDINATE_BYTES`, `REFERENCE_BYTES` | 16 and 8 |

## Usage

```js
import { Forest } from './forest.js';

const forest = new Forest();
for (let x = 0; x < 1000; x++) forest.plantTree(x, 0, 'Oak', 'green', 'rough');
forest.typeCount();             // 1
forest.draw()[0];               // 'Oak [green, rough] at (0, 0)'
forest.memoryEstimate().saved;  // 4987
```

## Common mistakes

- Calling `new TreeType(...)` directly instead of going through the factory:
  nothing is shared any more.
- A mutable flyweight: recolouring one oak recolours them all.
- Building the cache key with `name + color + texture`, which merges different
  types; or validating after caching, which leaves bad types behind.
- Storing extrinsic state (position) inside the flyweight, which defeats the
  sharing.

## How to run

`forest.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node structural/flyweight/forest.js
```

# Flyweight

Package `structural.flyweight` · tests: `tests/unit/structural/flyweight/`, plus the integration and regression suites.

## How to run

`Forest.java` has a `main` that runs this lesson on a small example and prints one line per step: thousands of trees share a handful of `TreeType` objects (name, color, texture), while each tree keeps only its own coordinates. Shows the sharing, drawing and the memory estimate, plus a blank field being rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=structural.flyweight.Forest
# or without make:
mvn -q compile && java -cp target/classes structural.flyweight.Forest
```

## Concept
Shares the common, immutable part of many objects instead of copying it into each one. A forest has many trees but few kinds: every oak shares one `TreeType("Oak", "green", "rough")`, and each `Tree` keeps only `x`, `y` and a reference to it. Behaviour matches `fixtures/regression/flyweight.json`.

## How it works
- Intrinsic state (shared) lives in the immutable `TreeType`; its constructor is package-private so only the factory creates one.
- Extrinsic state (per object) stays in the `Tree` record or is passed in: `TreeType.draw(x, y)`.
- `TreeFactory.getTreeType(name, color, texture)` returns the cached type or creates it once. The key is a private `record Key(name, color, texture)`, so `("ab", "c", "d")` and `("a", "bc", "d")` never collide. Fields are validated before the cache is touched.
- `Forest.memoryEstimate()` puts numbers on the saving: with sharing a tree costs 16 bytes of coordinates plus an 8-byte reference and each type is stored once; without it every tree carries its own copy of the type's data.

Five oaks: 5 x 24 + 13 = 133 bytes versus 5 x (16 + 13) = 145. A single oak costs more with the flyweight (37 vs 29): it pays off only through sharing.

## When to use it
- Very many objects whose state mostly repeats: map tiles, text glyphs, particles, sprites.
- The repeated state can be made immutable and separated from the rest. (`Integer.valueOf` and string interning are JDK flyweights.)

## Trade-offs
| Pro | Con |
|---|---|
| Memory drops from objects x data to kinds x data | State is split between intrinsic and extrinsic parts |
| Types compare by identity, cheaply | With few objects the reference and cache cost more than they save |
| Immutability makes sharing thread-safe to read | The cache never shrinks here (a real one may need eviction) |

## API
| Member | Meaning |
|---|---|
| `TreeType` | `name()`, `color()`, `texture()`, `draw(x, y)`, `intrinsicBytes()` |
| `TreeFactory` | `getTreeType(name, color, texture)` (blank field: `IllegalArgumentException`, nothing cached), `typeCount()`, `types()` |
| `Tree(x, y, type)` | record; `draw()` |
| `Forest()`, `Forest(factory)` | `plantTree(x, y, name, color, texture)`, `treeCount()`, `typeCount()`, `draw()`, `memoryEstimate()`, `factory()`; `COORDINATE_BYTES = 16`, `REFERENCE_BYTES = 8` |
| `MemoryEstimate` | record `(withFlyweight, withoutFlyweight)`, `saved()` |

## Usage
```java
Forest forest = new Forest();
for (int x = 0; x < 1000; x++) {
    forest.plantTree(x, 0, "Oak", "green", "rough");
}
forest.typeCount();              // 1
forest.memoryEstimate().saved(); // > 0
```

## Common mistakes
- Creating `TreeType`s outside the factory: nothing is shared any more.
- A mutable flyweight: recolouring one oak recolours all of them.
- A concatenated cache key (`name + color + texture`), which merges different types; or validating after caching, which leaves bad types behind.
- Storing position inside the flyweight, which defeats the sharing.

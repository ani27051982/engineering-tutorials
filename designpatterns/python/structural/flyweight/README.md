# Flyweight

**Share the common, immutable part of many objects instead of copying it into
each one.** A forest has many trees but few kinds: every oak shares one
`TreeType("Oak", "green", "rough")`, and each `Tree` keeps only its `x`, `y`
and a reference to that type.

## How it works

- *Intrinsic* state (the same for many objects) goes into the flyweight,
  `TreeType`. It is immutable (a frozen dataclass), because every tree of that
  kind sees it.
- *Extrinsic* state (unique per object) stays in the context object, `Tree`,
  or is passed in: `TreeType.draw(x, y)`.
- `TreeFactory.get_tree_type(name, color, texture)` returns the cached type
  for a known combination and creates one only for a new one. The cache key
  is a tuple, so `("ab", "c", "d")` and `("a", "bc", "d")` stay different.
- `Forest` plants trees through the factory and reports the saving with
  `memory_estimate()`: with sharing each tree costs 16 bytes of coordinates
  plus an 8-byte reference and each type is stored once; without sharing each
  tree carries its own copy of the type's data.

Five oaks: 5 x 24 + 13 = 133 bytes shared versus 5 x (16 + 13) = 145 bytes
copied. One oak alone costs *more* with the flyweight (37 vs 29): the pattern
pays off only through sharing.

## When to use it

- Very many objects, most of whose state repeats (map tiles, glyphs in a text
  editor, particles, game sprites, interned strings).
- The repeated state can be made immutable and separated from the rest.

## Trade-offs

- Pro: memory drops from objects x shared data to kinds x shared data.
- Pro: identity comparison of types becomes cheap (`a.type is b.type`).
- Con: code gets split between intrinsic and extrinsic state; callers must
  pass the extrinsic part.
- Con: a factory cache is global-ish state; with few objects it costs more
  than it saves. Unbounded caches never shrink.

## API

| Member | Meaning |
|---|---|
| `TreeType(name, color, texture)` | frozen; `draw(x, y)`, `intrinsic_bytes()` |
| `TreeFactory()` | `get_tree_type(name, color, texture)` (blank field -> `ValueError`, nothing cached), `type_count()`, `types()` |
| `Tree(x, y, type)` | frozen; `draw()` |
| `Forest(factory=None)` | `plant_tree(x, y, name, color, texture)`, `tree_count()`, `type_count()`, `draw()`, `memory_estimate()`, `factory` |
| `MemoryEstimate` | `with_flyweight`, `without_flyweight`, `saved` |
| `COORDINATE_BYTES`, `REFERENCE_BYTES` | 16 and 8 |

## Usage

```python
from structural.flyweight import Forest

forest = Forest()
for x in range(1000):
    forest.plant_tree(x, 0, "Oak", "green", "rough")
assert forest.type_count() == 1
assert forest.draw()[0] == "Oak [green, rough] at (0, 0)"
assert forest.memory_estimate().saved > 0
```

## Common mistakes

- Constructing `TreeType` directly instead of through the factory: nothing is
  shared any more.
- A mutable flyweight: recolouring one oak recolours them all.
- Building the cache key by concatenating fields, which merges different
  types; or validating after caching, which leaves bad types behind.
- Storing extrinsic state (position) inside the flyweight, which defeats the
  sharing.

## How to run

The `main()` at the end of [forest.py](forest.py) is a runnable demo (many
trees share a few `TreeType` objects; the memory estimate shows the saving);
run it from the language folder:

```bash
cd designpatterns/python
python3 -m structural.flyweight.forest
```

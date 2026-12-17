# Flyweight (R)

**What it is.** Share the common, immutable part of many objects instead of copying it
into each one. A forest has many trees but few kinds: every oak references one
`TreeType` for `("Oak", "green", "rough")`, and each `Tree` keeps only its `x`, `y` and
that reference.

## How it works

* *Intrinsic* state (the same for many objects) lives in the flyweight, `TreeType`. Its
  fields are private with getters only, so no tree can change them for the others.
* *Extrinsic* state (unique per object) stays in the context object, `Tree`, or is
  passed in: `TreeType$draw(x, y)`.
* `TreeFactory$get_tree_type(name, color, texture)` returns the cached R6 object for a
  known combination and creates one only for a new one. R6 objects are references, so
  every tree really shares that object. The cache is an environment keyed by a
  length-prefixed string (`"3:Oak|5:green|5:rough"`), so `("ab", "c", "d")` and
  `("a", "bc", "d")` stay different.
* `Forest` plants trees through the factory and reports the saving with
  `memory_estimate()`: with sharing each tree costs 16 bytes of coordinates plus an
  8-byte reference and each type is stored once; without sharing each tree carries its
  own copy of the type's data.

Five oaks: 5 × 24 + 13 = 133 bytes shared versus 5 × (16 + 13) = 145 bytes copied. One
oak alone costs *more* with the flyweight (37 vs 29): the pattern pays off only through
sharing.

## When to use it

* Very many objects, most of whose state repeats (map tiles, glyphs, sprites, factor
  levels: an R factor stores each label once and integer codes per element).
* The repeated state can be made immutable and separated from the rest.

## Trade-offs

| Pros | Cons |
|---|---|
| Memory drops from objects × shared data to kinds × shared data | Code is split between intrinsic and extrinsic state |
| Comparing types is `identical()` on one object | The cache is long-lived state; with few objects it costs more than it saves |

## API

| Name | Purpose |
|---|---|
| `TreeType` | `name()`, `color()`, `texture()`, `draw(x, y)`, `intrinsic_bytes()` |
| `TreeFactory$new()` | `get_tree_type(name, color, texture)` (blank field → `blank_field_error`, nothing cached), `type_count()`, `types()` |
| `Tree` | `x()`, `y()`, `type()`, `draw()` |
| `Forest$new(factory = NULL)` | `plant_tree(x, y, name, color, texture)`, `tree_count()`, `type_count()`, `draw()`, `memory_estimate()`, `factory()` |
| `memory_estimate()` | `list(with_flyweight, without_flyweight, saved)` |
| `COORDINATE_BYTES`, `REFERENCE_BYTES` | 16 and 8 |

## Usage

```r
forest <- Forest$new()
for (x in 0:999) forest$plant_tree(x, 0, "Oak", "green", "rough")
forest$type_count()              # 1
forest$draw()[[1]]               # "Oak [green, rough] at (0, 0)"
forest$memory_estimate()$saved   # 4987
```

## Common mistakes

* `TreeType$new(...)` outside the factory: nothing is shared any more.
* A cache key of `paste0(name, color, texture)`, which merges different types; or
  validating after caching, which leaves bad types behind.
* A cache environment as an R6 field *default*: it is created once and shared by every
  factory. Create it in `initialize()`.

## How to run

`flyweight.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript structural/flyweight/flyweight.R
```

# Prototype (R)

**What it is.** New objects are made by copying a configured "prototype" instead of
building them from scratch. `Document$copy()` returns a deep copy; a
`PrototypeRegistry` stores named templates and hands out fresh copies.

**When to use it.** Building an object is expensive or involves many steps, and you need
many similar objects (document templates, game units, default request settings).

## Trade-offs

| Pros | Cons |
|---|---|
| Cheap creation of pre-configured objects | Getting the copy depth right is subtle |
| Templates can be registered at run time | Copies of large graphs cost memory |
| No subclass per configuration | Cycles in object graphs need extra care |

**The R6 detail that matters.** R6 objects are references. `x$clone()` is shallow;
`x$clone(deep = TRUE)` clones R6 *fields*, but **not R6 objects stored inside a plain
list**, and not environments. `Document` keeps a list of `Section` objects and an
environment of metadata, so it implements `private$deep_clone()` for both. R6 reserves
the name `clone`, so the public method is `copy()`.

## API

| Function / method | Purpose |
|---|---|
| `Section$new(heading, paragraphs)`, `$add_paragraph(text)` | Nested mutable part |
| `Document$new(title, sections, tags)`, `$add_section(s)`, `$headings()` | Prototype class |
| `doc$copy()` | Deep copy sharing no mutable state |
| `PrototypeRegistry$new()`, `$register(name, proto)`, `$create(name)`, `$names()` | Template registry; unknown → `unknown_prototype_error` |

## Usage

```r
reg <- PrototypeRegistry$new()
tmpl <- Document$new("Weekly report", list(Section$new("Summary")))
reg$register("weekly", tmpl)
doc <- reg$create("weekly")
doc$sections[[1]]$add_paragraph("All green")   # template unchanged
```

## Common mistakes

* Using `clone()` (shallow) and then mutating nested objects: both copies change.
* Assuming `clone(deep = TRUE)` handles lists of R6 objects. It does not.
* Using an environment as an R6 field *default*: it is created once and shared by every
  instance. Create it in `initialize()`.

## How to run

`prototype.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript creational/prototype/prototype.R
```

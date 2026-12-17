# Visitor (Rust)

**Concept.** Add operations to a fixed set of types without editing those
types. A `ShoppingCart` holds `Book`, `Electronics` and `Food` items; tax,
shipping and weight are *visitors* that walk the cart.

Results match `fixtures/regression/visitor.json`.

## How it works

Every item implements `CartItem::accept(&self, visitor: &mut dyn CartVisitor)`,
which calls the visitor method for its own kind. That is *double dispatch*:
the item's type picks the method, the visitor's type picks the code.

```text
cart.accept(&mut tax)  ->  book.accept(tax)  ->  tax.visit_book(book)
                           food.accept(tax)  ->  tax.visit_food(food)
```

| Visitor | Book | Electronics | Food |
|---|---|---|---|
| `TaxVisitor` | 0 % | 18 % | 5 % |
| `ShippingVisitor` | 199 up to 500 g, else 399 | 499 + 100 per started kg | 25 per started 100 g, at least 150 |
| `WeightVisitor` | grams | grams | grams |

Tax is rounded half up **per item** with integer maths,
`(price * rate + 50) / 100`, and the total is the sum of the rounded item
taxes. `WeightVisitor` is the operation "added later": no item type changed.
Visitors take `&mut self` and keep their own results.

## When to use

* The set of element types is stable but new operations keep coming
  (reports, exports, validations over a syntax tree or a document).
* An operation needs different code per type and you want the compiler to
  reject a visitor that forgets a type.

## Trade-offs

* Pro: a new operation is one new type; related code (all tax rules) stays
  together.
* Pro: visitors accumulate state while walking (`per_item_cents`).
* Con: a new item kind means a new method on `CartVisitor` and on **every**
  visitor.
* Rust: the idiomatic alternative is one `enum Item { Book(..), .. }` and a
  `match` per operation, which is just as exhaustive and needs no `accept`;
  prefer it when the items are plain data in one crate. The trait form keeps
  items as separate types that other modules can hold as `Box<dyn CartItem>`.

## API

| Item | Meaning |
|---|---|
| `Book::new(name, price_cents, weight_grams)?` (also `Electronics`, `Food`) | validated, immutable items |
| `trait CartItem { name(), price_cents(), weight_grams(), accept(&mut dyn CartVisitor) }` | element interface |
| `trait CartVisitor { visit_book, visit_electronics, visit_food }` | visitor interface |
| `ShoppingCart::{new, add (chainable), items, accept}` | object structure, insertion order |
| `TaxVisitor`, `ShippingVisitor` (`Default`) | `per_item_cents()`, `total_cents()` |
| `WeightVisitor` (`Default`) | `total_grams()` |
| `create_item(kind, name, price, weight)? -> Box<dyn CartItem>` | `"book"`, `"electronics"`, `"food"` |
| `VisitorError::{InvalidItem, UnknownKind}`, `TAX_PERCENT` | errors, rates |

## Usage

```rust
use designpatterns::behavioral::visitor::*;

let mut cart = ShoppingCart::new();
cart.add(Box::new(Book::new("Dune", 1999, 400).unwrap()))
    .add(Box::new(Food::new("Coffee", 1250, 1000).unwrap()));
let mut tax = TaxVisitor::default();
cart.accept(&mut tax);
assert_eq!(tax.per_item_cents(), [0, 63]);
```

## Common mistakes

* `accept` calling the wrong `visit_*` method (copy-paste): every visitor then
  silently treats a food item as a book. The items here are written by one
  macro so the line exists once.
* Rounding the sum of exact taxes instead of each item's tax.
* Choosing Visitor when the item kinds change often; every new kind touches
  every visitor.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example behavioral_visitor
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.

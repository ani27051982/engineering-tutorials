# Visitor (R)

**What it is.** A way to add operations to a fixed set of classes without
editing those classes. A `ShoppingCart` holds `Book`, `Electronics` and
`Food` items; tax, shipping and weight are *visitors* that walk the cart.

Results match `fixtures/regression/visitor.json`.

## How it works

Every item has one method for the pattern, `accept(visitor)`, which calls the
visitor method for its own kind. That is *double dispatch*: the item's class
picks the method name, the visitor's class picks the code.

```text
cart$accept(tax)  ->  book$accept(tax)  ->  tax$visit_book(book)
                      food$accept(tax)  ->  tax$visit_food(food)
```

| Visitor | Book | Electronics | Food |
|---|---|---|---|
| `TaxVisitor` | 0 % | 18 % | 5 % |
| `ShippingVisitor` | 199 up to 500 g, else 399 | 499 + 100 per started kg | 25 per started 100 g, at least 150 |
| `WeightVisitor` | grams | grams | grams |

Tax is rounded half up **per item** with integer maths,
`(price * rate + 50) %/% 100` (R's `round()` is banker's rounding), and the
total is the sum of the rounded item taxes. `WeightVisitor` is the operation
"added later": no item class changed. Items are read-only (active bindings),
so nothing can change under a visitor.

## When to use it

* The set of element classes is stable but new operations keep coming
  (reports, exports, validations over a syntax tree or a document).
* An operation needs different code per class and you do not want
  `if (inherits(x, ...))` chains in every function.

## Trade-offs

| Pros | Cons |
|---|---|
| A new operation is one new class; all tax rules stay together | A new item kind needs a new method in **every** visitor |
| Visitors accumulate state while walking (`per_item_cents()`) | Visitors need the items' data to be public |

R note: S3 generics (`tax <- function(item) UseMethod("tax")`) give the same
per-class dispatch without `accept()`. The classic R6 form is shown because it
matches the other languages of the lesson.

## Public API

| Member | Meaning |
|---|---|
| `Book$new(name, price_cents, weight_grams)` (also `Electronics`, `Food`) | read-only items; bad values signal `invalid_item_error` |
| `item$accept(visitor)` | calls `visit_book` / `visit_electronics` / `visit_food` |
| `CartVisitor` | base class with the three abstract `visit_*` methods |
| `ShoppingCart$new()` | `$add(item)` (chainable), `$items()`, `$accept(visitor)` in insertion order |
| `TaxVisitor$new()`, `ShippingVisitor$new()` | `$per_item_cents()`, `$total_cents()` |
| `WeightVisitor$new()` | `$total_grams()` |
| `create_item(kind, name, price_cents, weight_grams)` | `"book"`, `"electronics"`, `"food"` |
| `TAX_PERCENT` | named vector of the rates |

## Usage

```r
source("load_all.R")
cart <- ShoppingCart$new()$add(Book$new("Dune", 1999, 400))$add(Food$new("Coffee", 1250, 1000))
tax <- TaxVisitor$new()
cart$accept(tax)
tax$per_item_cents()  # 0 63
tax$total_cents()     # 63
```

## Common mistakes

* `accept()` calling the wrong `visit_*` method (copy-paste): every visitor
  then silently treats a food item as a book.
* Rounding the sum of exact taxes instead of each item's tax, or using
  `round()`, which rounds 0.5 to 0.
* Integer literals (`10L`) for money: 32-bit integers overflow to `NA`.
* Choosing Visitor when the item kinds change often.

## How to run

`visitor.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript behavioral/visitor/visitor.R
```

# Visitor

**Add operations to a fixed set of classes without editing those classes.**
A `ShoppingCart` holds `Book`, `Electronics` and `Food` items; tax, shipping
and weight are *visitors* that walk the cart.

Results match `fixtures/regression/visitor.json`.

## How it works

Every item has one method for the pattern, `accept(visitor)`, which calls the
visitor method for its own kind. That is *double dispatch*: the item's type
picks the method name, the visitor's type picks the code.

```text
cart.accept(tax)  ->  book.accept(tax)  ->  tax.visit_book(book)
                      food.accept(tax)  ->  tax.visit_food(food)
```

| Visitor | Book | Electronics | Food |
|---|---|---|---|
| `TaxVisitor` | 0 % | 18 % | 5 % |
| `ShippingVisitor` | 199 up to 500 g, else 399 | 499 + 100 per started kg | 25 per started 100 g, at least 150 |
| `WeightVisitor` | grams | grams | grams |

Tax is rounded half up **per item** with integer maths,
`(price * rate + 50) // 100`, and the total is the sum of the rounded item
taxes. `WeightVisitor` is the operation "added later": no item class changed.

## When to use

- The set of element classes is stable but new operations keep coming
  (reports, exports, validations over an AST or a document tree).
- An operation needs different code per class and you do not want
  `isinstance` chains or to stuff every operation into the element classes.

## Trade-offs

- Pro: a new operation is one new class; related code (all tax rules) stays
  together instead of being spread over the elements.
- Pro: visitors can accumulate state while walking (`per_item_cents`).
- Con: a new element kind means a new method in **every** visitor.
- Con: visitors usually need the elements' data to be public.
- Python note: `functools.singledispatch` or `match item:` gives the same
  per-type dispatch without `accept`; the classic form is shown here because
  it also works in languages without those features.

## API

| Member | Meaning |
|---|---|
| `Book`, `Electronics`, `Food` `(name, price_cents, weight_grams)` | frozen items; empty name or negative number raises `InvalidItemError` |
| `item.accept(visitor)` | calls `visit_book` / `visit_electronics` / `visit_food` |
| `CartVisitor` | ABC with the three `visit_*` methods |
| `ShoppingCart()` | `add(item)` (chainable), `items()`, `accept(visitor)` in insertion order |
| `TaxVisitor()`, `ShippingVisitor()` | `per_item_cents()`, `total_cents()` |
| `WeightVisitor()` | `total_grams()` |
| `create_item(kind, name, price_cents, weight_grams)` | `"book"`, `"electronics"`, `"food"` |
| `TAX_PERCENT` | the rates by kind |

## Usage

```python
from behavioral.visitor import Book, Food, ShoppingCart, TaxVisitor

cart = ShoppingCart().add(Book("Dune", 1999, 400)).add(Food("Coffee", 1250, 1000))
tax = TaxVisitor()
cart.accept(tax)
assert tax.per_item_cents() == [0, 63] and tax.total_cents() == 63
```

## Common mistakes

- `accept` calling the wrong `visit_*` method (copy-paste): every visitor
  then silently treats a food item as a book.
- Rounding the sum of exact taxes instead of each item's tax.
- Putting the operation back into the elements "just this once", which is
  how the element classes grow a method per report.
- Forgetting that adding an element kind breaks every visitor; prefer this
  pattern only when the element kinds rarely change.

## How to run

The `main()` at the end of [cart.py](cart.py) is a runnable demo (three
visitors (tax, shipping, weight) walk one cart without changing the item
classes); run it from the language folder:

```bash
cd designpatterns/python
python3 -m behavioral.visitor.cart
```

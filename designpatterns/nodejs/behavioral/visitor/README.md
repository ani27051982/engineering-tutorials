# Visitor (Node.js)

**What it is.** A way to add operations to a fixed set of classes without
editing them. A `ShoppingCart` holds `Book`, `Electronics` and `Food` items;
tax, shipping and weight are visitors that walk the cart. Matches
`fixtures/regression/visitor.json`.

## How it works

Every item implements `accept(visitor)` by calling the visitor method for its
own kind: double dispatch (the item picks the method, the visitor object picks
the code).

```
cart.accept(tax) -> book.accept(tax) -> tax.visitBook(book)
                    food.accept(tax) -> tax.visitFood(food)
```

| Visitor | Book | Electronics | Food |
|---|---|---|---|
| `TaxVisitor` | 0 % | 18 % | 5 % |
| `ShippingVisitor` | 199 up to 500 g, else 399 | 499 + 100 per started kg | 25 per started 100 g, at least 150 |
| `WeightVisitor` | grams | grams | grams |

Tax is rounded half up per item, `Math.floor((price * rate + 50) / 100)`,
and the total is the sum of the rounded item taxes. `WeightVisitor` is the
operation "added later". The `CartVisitor` base class throws for a kind a
visitor forgot to handle, so a missing method fails loudly instead of
skipping items.

**When to use it.** The element classes are stable but new operations keep
coming (reports, exports, checks over an AST), and each operation needs
different code per class.

## Trade-offs

- **Pro:** a new operation is one new class; all tax rules stay together.
- **Pro:** visitors accumulate state while walking (`perItemCents()`).
- **Con:** a new item kind needs a new method in every visitor.
- **Con:** items must expose the data visitors read (here frozen public
  fields).
- JavaScript alternative: a `switch (item.constructor)` or a `Map` from class
  to function; the classic form keeps the dispatch inside the items.

## API

| Member | Description |
|---|---|
| `new Book(name, priceCents, weightGrams)`, `Electronics`, `Food` | frozen items; bad data throws `InvalidItemError` |
| `item.accept(visitor)` | calls `visitBook` / `visitElectronics` / `visitFood` |
| `CartVisitor` | base class with the three methods |
| `new ShoppingCart()` | `add(item)` (chainable), `items()`, `accept(visitor)` in insertion order |
| `TaxVisitor`, `ShippingVisitor` | `perItemCents()`, `totalCents()` |
| `WeightVisitor` | `totalGrams()` |
| `createItem(kind, name, priceCents, weightGrams)` | `'book'`, `'electronics'`, `'food'` |
| `TAX_PERCENT` | frozen rates by kind |

## Usage

```js
const cart = new ShoppingCart().add(new Book('Dune', 1999, 400)).add(new Food('Coffee', 1250, 1000));
const tax = new TaxVisitor();
cart.accept(tax);
tax.perItemCents(); // [0, 63]
tax.totalCents();   // 63
```

## Common mistakes

- `accept` calling the wrong visit method (copy-paste).
- Rounding the sum of exact taxes instead of each item's tax.
- Looking kinds up in a plain object (`KINDS[kind]`), so `'constructor'`
  passes as a kind; the factory uses a `Map`.
- Choosing Visitor when item kinds change often.

## How to run

`shopping-cart.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node behavioral/visitor/shopping-cart.js
```

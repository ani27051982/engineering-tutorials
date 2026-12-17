# Visitor

Package `behavioral.visitor` · tests: `tests/unit/behavioral/visitor/`, plus the integration and regression suites.

## How to run

`ShoppingCart.java` has a `main` that runs this lesson on a small example and prints one line per step: three operations (tax, shipping, weight) run over the same cart without adding a method to the item classes; double dispatch picks the right `visit` per item kind. Shows an empty cart and an invalid item.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=behavioral.visitor.ShoppingCart
# or without make:
mvn -q compile && java -cp target/classes behavioral.visitor.ShoppingCart
```

## Concept
Adds operations to a fixed set of classes without editing those classes. A `ShoppingCart` holds `Book`, `Electronics` and `Food` records; tax, shipping and weight are visitors (`CartVisitor`) that walk the cart. Behaviour matches `visitor.json`.

## How it works
Every item implements `accept(CartVisitor)` by calling the visitor method for its own kind. That is double dispatch: the item's type picks the method, the visitor object picks the code.
```
cart.accept(tax) -> book.accept(tax) -> tax.visitBook(book)
                    food.accept(tax) -> tax.visitFood(food)
```
| Visitor | Book | Electronics | Food |
|---|---|---|---|
| `TaxVisitor` | 0 % | 18 % | 5 % |
| `ShippingVisitor` | 199 up to 500 g, else 399 | 499 + 100 per started kg | 25 per started 100 g, at least 150 |
| `WeightVisitor` | grams | grams | grams |

Tax is rounded half up per item, `(price * rate + 50) / 100`, and the total is the sum of the rounded item taxes. `WeightVisitor` is the operation "added later": no item class changed. `CartItem` is a `sealed` interface, so the full list of kinds every visitor must handle is visible to the compiler.

## When to use it
- The set of element classes is stable but new operations keep coming (reports, exports, checks over an AST or a document tree).
- An operation needs different code per class and you want neither `instanceof` chains nor every operation inside the element classes.

## Trade-offs
| Pro | Con |
|---|---|
| A new operation is one new class; all tax rules stay together | A new element kind adds a method to every visitor |
| Visitors can accumulate state while walking (`perItemCents`) | Elements must expose the data visitors need |

Java 21 alternative: a `switch` with pattern matching over the sealed `CartItem` gives the same per-type dispatch without `accept`, and the compiler checks it is exhaustive. The classic form is shown because it works in every language of this repo.

## API
| Member | Meaning |
|---|---|
| `Book`, `Electronics`, `Food` `(name, priceCents, weightGrams)` | records; empty name or negative number: `InvalidItemException` |
| `CartItem.accept(visitor)` | calls `visitBook` / `visitElectronics` / `visitFood` |
| `CartVisitor` | the three `visit` methods |
| `ShoppingCart` | `add(item)` (chainable), `items()`, `accept(visitor)` in insertion order |
| `TaxVisitor`, `ShippingVisitor` | `perItemCents()`, `totalCents()`; `TaxVisitor.TAX_PERCENT` |
| `WeightVisitor` | `totalGrams()` |
| `CartItems.create(kind, name, priceCents, weightGrams)` | `book`, `electronics`, `food` |

## Usage
```java
ShoppingCart cart = new ShoppingCart().add(new Book("Dune", 1999, 400)).add(new Food("Coffee", 1250, 1000));
TaxVisitor tax = new TaxVisitor();
cart.accept(tax);
tax.perItemCents(); // [0, 63]
tax.totalCents();   // 63
```

## Common mistakes
- `accept` calling the wrong `visit` method (copy-paste): every visitor then treats a food item as a book.
- Rounding the sum of exact taxes instead of each item's tax.
- Moving "just this one" operation back into the element classes.
- Choosing Visitor when element kinds change often: each new kind touches every visitor.

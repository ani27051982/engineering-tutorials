# Visitor (Go)

**What it is.** A way to add operations to a fixed set of types without
editing those types. A `ShoppingCart` holds `Book`, `Electronics` and `Food`
items; tax, shipping and weight are *visitors* that walk the cart.

Results match `fixtures/regression/visitor.json`.

## How it works

Every item has one method for the pattern, `Accept(v CartVisitor)`, which
calls the visitor method for its own kind. That is *double dispatch*: the
item's type picks the method name, the visitor value picks the code.

```text
cart.Accept(tax)  ->  book.Accept(tax)  ->  tax.VisitBook(book)
                      food.Accept(tax)  ->  tax.VisitFood(food)
```

| Visitor | Book | Electronics | Food |
|---|---|---|---|
| `TaxVisitor` | 0 % | 18 % | 5 % |
| `ShippingVisitor` | 199 up to 500 g, else 399 | 499 + 100 per started kg | 25 per started 100 g, at least 150 |
| `WeightVisitor` | grams | grams | grams |

Tax is rounded half up **per item** with integer maths,
`(price*rate + 50) / 100`, and the total is the sum of the rounded item taxes.
`WeightVisitor` is the operation "added later": no item type changed.

Visitors keep their results in fields, so pass a pointer
(`&visitor.TaxVisitor{}`) or the results are lost.

## When to use it

* The set of element types is stable but new operations keep coming
  (reports, exports, validations over a syntax tree or a document).
* An operation needs different code per type and you want the compiler to
  tell you when a type is not handled.

## Trade-offs

* Pro: a new operation is one new type; related code (all tax rules) stays
  together instead of being spread over the elements.
* Pro: visitors can accumulate state while walking (`PerItemCents`).
* Con: a new element kind means a new method on `CartVisitor` and on
  **every** visitor.
* Go note: a type switch over `CartItem` does the same dispatch without
  `Accept`, but nothing warns you when a case is missing; with the interface,
  a visitor without `VisitFood` does not compile.

## API

```go
var ErrInvalidItem error
var TaxPercent map[string]int64            // book 0, electronics 18, food 5

type CartVisitor interface { VisitBook(Book); VisitElectronics(Electronics); VisitFood(Food) }
type CartItem interface { Name() string; PriceCents() int64; WeightGrams() int64; Accept(CartVisitor) }

func NewBook(name string, priceCents, weightGrams int64) (Book, error)        // also NewElectronics, NewFood
func CreateItem(kind, name string, priceCents, weightGrams int64) (CartItem, error)

type ShoppingCart struct{ /* ... */ }      // zero value is an empty cart
func (c *ShoppingCart) Add(it CartItem) *ShoppingCart
func (c *ShoppingCart) Items() []CartItem
func (c *ShoppingCart) Accept(v CartVisitor)

func (t *TaxVisitor) PerItemCents() []int64;  func (t *TaxVisitor) TotalCents() int64
func (s *ShippingVisitor) PerItemCents() []int64;  func (s *ShippingVisitor) TotalCents() int64
func (w *WeightVisitor) TotalGrams() int64
```

## Usage

```go
book, _ := visitor.NewBook("Dune", 1999, 400)
food, _ := visitor.NewFood("Coffee", 1250, 1000)
var cart visitor.ShoppingCart
cart.Add(book).Add(food)
tax := &visitor.TaxVisitor{}
cart.Accept(tax)
// tax.PerItemCents() == [0 63], tax.TotalCents() == 63
```

## Common mistakes

* `Accept` calling the wrong `Visit` method (copy-paste): every visitor then
  silently treats a food item as a book.
* Passing a visitor by value: the results accumulate in a copy.
* Rounding the sum of exact taxes instead of each item's tax.
* Choosing Visitor when the element kinds change often; every new kind
  touches every visitor.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./behavioral/visitor/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.

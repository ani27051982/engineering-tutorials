# Decorator (Go)

**What it is.** Objects that wrap another object with the same interface and
add behaviour on top. A `Beverage` is wrapped by add-ons (`WithMilk`,
`WithSugar`, `WithWhip`); each adds its price and name to the one inside.

**When to use it.** When features combine freely (milk + whip, whip twice) and
a subclass or a flag per combination would explode. Go's standard library does
the same with `io.Reader` (`bufio.NewReader(gzip.NewReader(f))`) and HTTP
middleware.

## Trade-offs

* Pro: combinations are built at run time; adding an add-on touches nothing else.
* Con: many small wrapped objects; the order of wrapping can matter (here it
  only changes the description order).
* Con: identity is lost: a wrapped espresso is not `== Espresso{}`.

## API

```go
type Beverage interface { Cost() int; Description() string }   // cents
type Espresso struct{}; type HouseBlend struct{}
func WithMilk(b Beverage) Beverage   // +50
func WithSugar(b Beverage) Beverage  // +20
func WithWhip(b Beverage) Beverage   // +70
func Order(base string, addons ...string) (Beverage, error) // menu keys; ErrUnknownItem
```

Prices match `fixtures/regression/decorator.json`: espresso 200, house blend
150, milk 50, sugar 20, whip 70.

## Usage

```go
b := decorator.WithWhip(decorator.WithMilk(decorator.Espresso{}))
fmt.Println(b.Description(), b.Cost()) // "Espresso, Milk, Whip" 320
```

## Common mistakes

* Using `float64` for money.
* A decorator that forgets to delegate to the wrapped object (breaks the chain).
* One type per add-on when they only differ in data; a single `addOn` struct
  with a name and a price is enough here.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./structural/decorator/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.

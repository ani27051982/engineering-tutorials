# Decorator (R)

**What it is.** Objects that wrap another object with the same interface and add
behaviour. Each coffee add-on (`Milk`, `Sugar`, `Whip`) wraps a `Beverage` and adds its
price and name, so `Whip$new(Milk$new(Espresso$new()))` costs 200 + 50 + 70 cents.

**When to use it.** You need many optional, combinable extras without one subclass per
combination, or you want to add behaviour (logging, caching, auth) around an object
without changing it.

## Trade-offs

| Pros | Cons |
|---|---|
| Any combination and order of add-ons | Many small objects; deep chains are harder to debug |
| Open/Closed: new add-on = new class | Order of wrapping can matter (it does for descriptions) |
| Wrappers are interchangeable with the wrapped object | Identity checks (`inherits(x, "Espresso")`) stop working once wrapped |

Prices are integer cents and match `fixtures/regression/decorator.json`.

## API

| Name | Purpose |
|---|---|
| `Beverage` | Interface: `cost()` (cents), `description()` |
| `Espresso` (200), `HouseBlend` (150), `BaseBeverage$new(name, price)` | Components |
| `Milk` (+50), `Sugar` (+20), `Whip` (+70), `AddonDecorator$new(inner, name, price)` | Decorators |
| `coffee_menu()` | Menu list: `bases`, `addons`, `names` |
| `order_coffee(base, addons, menu)` | Data-driven decoration; unknown key → `unknown_menu_item_error` |

## Usage

```r
drink <- order_coffee("house_blend", c("milk", "sugar", "whip"))
drink$cost()         # 290
drink$description()  # "House Blend, Milk, Sugar, Whip"
```

## Common mistakes

* A decorator that does not delegate to the inner object (the chain breaks).
* Using floating-point money. Keep cents as whole numbers.
* Subclassing for each combination (`EspressoWithMilk`), which is what Decorator avoids.

## How to run

`decorator.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript structural/decorator/decorator.R
```

# Decorator

Package `structural.decorator` · tests: `tests/unit/structural/decorator/`, plus the integration and regression suites.

## How to run

`CoffeeShop.java` has a `main` that runs this lesson on a small example and prints one line per step: add-ons wrap a base drink at run time, each layer adding its price and name; the same drink built by hand and from menu keys; an unknown menu key is rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=structural.decorator.CoffeeShop
# or without make:
mvn -q compile && java -cp target/classes structural.decorator.CoffeeShop
```

## Concept
Adds behaviour to an object by wrapping it in another object with the same interface. A `Beverage` (`Espresso` 200, `HouseBlend` 150 cents) is wrapped by add-ons (`Milk` 50, `Sugar` 20, `Whip` 70) that each add their price and name. Prices match `fixtures/regression/decorator.json`.

## When to use it
- Many optional, combinable features (n features would need 2^n subclasses).
- Adding responsibilities at run time (logging, caching, retries around a service call).

## Trade-offs
| Pro | Con |
|---|---|
| Combine features freely, in any order, any number of times | Many small objects; stack traces get deeper |
| Each decorator has one job | Identity checks break (`decorated != original`) |
| No subclass explosion | Order can matter for some decorators (not for prices) |

## API
| Member | Meaning |
|---|---|
| `Beverage` | `int costCents()`, `String description()` |
| `Espresso`, `HouseBlend` | base beverages, `PRICE_CENTS` constants |
| `AddonDecorator(inner, name, priceCents)` | base class: forwards and adds |
| `Milk`, `Sugar`, `Whip` | concrete decorators |
| `CoffeeShop.order(base, addons)` | builds from menu keys (`espresso`, `milk`, ...); unknown key: `IllegalArgumentException` |

Description format: base name, then each add-on, joined with `", "` (`"House Blend, Milk, Sugar, Whip"`).

## Usage
```java
Beverage drink = new Whip(new Milk(new Espresso()));
drink.costCents();   // 320
drink.description(); // "Espresso, Milk, Whip"
```

## Common mistakes
- Forgetting to delegate to the wrapped object (the inner price disappears).
- Using floating point for money.
- Making decorators depend on what they wrap (`if (inner instanceof Espresso)`), which breaks composability.

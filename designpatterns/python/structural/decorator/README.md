# Decorator

**Add behaviour to an object by wrapping it in another object with the same interface.**
A `Milk` wraps any `Beverage` and adds 50 cents and `", Milk"`. Wrappers stack:
`Whip(Sugar(Milk(HouseBlend())))`.

The menu (integer cents) matches `fixtures/regression/decorator.json`:
Espresso 200, House Blend 150, Milk +50, Sugar +20, Whip +70.

## When to use

- Features combine freely and a subclass per combination would explode
  (`EspressoWithMilkAndWhip`, `EspressoWithDoubleWhip`, ...).
- Behaviour should be added at run time, per object.

## Trade-offs

- Pro: any combination, any order, any repetition (double whip = two wrappers).
- Pro: each add-on is tiny and independent.
- Con: many small objects; debugging a deep stack of wrappers is harder.
- Con: code that checks `isinstance(drink, Espresso)` breaks once the
  espresso is wrapped. Program against `Beverage`.

Not to be confused with Python's `@decorator` syntax, which wraps *functions*
at definition time. The idea (wrap and extend) is related; the mechanism differs.

## API

| Member | Meaning |
|---|---|
| `Beverage` | ABC: `cost() -> int` (cents), `description() -> str` |
| `Espresso`, `HouseBlend` | Base drinks |
| `AddOn(inner)` | Base decorator; subclasses set `PRICE` and `NAME` |
| `Milk`, `Sugar`, `Whip` | Add-ons |
| `make_beverage(base, addons)` | Build from menu keys; unknown key -> `KeyError` |

## Usage

```python
from structural.decorator import Espresso, Milk, Whip

drink = Whip(Milk(Espresso()))
assert drink.cost() == 320
assert drink.description() == "Espresso, Milk, Whip"
```

## Common mistakes

- Using floats for money: `0.1 + 0.2 != 0.3`. Prices here are integer cents.
- Forgetting to delegate to the inner object, so the wrapped price is lost.
- Making decorators modify the wrapped object instead of returning a new
  total: the base espresso would then cost more for everyone.

## How to run

The `main()` at the end of [coffee.py](coffee.py) is a runnable demo (wrap
drinks in add-ons, stack the same add-on twice, and use the menu builder); run
it from the language folder:

```bash
cd designpatterns/python
python3 -m structural.decorator.coffee
```

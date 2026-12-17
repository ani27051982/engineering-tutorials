# Decorator (Node.js)

**What it is.** Objects that wrap another object with the same interface and
add behaviour before or after delegating. Here: `Milk`, `Sugar` and `Whip`
wrap a `Beverage` and add to its `cost()` and `description()`.

**When to use it.** Features combine freely (any add-ons, in any order, even
twice) and a subclass per combination would explode.

## Trade-offs

- **Pro:** combine behaviour at run time; each add-on is tiny.
- **Pro:** open/closed: a new add-on is a new class.
- **Con:** many small objects; debugging a deep wrapper chain is tedious.
- **Con:** identity checks break: `new Milk(espresso) !== espresso`.

Prices are integer cents and match `../../../fixtures/regression/decorator.json`
(the regression test also checks that the menu constants equal the fixture).

## API

| Member | Description |
|---|---|
| `Espresso`, `HouseBlend` | concrete components (200 and 150 cents) |
| `Milk`, `Sugar`, `Whip` | decorators (50, 20, 70 cents) |
| `beverage.cost()` | total cents |
| `beverage.description()` | e.g. `"Espresso, Milk, Whip"` |
| `makeBeverage(base, addons)` | build from menu keys; unknown → `UnknownMenuItemError` |

## Usage

```js
const drink = new Whip(new Milk(new Espresso()));
drink.cost();        // 320
drink.description(); // 'Espresso, Milk, Whip'
makeBeverage('house_blend', ['sugar', 'milk']).cost(); // 220
```

## Common mistakes

- Storing money as floating-point dollars.
- A decorator that forgets to delegate (it replaces instead of extending).
- Letting a decorator wrap something that is not a component (checked here
  with a `TypeError`).

## How to run

`coffee.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node structural/decorator/coffee.js
```

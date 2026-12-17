// Unit tests: structural/decorator
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  Espresso,
  HouseBlend,
  Milk,
  Sugar,
  Whip,
  Beverage,
  makeBeverage,
  UnknownMenuItemError,
} from '../../structural/decorator/coffee.js';

test('plain bases', () => {
  assert.equal(new Espresso().cost(), 200);
  assert.equal(new HouseBlend().description(), 'House Blend');
});

test('decorators add cost and description in wrapping order', () => {
  const drink = new Whip(new Milk(new Espresso()));
  assert.equal(drink.cost(), 320);
  assert.equal(drink.description(), 'Espresso, Milk, Whip');
  assert.ok(drink instanceof Beverage);
});

test('the same decorator can be applied twice', () => {
  const drink = new Sugar(new Sugar(new HouseBlend()));
  assert.equal(drink.cost(), 190);
  assert.equal(drink.description(), 'House Blend, Sugar, Sugar');
});

test('makeBeverage builds from menu keys', () => {
  const drink = makeBeverage('house_blend', ['milk', 'sugar', 'whip']);
  assert.equal(drink.cost(), 290);
  assert.equal(drink.description(), 'House Blend, Milk, Sugar, Whip');
});

test('unknown menu items are errors', () => {
  assert.throws(() => makeBeverage('latte'), UnknownMenuItemError);
  assert.throws(() => makeBeverage('espresso', ['caramel']), UnknownMenuItemError);
});

test('a decorator must wrap a beverage', () => {
  assert.throws(() => new Milk({}), TypeError);
});

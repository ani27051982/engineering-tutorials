// Regression: fixtures/regression/interpreter.json
// expected[i] is "error" when the input does not parse, otherwise
// {canonical, value} where value may be "error".
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import { parse, ExpressionError, ExpressionSyntaxError } from '../../behavioral/interpreter/expression.js';

const fixture = loadFixture('interpreter');

function run(source, variables) {
  let tree;
  try {
    tree = parse(source);
  } catch (err) {
    assert.ok(err instanceof ExpressionSyntaxError, String(err));
    return ERROR;
  }
  let value;
  try {
    value = tree.evaluate(variables);
  } catch (err) {
    assert.ok(err instanceof ExpressionError && !(err instanceof ExpressionSyntaxError), String(err));
    value = ERROR;
  }
  return { canonical: tree.toString(), value };
}

for (const c of fixture.cases) {
  test(`interpreter: ${c.name}`, () => {
    assert.deepEqual(c.inputs.map((source) => run(source, c.variables)), c.expected);
  });
}

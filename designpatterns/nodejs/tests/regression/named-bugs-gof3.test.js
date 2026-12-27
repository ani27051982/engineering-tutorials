// Regression: named tests for Template Method, Visitor and Interpreter bugs
// that are easy to reintroduce. Each test name says which bug it guards against.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CsvExporter, DataExporter, ExportError } from '../../behavioral/templatemethod/data-exporter.js';
import { Food, ShoppingCart, TaxVisitor } from '../../behavioral/visitor/shopping-cart.js';
import { ExpressionSyntaxError, evaluate, parse } from '../../behavioral/interpreter/expression.js';

test('bug: a CSV quote inside a value was not doubled, ending the field early', () => {
  assert.deepEqual(new CsvExporter(['q'], { includeHeader: false }).export([['5" disk']]).lines, ['"5"" disk"']);
});

test('bug: a row width mismatch was found inside the loop, after header and rows were written', () => {
  const calls = [];
  class SpyExporter extends DataExporter {
    headerLines() {
      calls.push('header');
      return ['h'];
    }

    formatRow(row) {
      calls.push('row');
      return row.join(',');
    }
  }
  assert.throws(() => new SpyExporter(['a', 'b']).export([['1', '2'], ['3']]), ExportError);
  assert.deepEqual(calls, []);
});

test('bug: tax was rounded on the total, so two 10-cent food items paid 1 cent instead of 2', () => {
  const tax = new TaxVisitor();
  new ShoppingCart().add(new Food('Gum', 10, 5)).add(new Food('Mint', 10, 5)).accept(tax);
  assert.equal(tax.totalCents(), 2);
});

test('bug: right recursion made subtraction right associative (10 - 3 - 2 gave 9)', () => {
  assert.equal(parse('10 - 3 - 2').toString(), '((10 - 3) - 2)');
  assert.equal(evaluate('10 - 3 - 2'), 5);
  assert.equal(evaluate('64 / 4 / 2'), 8);
});

test('bug: Math.floor division gave -4 for -7 / 2 instead of truncating to -3', () => {
  assert.equal(evaluate('-7 / 2'), -3);
  assert.equal(evaluate('7 / -2'), -3);
});

test('bug: deeply nested or very long input ended in a RangeError (call stack exceeded)', () => {
  for (const source of ['('.repeat(100_000) + '1' + ')'.repeat(100_000), '-'.repeat(100_000) + '1', '1' + '+1'.repeat(100_000)]) {
    assert.throws(() => evaluate(source), ExpressionSyntaxError);
  }
});

test('nesting and token limits are inclusive', () => {
  assert.equal(evaluate('('.repeat(100) + '1' + ')'.repeat(100)), 1);
  assert.equal(evaluate('-'.repeat(100) + '1'), 1);
  assert.equal(evaluate('1' + '+1'.repeat(499)), 500); // 999 tokens
  assert.equal(evaluate('(1)' + '+(1)'.repeat(149)), 150); // closed groups do not add up
  for (const source of [
    '('.repeat(101) + '1' + ')'.repeat(101),
    '-'.repeat(50) + '('.repeat(51) + '1' + ')'.repeat(51),
    '1' + '+1'.repeat(500),
  ]) {
    assert.throws(() => parse(source), ExpressionSyntaxError);
  }
  assert.equal(evaluate('0'.repeat(20) + '1'), 1); // leading zeros do not make a literal too large
});

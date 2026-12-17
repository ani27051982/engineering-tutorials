// Unit tests: behavioral/interpreter
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  tokenize,
  parse,
  evaluate,
  TokenKind,
  NumberLiteral,
  Variable,
  Negate,
  Add,
  Subtract,
  Multiply,
  Divide,
  ExpressionError,
  ExpressionSyntaxError,
  UnknownVariableError,
  DivisionByZeroError,
} from '../../behavioral/interpreter/expression.js';

test('tokenize kinds and whitespace', () => {
  assert.deepEqual(tokenize(' 12+x_1\t*(\n_y)'), [
    { kind: TokenKind.NUMBER, text: '12' },
    { kind: TokenKind.OPERATOR, text: '+' },
    { kind: TokenKind.IDENTIFIER, text: 'x_1' },
    { kind: TokenKind.OPERATOR, text: '*' },
    { kind: TokenKind.OPERATOR, text: '(' },
    { kind: TokenKind.IDENTIFIER, text: '_y' },
    { kind: TokenKind.OPERATOR, text: ')' },
  ]);
});

test('tokenize rejects bad characters and huge literals', () => {
  for (const source of ['2 $ 3', '1.5', 'é', '\u212a', '9007199254740992', '9007199254740993']) {
    assert.throws(() => tokenize(source), ExpressionSyntaxError, source);
  }
});

test('parse builds the expected tree', () => {
  assert.deepEqual(parse('1 + 2 * x'), new Add(new NumberLiteral(1), new Multiply(new NumberLiteral(2), new Variable('x'))));
  assert.deepEqual(parse('-(a - 1)'), new Negate(new Subtract(new Variable('a'), new NumberLiteral(1))));
});

test('precedence, associativity and canonical form', () => {
  const cases = [
    ['1 + 2 * 3', '(1 + (2 * 3))', 7],
    ['(1 + 2) * 3', '((1 + 2) * 3)', 9],
    ['10 - 3 - 2', '((10 - 3) - 2)', 5],
    ['100 / 10 / 5', '((100 / 10) / 5)', 2],
    ['-7 / 2', '((-7) / 2)', -3],
    ['7 / -2', '(7 / (-2))', -3],
    ['--4', '(-(-4))', 4],
    ['((7))', '7', 7],
  ];
  for (const [source, canonical, value] of cases) {
    const tree = parse(source);
    assert.equal(tree.toString(), canonical);
    assert.equal(`${tree}`, canonical);
    assert.equal(tree.evaluate({}), value, source);
  }
});

test('canonical string parses back to the same tree', () => {
  const tree = parse('a * -b + c / (d - 1)');
  assert.deepEqual(parse(tree.toString()), tree);
});

test('one tree serves many contexts, objects or Maps', () => {
  const tree = parse('price * qty');
  assert.equal(tree.evaluate({ price: 1999, qty: 3 }), 5997);
  assert.equal(tree.evaluate(new Map([['price', 5], ['qty', 0]])), 0);
});

test('unknown variables: case sensitive, and inherited object keys do not count', () => {
  assert.throws(() => evaluate('Price', { price: 1 }), UnknownVariableError);
  assert.throws(() => evaluate('toString + 1', {}), UnknownVariableError);
});

test('division by zero', () => {
  for (const source of ['1 / 0', '1 / (2 - 2)', '0 * (1 / 0)']) {
    assert.throws(() => evaluate(source), DivisionByZeroError, source);
  }
});

test('syntax errors', () => {
  for (const source of ['', '  ', '1 +', '(1 + 2', '1 + 2)', '1 2', '* 3', '()', '3 (4)', '-']) {
    assert.throws(() => parse(source), ExpressionSyntaxError, JSON.stringify(source));
  }
});

test('all errors share one base class', () => {
  for (const source of ['1 +', 'x', '1 / 0']) {
    assert.throws(() => evaluate(source), ExpressionError);
  }
});

test('no negative zero leaks out', () => {
  assert.ok(Object.is(evaluate('-0'), 0));
  assert.ok(Object.is(evaluate('-1 / 2'), 0));
  assert.ok(Object.is(evaluate('-1 * 0'), 0));
});

test('nodes can be built by hand', () => {
  const tree = new Divide(new NumberLiteral(-9), new NumberLiteral(4));
  assert.equal(tree.toString(), '(-9 / 4)');
  assert.equal(tree.evaluate({}), -2);
});

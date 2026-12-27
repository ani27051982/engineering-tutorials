/**
 * Interpreter pattern: a tiny integer arithmetic language, parsed into a tree
 * of objects that evaluate themselves.
 *
 * `(price + 1) * qty` becomes
 * `new Multiply(new Add(new Variable('price'), new NumberLiteral(1)), new Variable('qty'))`,
 * and `evaluate({price: 9, qty: 2})` walks that tree. Parse once, evaluate
 * against many contexts.
 *
 * Pipeline: `tokenize` (text -> tokens), then a recursive-descent `Parser`
 * with one method per grammar rule:
 *
 *     expression := term (("+" | "-") term)*      left associative
 *     term       := unary (("*" | "/") unary)*    left associative
 *     unary      := "-" unary | primary           binds tightest
 *     primary    := NUMBER | IDENTIFIER | "(" expression ")"
 *
 * Numbers are JavaScript numbers holding whole values; literals are limited
 * to Number.MAX_SAFE_INTEGER (2^53 - 1) so every literal is exact. A result
 * beyond that range is not checked and may lose precision, as any JavaScript
 * number does (the shared fixtures stay inside it). Division
 * truncates toward zero (`Math.trunc`). The number node is called
 * `NumberLiteral` so that it never shadows the global `Number`. Matches
 * `fixtures/regression/interpreter.json`.
 *
 * @module behavioral/interpreter/expression
 *
 * @author Animesh Kumar Dubey
 */

/** Largest number literal: 2^53 - 1. */
export const MAX_LITERAL = Number.MAX_SAFE_INTEGER;

/** Most tokens one expression may have; every operator adds a level to the tree. */
export const MAX_TOKENS = 1000;

/** Deepest nesting of parentheses and unary minus, counted together. */
export const MAX_NESTING = 100;

/** Token kinds. */
export const TokenKind = Object.freeze({ NUMBER: 'number', IDENTIFIER: 'identifier', OPERATOR: 'operator' });

/** Base class of every interpreter error. */
export class ExpressionError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'ExpressionError';
  }
}

/** The text is not a valid expression. */
export class ExpressionSyntaxError extends ExpressionError {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'ExpressionSyntaxError';
  }
}

/** The context has no value for a variable used by the expression. */
export class UnknownVariableError extends ExpressionError {
  /** @param {string} name */
  constructor(name) {
    super(`unknown variable: ${name}`);
    this.name = 'UnknownVariableError';
    this.variable = name;
  }
}

/** The right operand of `/` evaluated to 0. */
export class DivisionByZeroError extends ExpressionError {
  constructor() {
    super('division by zero');
    this.name = 'DivisionByZeroError';
  }
}

/**
 * @typedef {object} Token
 * @property {"number" | "identifier" | "operator"} kind
 * @property {string} text
 */

const isDigit = (ch) => ch >= '0' && ch <= '9';
// Explicit ASCII ranges: /\p{L}/ or toLowerCase tricks would accept "é" or the Kelvin sign.
const isIdentifierStart = (ch) => ch === '_' || (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z');

/**
 * Splits `source` into tokens, skipping spaces, tabs, CR and LF.
 * @param {string} source
 * @returns {Token[]}
 * @throws {ExpressionSyntaxError} for any other character or a literal above MAX_LITERAL
 */
export function tokenize(source) {
  const tokens = [];
  let i = 0;
  while (i < source.length) {
    const ch = source[i];
    if (ch === ' ' || ch === '\t' || ch === '\r' || ch === '\n') {
      i += 1;
    } else if (isDigit(ch)) {
      let j = i;
      while (j < source.length && isDigit(source[j])) j += 1;
      const digits = source.slice(i, j);
      // Compare as BigInt: Number('9007199254740993') already rounds to ...992.
      if (BigInt(digits) > BigInt(MAX_LITERAL)) throw new ExpressionSyntaxError(`number ${digits} is too large`);
      tokens.push(Object.freeze({ kind: TokenKind.NUMBER, text: digits }));
      i = j;
    } else if (isIdentifierStart(ch)) {
      let j = i;
      while (j < source.length && (isIdentifierStart(source[j]) || isDigit(source[j]))) j += 1;
      tokens.push(Object.freeze({ kind: TokenKind.IDENTIFIER, text: source.slice(i, j) }));
      i = j;
    } else if ('+-*/()'.includes(ch)) {
      tokens.push(Object.freeze({ kind: TokenKind.OPERATOR, text: ch }));
      i += 1;
    } else {
      throw new ExpressionSyntaxError(`unexpected character '${ch}' at position ${i}`);
    }
  }
  return tokens;
}

/**
 * A node of the expression tree.
 * @abstract
 */
export class Expression {
  /**
   * Computes the value with variables taken from `context`.
   * @abstract
   * @param {Record<string, number> | Map<string, number>} context
   * @returns {number}
   */
  evaluate(context) {
    throw new Error(`evaluate not implemented (${typeof context})`);
  }

  /**
   * Canonical, fully parenthesised text; parsing it again gives an equal tree.
   * @abstract
   * @returns {string}
   */
  toString() {
    throw new Error('toString not implemented');
  }
}

/** An integer literal. */
export class NumberLiteral extends Expression {
  /** @param {number} value whole number */
  constructor(value) {
    super();
    this.value = value;
    Object.freeze(this);
  }

  /** @inheritdoc */
  evaluate() {
    return this.value;
  }

  /** @inheritdoc */
  toString() {
    return String(this.value);
  }
}

/** A name looked up in the context at evaluation time. */
export class Variable extends Expression {
  /** @param {string} name */
  constructor(name) {
    super();
    this.name = name;
    Object.freeze(this);
  }

  /**
   * @param {Record<string, number> | Map<string, number>} context
   * @returns {number}
   * @throws {UnknownVariableError}
   */
  evaluate(context) {
    // Own properties only: a plain object would otherwise "know" toString or constructor.
    const value = context instanceof Map
      ? context.get(this.name)
      : Object.hasOwn(context, this.name) ? context[this.name] : undefined;
    if (value === undefined) throw new UnknownVariableError(this.name);
    return value;
  }

  /** @inheritdoc */
  toString() {
    return this.name;
  }
}

/** Unary minus. */
export class Negate extends Expression {
  /** @param {Expression} operand */
  constructor(operand) {
    super();
    this.operand = operand;
    Object.freeze(this);
  }

  /** @inheritdoc */
  evaluate(context) {
    return 0 - this.operand.evaluate(context); // 0 - x, not -x, so -0 never appears
  }

  /** @inheritdoc */
  toString() {
    return `(-${this.operand})`;
  }
}

/**
 * Shared shape of the binary operators: both operands are always evaluated,
 * left first, then combined by `apply`.
 * @abstract
 */
export class BinaryExpression extends Expression {
  /**
   * @param {Expression} left
   * @param {Expression} right
   */
  constructor(left, right) {
    super();
    this.left = left;
    this.right = right;
    Object.freeze(this);
  }

  /** @returns {string} the operator symbol */
  get symbol() {
    throw new Error('symbol not implemented');
  }

  /**
   * Combines two evaluated operands.
   * @abstract
   * @param {number} left
   * @param {number} right
   * @returns {number}
   */
  apply(left, right) {
    throw new Error(`apply not implemented (${left}, ${right})`);
  }

  /** @inheritdoc */
  evaluate(context) {
    const left = this.left.evaluate(context);
    return this.apply(left, this.right.evaluate(context));
  }

  /** @inheritdoc */
  toString() {
    return `(${this.left} ${this.symbol} ${this.right})`;
  }
}

/** `left + right`. */
export class Add extends BinaryExpression {
  /** @returns {string} */
  get symbol() { return '+'; }

  /** @inheritdoc */
  apply(left, right) { return left + right; }
}

/** `left - right`. */
export class Subtract extends BinaryExpression {
  /** @returns {string} */
  get symbol() { return '-'; }

  /** @inheritdoc */
  apply(left, right) { return left - right; }
}

/** `left * right`. */
export class Multiply extends BinaryExpression {
  /** @returns {string} */
  get symbol() { return '*'; }

  /** @inheritdoc */
  apply(left, right) { return left * right + 0; } // "+ 0": -1 * 0 is -0 in JavaScript
}

/** `left / right`, truncated toward zero. */
export class Divide extends BinaryExpression {
  /** @returns {string} */
  get symbol() { return '/'; }

  /**
   * @param {number} left
   * @param {number} right
   * @returns {number}
   * @throws {DivisionByZeroError}
   */
  apply(left, right) {
    if (right === 0) throw new DivisionByZeroError();
    // Math.trunc, not Math.floor: -7 / 2 must be -3. "+ 0" turns -0 into 0.
    return Math.trunc(left / right) + 0;
  }
}

const BINARY = new Map([['+', Add], ['-', Subtract], ['*', Multiply], ['/', Divide]]);

/** Recursive-descent parser: one method per grammar rule. */
export class Parser {
  #tokens;
  #pos = 0;
  #nesting = 0;

  /** @param {string} source tokenized immediately; parse with {@link Parser#parse} */
  constructor(source) {
    this.#tokens = tokenize(source);
  }

  /**
   * Parses the whole input.
   * @returns {Expression}
   * @throws {ExpressionSyntaxError} for empty input, a stray or missing token,
   *   tokens left over after a complete expression, more than MAX_TOKENS
   *   tokens or nesting deeper than MAX_NESTING
   */
  parse() {
    // Parser and tree are recursive: without limits a long or deeply nested
    // input exceeds the call stack instead of being a syntax error.
    if (this.#tokens.length > MAX_TOKENS) throw new ExpressionSyntaxError(`more than ${MAX_TOKENS} tokens`);
    const tree = this.#expression();
    if (this.#pos < this.#tokens.length) {
      throw new ExpressionSyntaxError(`unexpected '${this.#tokens[this.#pos].text}' after the expression`);
    }
    return tree;
  }

  #peekOperator(symbols) {
    const token = this.#tokens[this.#pos];
    return token && token.kind === TokenKind.OPERATOR && symbols.includes(token.text) ? token.text : null;
  }

  #enter() {
    this.#nesting += 1;
    if (this.#nesting > MAX_NESTING) throw new ExpressionSyntaxError(`nested deeper than ${MAX_NESTING} levels`);
  }

  #expression() {
    let node = this.#term();
    // A loop, not right recursion, is what makes "10 - 3 - 2" mean (10 - 3) - 2.
    for (let op = this.#peekOperator('+-'); op !== null; op = this.#peekOperator('+-')) {
      this.#pos += 1;
      node = new (BINARY.get(op))(node, this.#term());
    }
    return node;
  }

  #term() {
    let node = this.#unary();
    for (let op = this.#peekOperator('*/'); op !== null; op = this.#peekOperator('*/')) {
      this.#pos += 1;
      node = new (BINARY.get(op))(node, this.#unary());
    }
    return node;
  }

  #unary() {
    if (this.#peekOperator('-') !== null) {
      this.#pos += 1;
      this.#enter();
      const operand = this.#unary();
      this.#nesting -= 1;
      return new Negate(operand);
    }
    return this.#primary();
  }

  #primary() {
    const token = this.#tokens[this.#pos];
    if (token === undefined) throw new ExpressionSyntaxError('unexpected end of input');
    this.#pos += 1;
    if (token.kind === TokenKind.NUMBER) return new NumberLiteral(Number(token.text));
    if (token.kind === TokenKind.IDENTIFIER) return new Variable(token.text);
    if (token.text === '(') {
      this.#enter();
      const inner = this.#expression();
      if (this.#peekOperator(')') === null) throw new ExpressionSyntaxError("expected ')'");
      this.#pos += 1;
      this.#nesting -= 1;
      return inner;
    }
    throw new ExpressionSyntaxError(`unexpected '${token.text}'`);
  }
}

/**
 * Parses `source` into an expression tree.
 * @param {string} source
 * @returns {Expression}
 * @throws {ExpressionSyntaxError}
 */
export function parse(source) {
  return new Parser(source).parse();
}

/**
 * Parses and evaluates in one call (parse once and keep the tree when
 * evaluating often).
 * @param {string} source
 * @param {Record<string, number> | Map<string, number>} [context]
 * @returns {number}
 * @throws {ExpressionError}
 */
export function evaluate(source, context = {}) {
  return parse(source).evaluate(context);
}

/**
 * Runnable demo: tokenizes and parses a pricing rule once, prints its
 * canonical tree, then evaluates the same tree with different contexts
 * (a plain object and a `Map`). Shows precedence, unary minus, truncating
 * division, and the three errors: a syntax error, an unknown variable and
 * division by zero.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node behavioral/interpreter/expression.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Interpreter: integer expressions ==');
  const source = 'price * qty - qty / 10 * price';
  console.log(`tokenize('(a + 1) * b') -> ${tokenize('(a + 1) * b').map((t) => `${t.kind}:${t.text}`).join(' ')}`);
  // Parse once, keep the tree, evaluate it as often as needed.
  const rule = parse(source);
  console.log(`parse('${source}') -> ${rule} (${rule.constructor.name} at the root)`);
  console.log(`evaluate({ price: 1000, qty: 25 }) -> ${rule.evaluate({ price: 1000, qty: 25 })} (every tenth item free)`);
  console.log(`evaluate(Map price=250 qty=9) -> ${rule.evaluate(new Map([['price', 250], ['qty', 9]]))}`);
  for (const text of ['2 + 3 * 4', '(2 + 3) * 4', '-7 / 2', '--5', '0 * -1']) {
    console.log(`evaluate('${text}') -> ${evaluate(text)} as ${parse(text)}`);
  }
  const attempts = [
    ["parse('2 +')", () => parse('2 +')],
    ["parse('3 $ 4')", () => parse('3 $ 4')],
    ["evaluate('x + 1', {})", () => evaluate('x + 1', {})],
    ["evaluate('toString', {})", () => evaluate('toString', {})],
    ["evaluate('10 / (5 - 5)')", () => evaluate('10 / (5 - 5)')],
  ];
  for (const [label, attempt] of attempts) {
    try {
      attempt();
    } catch (err) {
      console.log(`${label} -> error: ${err.name}: ${err.message}`);
    }
  }
}

if (process.argv[1] === import.meta.filename) main();

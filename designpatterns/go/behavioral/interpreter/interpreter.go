// Package interpreter shows the Interpreter pattern with a tiny integer
// arithmetic language. Each grammar rule is a type implementing Expression,
// and each type evaluates itself: "(price + 1) * qty" becomes
//
//	Multiply{Add{Variable{"price"}, Number{1}}, Variable{"qty"}}
//
// and Eval(map[string]int64{"price": 9, "qty": 2}) walks that tree. Parse
// once, evaluate against many contexts.
//
// Tokenize turns text into tokens; Parse is a recursive-descent parser with
// one function per grammar rule:
//
//	expression := term (("+" | "-") term)*      left associative
//	term       := unary (("*" | "/") unary)*    left associative
//	unary      := "-" unary | primary           binds tightest
//	primary    := NUMBER | IDENTIFIER | "(" expression ")"
//
// Values are int64. Division truncates toward zero, which is what Go's / does.
// Arithmetic outside the int64 range wraps around (Go's rule); the shared
// fixtures stay within ±(2^53 - 1). Results match
// fixtures/regression/interpreter.json.
//
// Author: Animesh Kumar Dubey
package interpreter

import (
	"errors"
	"fmt"
	"strconv"
	"strings"
)

// Sentinel errors; test them with errors.Is.
var (
	ErrSyntax          = errors.New("interpreter: syntax error")
	ErrUnknownVariable = errors.New("interpreter: unknown variable")
	ErrDivisionByZero  = errors.New("interpreter: division by zero")
)

// MaxLiteral is the largest number literal, 2^53 - 1, so JavaScript and R
// can hold every literal exactly.
const MaxLiteral = 1<<53 - 1

// Limits of one expression. Parser and tree are recursive; without limits,
// input of a few megabytes exceeds the maximum goroutine stack, which ends the
// whole process and cannot be recovered.
const (
	MaxTokens  = 1000 // every operator adds a level to the tree
	MaxNesting = 100  // parentheses and unary minus, counted together
)

// TokenKind says what a token is.
type TokenKind int

// The three token kinds.
const (
	TokenNumber TokenKind = iota
	TokenIdentifier
	TokenOperator
)

// Token is one token of the source text.
type Token struct {
	Kind TokenKind
	Text string
}

func isDigit(ch byte) bool { return ch >= '0' && ch <= '9' }

// isIdentStart uses explicit ASCII ranges: unicode.IsLetter would accept "é".
func isIdentStart(ch byte) bool {
	return ch == '_' || (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
}

// Tokenize splits source into tokens, skipping spaces, tabs, CR and LF. Any
// other character, or a literal above MaxLiteral, is an ErrSyntax. Bytes are
// scanned, not runes: a multi-byte UTF-8 character fails on its first byte.
func Tokenize(source string) ([]Token, error) {
	var tokens []Token
	for i := 0; i < len(source); {
		ch := source[i]
		switch {
		case ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n':
			i++
		case isDigit(ch):
			j := i
			for j < len(source) && isDigit(source[j]) {
				j++
			}
			// ParseInt fails beyond int64, which is also "too large".
			if v, err := strconv.ParseInt(source[i:j], 10, 64); err != nil || v > MaxLiteral {
				return nil, fmt.Errorf("%w: number %s is too large", ErrSyntax, source[i:j])
			}
			tokens = append(tokens, Token{TokenNumber, source[i:j]})
			i = j
		case isIdentStart(ch):
			j := i
			for j < len(source) && (isIdentStart(source[j]) || isDigit(source[j])) {
				j++
			}
			tokens = append(tokens, Token{TokenIdentifier, source[i:j]})
			i = j
		case strings.IndexByte("+-*/()", ch) >= 0:
			tokens = append(tokens, Token{TokenOperator, string(ch)})
			i++
		default:
			return nil, fmt.Errorf("%w: unexpected character %q at position %d", ErrSyntax, ch, i)
		}
	}
	return tokens, nil
}

// Expression is a node of the tree. String returns the canonical, fully
// parenthesised text; parsing it again gives an equal tree.
type Expression interface {
	Eval(ctx map[string]int64) (int64, error)
	String() string
}

// Number is an integer literal.
type Number struct{ Value int64 }

// Eval returns the literal.
func (n Number) Eval(map[string]int64) (int64, error) { return n.Value, nil }

// String returns the digits.
func (n Number) String() string { return strconv.FormatInt(n.Value, 10) }

// Variable is a name looked up in the context at evaluation time.
type Variable struct{ Name string }

// Eval returns the context's value, or ErrUnknownVariable.
func (v Variable) Eval(ctx map[string]int64) (int64, error) {
	value, ok := ctx[v.Name]
	if !ok {
		return 0, fmt.Errorf("%w: %s", ErrUnknownVariable, v.Name)
	}
	return value, nil
}

// String returns the name.
func (v Variable) String() string { return v.Name }

// Negate is unary minus.
type Negate struct{ Operand Expression }

// Eval returns minus the operand.
func (n Negate) Eval(ctx map[string]int64) (int64, error) {
	v, err := n.Operand.Eval(ctx)
	return -v, err
}

// String returns "(-operand)".
func (n Negate) String() string { return "(-" + n.Operand.String() + ")" }

// evalBoth evaluates left, then right (always both), stopping at the first error.
func evalBoth(left, right Expression, ctx map[string]int64) (int64, int64, error) {
	l, err := left.Eval(ctx)
	if err != nil {
		return 0, 0, err
	}
	r, err := right.Eval(ctx)
	return l, r, err
}

func binaryString(left Expression, op string, right Expression) string {
	return "(" + left.String() + " " + op + " " + right.String() + ")"
}

// Add is left + right.
type Add struct{ Left, Right Expression }

// Eval returns the sum.
func (a Add) Eval(ctx map[string]int64) (int64, error) {
	l, r, err := evalBoth(a.Left, a.Right, ctx)
	return l + r, err
}

// String returns "(left + right)".
func (a Add) String() string { return binaryString(a.Left, "+", a.Right) }

// Subtract is left - right.
type Subtract struct{ Left, Right Expression }

// Eval returns the difference.
func (s Subtract) Eval(ctx map[string]int64) (int64, error) {
	l, r, err := evalBoth(s.Left, s.Right, ctx)
	return l - r, err
}

// String returns "(left - right)".
func (s Subtract) String() string { return binaryString(s.Left, "-", s.Right) }

// Multiply is left * right.
type Multiply struct{ Left, Right Expression }

// Eval returns the product.
func (m Multiply) Eval(ctx map[string]int64) (int64, error) {
	l, r, err := evalBoth(m.Left, m.Right, ctx)
	return l * r, err
}

// String returns "(left * right)".
func (m Multiply) String() string { return binaryString(m.Left, "*", m.Right) }

// Divide is left / right, truncated toward zero.
type Divide struct{ Left, Right Expression }

// Eval returns the quotient, or ErrDivisionByZero.
func (d Divide) Eval(ctx map[string]int64) (int64, error) {
	l, r, err := evalBoth(d.Left, d.Right, ctx)
	if err != nil {
		return 0, err
	}
	if r == 0 {
		return 0, fmt.Errorf("%w in %s", ErrDivisionByZero, d)
	}
	return l / r, nil // Go's / truncates toward zero, as the contract asks
}

// String returns "(left / right)".
func (d Divide) String() string { return binaryString(d.Left, "/", d.Right) }

// parser is the recursive-descent parser: one method per grammar rule.
type parser struct {
	tokens  []Token
	pos     int
	nesting int
}

func (p *parser) enter() error {
	if p.nesting++; p.nesting > MaxNesting {
		return fmt.Errorf("%w: nested deeper than %d levels", ErrSyntax, MaxNesting)
	}
	return nil
}

// Parse parses the whole of source into an expression tree. Empty input, a
// stray or missing token, tokens left over after a complete expression, more
// than MaxTokens tokens and nesting deeper than MaxNesting are ErrSyntax.
func Parse(source string) (Expression, error) {
	tokens, err := Tokenize(source)
	if err != nil {
		return nil, err
	}
	if len(tokens) > MaxTokens {
		return nil, fmt.Errorf("%w: more than %d tokens", ErrSyntax, MaxTokens)
	}
	p := &parser{tokens: tokens}
	tree, err := p.expression()
	if err != nil {
		return nil, err
	}
	if p.pos < len(p.tokens) {
		return nil, fmt.Errorf("%w: unexpected %q after the expression", ErrSyntax, p.tokens[p.pos].Text)
	}
	return tree, nil
}

// Evaluate parses and evaluates in one call. Parse once and keep the tree
// when evaluating often.
func Evaluate(source string, ctx map[string]int64) (int64, error) {
	tree, err := Parse(source)
	if err != nil {
		return 0, err
	}
	return tree.Eval(ctx)
}

// operator returns the operator at the current position if it is one of symbols.
func (p *parser) operator(symbols string) (string, bool) {
	if p.pos < len(p.tokens) && p.tokens[p.pos].Kind == TokenOperator && strings.Contains(symbols, p.tokens[p.pos].Text) {
		return p.tokens[p.pos].Text, true
	}
	return "", false
}

func (p *parser) expression() (Expression, error) {
	node, err := p.term()
	if err != nil {
		return nil, err
	}
	// A loop, not right recursion, is what makes "10 - 3 - 2" mean (10 - 3) - 2.
	for op, ok := p.operator("+-"); ok; op, ok = p.operator("+-") {
		p.pos++
		right, err := p.term()
		if err != nil {
			return nil, err
		}
		if op == "+" {
			node = Add{node, right}
		} else {
			node = Subtract{node, right}
		}
	}
	return node, nil
}

func (p *parser) term() (Expression, error) {
	node, err := p.unary()
	if err != nil {
		return nil, err
	}
	for op, ok := p.operator("*/"); ok; op, ok = p.operator("*/") {
		p.pos++
		right, err := p.unary()
		if err != nil {
			return nil, err
		}
		if op == "*" {
			node = Multiply{node, right}
		} else {
			node = Divide{node, right}
		}
	}
	return node, nil
}

func (p *parser) unary() (Expression, error) {
	if _, ok := p.operator("-"); ok {
		p.pos++
		if err := p.enter(); err != nil {
			return nil, err
		}
		operand, err := p.unary()
		if err != nil {
			return nil, err
		}
		p.nesting--
		return Negate{operand}, nil
	}
	return p.primary()
}

func (p *parser) primary() (Expression, error) {
	if p.pos >= len(p.tokens) {
		return nil, fmt.Errorf("%w: unexpected end of input", ErrSyntax)
	}
	tok := p.tokens[p.pos]
	p.pos++
	switch {
	case tok.Kind == TokenNumber:
		v, _ := strconv.ParseInt(tok.Text, 10, 64) // Tokenize already checked the range
		return Number{v}, nil
	case tok.Kind == TokenIdentifier:
		return Variable{tok.Text}, nil
	case tok.Text == "(":
		if err := p.enter(); err != nil {
			return nil, err
		}
		inner, err := p.expression()
		if err != nil {
			return nil, err
		}
		if _, ok := p.operator(")"); !ok {
			return nil, fmt.Errorf("%w: expected ')'", ErrSyntax)
		}
		p.pos++
		p.nesting--
		return inner, nil
	}
	return nil, fmt.Errorf("%w: unexpected %q", ErrSyntax, tok.Text)
}

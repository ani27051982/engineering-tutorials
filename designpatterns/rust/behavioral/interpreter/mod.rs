//! # Interpreter
//!
//! A tiny integer arithmetic language. Each grammar rule is a variant of
//! [`Expression`], and each variant evaluates itself: `"(price + 1) * qty"`
//! becomes
//!
//! ```text
//! Multiply(Add(Variable("price"), Number(1)), Variable("qty"))
//! ```
//!
//! and [`Expression::evaluate`] walks that tree against a variable context.
//! Parse once, evaluate many times.
//!
//! [`tokenize`] turns text into [`Token`]s; [`parse`] is a recursive-descent
//! parser with one function per grammar rule:
//!
//! ```text
//! expression := term (("+" | "-") term)*      left associative
//! term       := unary (("*" | "/") unary)*    left associative
//! unary      := "-" unary | primary           binds tightest
//! primary    := NUMBER | IDENTIFIER | "(" expression ")"
//! ```
//!
//! Values are `i64`. Division truncates toward zero, which is Rust's own `/`.
//! Arithmetic that leaves the `i64` range is [`InterpreterError::Overflow`]
//! (Rust would panic in debug builds and wrap in release builds; an error is
//! the same in both). Results match
//! `designpatterns/fixtures/regression/interpreter.json`.
//!
//! Rust note: the classic pattern has one class per rule. In Rust the natural
//! form is one `enum` with a variant per rule and `match` in `evaluate`; the
//! compiler then checks that every rule is handled.
//!
//! Author: Animesh Kumar Dubey

use std::collections::HashMap;
use std::fmt;

/// The largest number literal, 2^53 − 1, so JavaScript and R can hold every
/// literal exactly.
pub const MAX_LITERAL: i64 = (1 << 53) - 1;

/// Most tokens one expression may have; every operator adds a level to the tree.
pub const MAX_TOKENS: usize = 1000;

/// Deepest nesting of parentheses and unary minus, counted together.
///
/// Parser and tree are recursive. Without limits, a long or deeply nested input
/// overflows the stack, which aborts the process and cannot be caught.
pub const MAX_NESTING: usize = 100;

/// What can go wrong when parsing or evaluating.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum InterpreterError {
    /// Malformed input: bad character, unexpected token or end, missing `)`.
    Syntax(String),
    /// The context has no value for this variable.
    UnknownVariable(String),
    /// The right operand of a division evaluated to 0.
    DivisionByZero,
    /// The result does not fit in an `i64`.
    Overflow,
}

impl fmt::Display for InterpreterError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            InterpreterError::Syntax(why) => write!(f, "syntax error: {why}"),
            InterpreterError::UnknownVariable(name) => write!(f, "unknown variable {name:?}"),
            InterpreterError::DivisionByZero => write!(f, "division by zero"),
            InterpreterError::Overflow => write!(f, "integer overflow"),
        }
    }
}

impl std::error::Error for InterpreterError {}

fn syntax<T>(why: impl Into<String>) -> Result<T, InterpreterError> {
    Err(InterpreterError::Syntax(why.into()))
}

/// One token of the source text.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Token {
    /// Digits, already checked to be at most [`MAX_LITERAL`].
    Number(i64),
    /// `[A-Za-z_][A-Za-z0-9_]*`, case sensitive.
    Identifier(String),
    /// One of `+ - * / ( )`.
    Operator(char),
}

/// Splits `source` into tokens; spaces, tabs, CR and LF are skipped.
///
/// # Errors
/// [`InterpreterError::Syntax`] for any other character or a literal above
/// [`MAX_LITERAL`].
pub fn tokenize(source: &str) -> Result<Vec<Token>, InterpreterError> {
    let chars: Vec<char> = source.chars().collect();
    let mut tokens = Vec::new();
    let mut i = 0;
    while i < chars.len() {
        let ch = chars[i];
        let start = i;
        if matches!(ch, ' ' | '\t' | '\r' | '\n') {
            i += 1;
        } else if ch.is_ascii_digit() {
            while i < chars.len() && chars[i].is_ascii_digit() {
                i += 1;
            }
            let text: String = chars[start..i].iter().collect();
            // Parse as u128 so that even a very long literal is reported as
            // "too large" rather than failing in parse::<i64>().
            match text.parse::<u128>() {
                Ok(v) if v <= MAX_LITERAL as u128 => tokens.push(Token::Number(v as i64)),
                _ => return syntax(format!("number literal {text} is too large")),
            }
        } else if ch.is_ascii_alphabetic() || ch == '_' {
            while i < chars.len() && (chars[i].is_ascii_alphanumeric() || chars[i] == '_') {
                i += 1;
            }
            tokens.push(Token::Identifier(chars[start..i].iter().collect()));
        } else if "+-*/()".contains(ch) {
            tokens.push(Token::Operator(ch));
            i += 1;
        } else {
            return syntax(format!("unexpected character {ch:?} at {i}"));
        }
    }
    Ok(tokens)
}

/// The expression tree: one variant per grammar rule.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Expression {
    /// An integer literal (or a negative value built by hand).
    Number(i64),
    /// A name looked up in the context.
    Variable(String),
    /// Unary minus.
    Negate(Box<Expression>),
    /// `left + right`.
    Add(Box<Expression>, Box<Expression>),
    /// `left - right`.
    Subtract(Box<Expression>, Box<Expression>),
    /// `left * right`.
    Multiply(Box<Expression>, Box<Expression>),
    /// `left / right`, truncated toward zero.
    Divide(Box<Expression>, Box<Expression>),
}

impl Expression {
    /// Evaluates the tree against `context`.
    ///
    /// Both operands of a binary node are always evaluated, left first, so
    /// `0 * (1 / 0)` is an error rather than a silent 0.
    ///
    /// # Errors
    /// [`InterpreterError::UnknownVariable`], [`InterpreterError::DivisionByZero`]
    /// or [`InterpreterError::Overflow`].
    pub fn evaluate(&self, context: &HashMap<String, i64>) -> Result<i64, InterpreterError> {
        use Expression::*;
        let both = |l: &Expression, r: &Expression| -> Result<(i64, i64), InterpreterError> {
            Ok((l.evaluate(context)?, r.evaluate(context)?))
        };
        let value = match self {
            Number(n) => Some(*n),
            Variable(name) => Some(
                *context
                    .get(name)
                    .ok_or_else(|| InterpreterError::UnknownVariable(name.clone()))?,
            ),
            Negate(e) => e.evaluate(context)?.checked_neg(),
            Add(l, r) => {
                let (a, b) = both(l, r)?;
                a.checked_add(b)
            }
            Subtract(l, r) => {
                let (a, b) = both(l, r)?;
                a.checked_sub(b)
            }
            Multiply(l, r) => {
                let (a, b) = both(l, r)?;
                a.checked_mul(b)
            }
            Divide(l, r) => {
                let (a, b) = both(l, r)?;
                if b == 0 {
                    return Err(InterpreterError::DivisionByZero);
                }
                // checked_div is None only for i64::MIN / -1 here.
                a.checked_div(b)
            }
        };
        value.ok_or(InterpreterError::Overflow)
    }
}

/// The canonical, fully parenthesised form: `(1 + (2 * 3))`, `(-x)`. Parsing
/// it again gives an equal tree.
impl fmt::Display for Expression {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        use Expression::*;
        match self {
            Number(n) => write!(f, "{n}"),
            Variable(name) => write!(f, "{name}"),
            Negate(e) => write!(f, "(-{e})"),
            Add(l, r) => write!(f, "({l} + {r})"),
            Subtract(l, r) => write!(f, "({l} - {r})"),
            Multiply(l, r) => write!(f, "({l} * {r})"),
            Divide(l, r) => write!(f, "({l} / {r})"),
        }
    }
}

/// Recursive-descent parser: one method per grammar rule.
struct Parser {
    tokens: Vec<Token>,
    pos: usize,
    nesting: usize,
}

impl Parser {
    fn peek_operator(&self, symbols: &str) -> Option<char> {
        match self.tokens.get(self.pos) {
            Some(Token::Operator(c)) if symbols.contains(*c) => Some(*c),
            _ => None,
        }
    }

    fn enter(&mut self) -> Result<(), InterpreterError> {
        self.nesting += 1;
        if self.nesting > MAX_NESTING {
            return syntax(format!("nested deeper than {MAX_NESTING} levels"));
        }
        Ok(())
    }

    // A loop, not right recursion: `term ("-" expression)?` would parse
    // 10 - 3 - 2 as 10 - (3 - 2).
    fn expression(&mut self) -> Result<Expression, InterpreterError> {
        let mut node = self.term()?;
        while let Some(op) = self.peek_operator("+-") {
            self.pos += 1;
            let right = Box::new(self.term()?);
            node = if op == '+' {
                Expression::Add(Box::new(node), right)
            } else {
                Expression::Subtract(Box::new(node), right)
            };
        }
        Ok(node)
    }

    fn term(&mut self) -> Result<Expression, InterpreterError> {
        let mut node = self.unary()?;
        while let Some(op) = self.peek_operator("*/") {
            self.pos += 1;
            let right = Box::new(self.unary()?);
            node = if op == '*' {
                Expression::Multiply(Box::new(node), right)
            } else {
                Expression::Divide(Box::new(node), right)
            };
        }
        Ok(node)
    }

    fn unary(&mut self) -> Result<Expression, InterpreterError> {
        if self.peek_operator("-").is_some() {
            self.pos += 1;
            self.enter()?;
            let operand = self.unary()?;
            self.nesting -= 1;
            return Ok(Expression::Negate(Box::new(operand)));
        }
        self.primary()
    }

    fn primary(&mut self) -> Result<Expression, InterpreterError> {
        let token = self.tokens.get(self.pos).cloned();
        self.pos += 1;
        match token {
            None => syntax("unexpected end of input"),
            Some(Token::Number(n)) => Ok(Expression::Number(n)),
            Some(Token::Identifier(name)) => Ok(Expression::Variable(name)),
            Some(Token::Operator('(')) => {
                self.enter()?;
                let inner = self.expression()?;
                if self.peek_operator(")").is_none() {
                    return syntax("expected ')'");
                }
                self.pos += 1;
                self.nesting -= 1;
                Ok(inner)
            }
            Some(Token::Operator(c)) => syntax(format!("unexpected {c:?}")),
        }
    }
}

/// Parses the whole of `source` into an expression tree.
///
/// ```
/// use designpatterns::behavioral::interpreter::parse;
/// use std::collections::HashMap;
/// let rule = parse("price * qty - qty / 10 * price").unwrap(); // every tenth item free
/// let ctx = HashMap::from([("price".to_string(), 1000), ("qty".to_string(), 25)]);
/// assert_eq!(rule.evaluate(&ctx), Ok(23000));
/// assert_eq!(rule.to_string(), "((price * qty) - ((qty / 10) * price))");
/// ```
///
/// # Errors
/// [`InterpreterError::Syntax`] for empty input, a stray or missing token,
/// tokens left over after a complete expression (`1 2`), more than
/// [`MAX_TOKENS`] tokens or nesting deeper than [`MAX_NESTING`].
pub fn parse(source: &str) -> Result<Expression, InterpreterError> {
    let tokens = tokenize(source)?;
    if tokens.len() > MAX_TOKENS {
        return syntax(format!("more than {MAX_TOKENS} tokens"));
    }
    let mut parser = Parser {
        tokens,
        pos: 0,
        nesting: 0,
    };
    let tree = parser.expression()?;
    if let Some(extra) = parser.tokens.get(parser.pos) {
        return syntax(format!("unexpected {extra:?} after the expression"));
    }
    Ok(tree)
}

/// Parses and evaluates in one call. Keep the tree from [`parse`] when the
/// same rule is evaluated often.
///
/// # Errors
/// Any [`InterpreterError`].
pub fn evaluate(source: &str, context: &HashMap<String, i64>) -> Result<i64, InterpreterError> {
    parse(source)?.evaluate(context)
}

#[cfg(test)]
mod tests {
    use super::*;
    use Expression::*;

    fn ctx(pairs: &[(&str, i64)]) -> HashMap<String, i64> {
        pairs.iter().map(|(k, v)| (k.to_string(), *v)).collect()
    }

    fn eval(source: &str) -> Result<i64, InterpreterError> {
        evaluate(source, &HashMap::new())
    }

    #[test]
    fn tokenize_kinds_and_whitespace() {
        assert_eq!(
            tokenize(" a1_+\t(42)\r\n").unwrap(),
            [
                Token::Identifier("a1_".into()),
                Token::Operator('+'),
                Token::Operator('('),
                Token::Number(42),
                Token::Operator(')'),
            ]
        );
        assert_eq!(tokenize("").unwrap(), []);
    }

    #[test]
    fn tokenize_rejects_bad_characters_and_huge_literals() {
        for bad in [
            "2 $ 3",
            "1.5",
            "é",
            "9007199254740992",
            "99999999999999999999999999999999999999999",
        ] {
            assert!(
                matches!(tokenize(bad), Err(InterpreterError::Syntax(_))),
                "{bad}"
            );
        }
        assert_eq!(
            tokenize("9007199254740991").unwrap(),
            [Token::Number(MAX_LITERAL)]
        );
    }

    #[test]
    fn parse_builds_the_expected_tree() {
        assert_eq!(
            parse("(a + 1) * -b").unwrap(),
            Multiply(
                Box::new(Add(Box::new(Variable("a".into())), Box::new(Number(1)))),
                Box::new(Negate(Box::new(Variable("b".into()))))
            )
        );
    }

    #[test]
    fn precedence_associativity_and_canonical_form() {
        for (src, canonical, value) in [
            ("1 + 2 * 3", "(1 + (2 * 3))", 7),
            ("(1 + 2) * 3", "((1 + 2) * 3)", 9),
            ("10 - 3 - 2", "((10 - 3) - 2)", 5),
            ("100 / 10 / 5", "((100 / 10) / 5)", 2),
            ("-2 * -3", "((-2) * (-3))", 6),
            ("--4", "(-(-4))", 4),
            ("((7))", "7", 7),
        ] {
            let tree = parse(src).unwrap();
            assert_eq!(tree.to_string(), canonical, "{src}");
            assert_eq!(tree.evaluate(&HashMap::new()), Ok(value), "{src}");
        }
    }

    #[test]
    fn canonical_string_parses_back_to_the_same_tree() {
        let tree = parse("a * (b - -c) / 4 + 1").unwrap();
        assert_eq!(parse(&tree.to_string()).unwrap(), tree);
    }

    #[test]
    fn division_truncates_toward_zero() {
        assert_eq!(eval("-7 / 2"), Ok(-3));
        assert_eq!(eval("7 / -2"), Ok(-3));
        assert_eq!(eval("-7 / -2"), Ok(3));
    }

    #[test]
    fn one_tree_serves_many_contexts() {
        let tree = parse("x * x").unwrap();
        assert_eq!(tree.evaluate(&ctx(&[("x", 3)])), Ok(9));
        assert_eq!(tree.evaluate(&ctx(&[("x", -4)])), Ok(16));
    }

    #[test]
    fn unknown_variable_is_case_sensitive() {
        assert_eq!(
            evaluate("Price", &ctx(&[("price", 1)])),
            Err(InterpreterError::UnknownVariable("Price".into()))
        );
    }

    #[test]
    fn division_by_zero_even_when_the_left_side_is_zero() {
        for src in ["1 / 0", "0 * (1 / 0)", "1 / (2 - 2)"] {
            assert_eq!(eval(src), Err(InterpreterError::DivisionByZero), "{src}");
        }
    }

    #[test]
    fn syntax_errors() {
        for src in [
            "", "   ", "1 +", "(1 + 2", "1 + 2)", "1 2", "* 3", "()", "3 (4)", "-",
        ] {
            assert!(
                matches!(parse(src), Err(InterpreterError::Syntax(_))),
                "{src:?}"
            );
        }
    }

    #[test]
    fn overflow_is_an_error_not_a_panic_or_a_wrap() {
        let big = ctx(&[("x", MAX_LITERAL)]);
        assert_eq!(evaluate("x * x", &big), Err(InterpreterError::Overflow));
        let min = HashMap::from([("m".to_string(), i64::MIN)]);
        assert_eq!(evaluate("m / -1", &min), Err(InterpreterError::Overflow));
        assert_eq!(evaluate("-m", &min), Err(InterpreterError::Overflow));
    }

    #[test]
    fn nodes_can_be_built_by_hand() {
        let tree = Divide(Box::new(Number(-9)), Box::new(Number(4)));
        assert_eq!(tree.to_string(), "(-9 / 4)");
        assert_eq!(tree.evaluate(&HashMap::new()), Ok(-2));
    }
}

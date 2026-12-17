//! Interpreter expressions as Strategy pricing rules and inside a new Visitor.
//!
//! * `ExpressionPricing` adapts a parsed rule over `unit` and `qty` to the
//!   strategy lesson's `PricingStrategy`, so a rule written as text in a
//!   config file drops into the existing `Checkout`.
//! * `ExpressionShipping` is a new cart operation (no item type changes)
//!   whose per-kind rules are expressions over `price` and `weight`.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::HashMap;

use designpatterns::behavioral::interpreter::{parse, Expression, InterpreterError};
use designpatterns::behavioral::strategy::{
    BulkDiscount, Checkout, PercentageDiscount, PricingStrategy,
};
use designpatterns::behavioral::visitor::{
    Book, CartItem, CartVisitor, Electronics, Food, ShippingVisitor, ShoppingCart,
};

/// A pricing strategy whose formula is an interpreted expression.
///
/// `PricingStrategy::price_cents` cannot fail, so the rule is checked when it
/// is loaded: it must parse and may only use `unit` and `qty`. What is left
/// (a division by zero or a negative total for some input) is kept in
/// `error` and the price is 0, so the caller can refuse the order.
struct ExpressionPricing {
    rule: Expression,
    error: RefCell<Option<InterpreterError>>,
}

impl ExpressionPricing {
    fn new(source: &str) -> Result<Self, InterpreterError> {
        let rule = parse(source)?;
        only_variables(&rule, &["unit", "qty"])?;
        Ok(ExpressionPricing {
            rule,
            error: RefCell::new(None),
        })
    }
}

/// The tree is plain data, so a rule can be inspected before it ever runs.
fn only_variables(e: &Expression, allowed: &[&str]) -> Result<(), InterpreterError> {
    match e {
        Expression::Number(_) => Ok(()),
        Expression::Variable(name) if allowed.contains(&name.as_str()) => Ok(()),
        Expression::Variable(name) => Err(InterpreterError::UnknownVariable(name.clone())),
        Expression::Negate(inner) => only_variables(inner, allowed),
        Expression::Add(l, r)
        | Expression::Subtract(l, r)
        | Expression::Multiply(l, r)
        | Expression::Divide(l, r) => {
            only_variables(l, allowed)?;
            only_variables(r, allowed)
        }
    }
}

impl PricingStrategy for ExpressionPricing {
    fn name(&self) -> &'static str {
        "expression"
    }

    fn price_cents(&self, unit_cents: u64, quantity: u64) -> u64 {
        let ctx = HashMap::from([
            ("unit".to_string(), unit_cents as i64),
            ("qty".to_string(), quantity as i64),
        ]);
        match self.rule.evaluate(&ctx).map(u64::try_from) {
            Ok(Ok(total)) => total,
            Ok(Err(_)) => {
                *self.error.borrow_mut() = Some(InterpreterError::Overflow);
                0
            }
            Err(e) => {
                *self.error.borrow_mut() = Some(e);
                0
            }
        }
    }
}

#[test]
fn expression_rule_is_a_drop_in_pricing_strategy() {
    let mut checkout = Checkout::new(Box::new(
        ExpressionPricing::new("unit * qty - qty / 10 * unit").unwrap(),
    ));
    assert_eq!(checkout.total(1000, 25), 23000); // 25 units, 2 free
    assert_eq!(checkout.total(1000, 9), 9000);
    assert_eq!(checkout.strategy_name(), "expression");
    checkout.set_strategy(Box::new(PercentageDiscount::new(10).unwrap()));
    assert_eq!(checkout.total(1000, 25), 22500);
}

#[test]
fn expression_matches_the_built_in_bulk_strategy_above_the_threshold() {
    let as_text = Checkout::new(Box::new(
        ExpressionPricing::new("(unit - 100) * qty").unwrap(),
    ));
    let bulk = Checkout::new(Box::new(BulkDiscount::new(10, 100)));
    for qty in [10, 11, 50] {
        assert_eq!(as_text.total(1000, qty), bulk.total(1000, qty), "qty {qty}");
    }
}

#[test]
fn a_bad_rule_is_rejected_when_it_is_loaded_not_at_checkout() {
    assert!(matches!(
        ExpressionPricing::new("unit * * qty"),
        Err(InterpreterError::Syntax(_))
    ));
    assert!(matches!(
        ExpressionPricing::new("unit * quantity"),
        Err(InterpreterError::UnknownVariable(v)) if v == "quantity"
    ));
}

#[test]
fn a_runtime_failure_is_recorded_not_a_panic() {
    let rule = ExpressionPricing::new("unit / (qty - 1)").unwrap();
    assert_eq!(rule.price_cents(100, 1), 0);
    assert_eq!(*rule.error.borrow(), Some(InterpreterError::DivisionByZero));
}

/// Shipping from per-kind expression rules over `price` and `weight`; a new
/// visitor, no item type changed.
struct ExpressionShipping {
    rules: HashMap<&'static str, Expression>,
    per_item: Vec<i64>,
}

impl ExpressionShipping {
    fn new(rules: &[(&'static str, &str)]) -> Self {
        ExpressionShipping {
            rules: rules
                .iter()
                .map(|(k, src)| (*k, parse(src).unwrap()))
                .collect(),
            per_item: Vec::new(),
        }
    }

    fn charge(&mut self, kind: &str, item: &dyn CartItem) {
        let ctx = HashMap::from([
            ("price".to_string(), item.price_cents()),
            ("weight".to_string(), item.weight_grams()),
        ]);
        self.per_item
            .push(self.rules[kind].evaluate(&ctx).expect("rule evaluates"));
    }
}

impl CartVisitor for ExpressionShipping {
    fn visit_book(&mut self, book: &Book) {
        self.charge("book", book);
    }
    fn visit_electronics(&mut self, item: &Electronics) {
        self.charge("electronics", item);
    }
    fn visit_food(&mut self, item: &Food) {
        self.charge("food", item);
    }
}

#[test]
fn shipping_rules_as_expressions_in_a_new_visitor() {
    let mut cart = ShoppingCart::new();
    cart.add(Box::new(Book::new("Dune", 1999, 400).unwrap()))
        .add(Box::new(Electronics::new("Headphones", 4999, 250).unwrap()))
        .add(Box::new(Food::new("Coffee beans", 1250, 1000).unwrap()));
    let mut promo = ExpressionShipping::new(&[
        ("book", "199 + weight / 1000 * 100"),
        ("electronics", "price / 100 + 300"),
        ("food", "weight / 100 * 30"),
    ]);
    let mut standard = ShippingVisitor::default();
    cart.accept(&mut promo);
    cart.accept(&mut standard);
    assert_eq!(promo.per_item, [199, 349, 300]);
    assert_eq!(standard.per_item_cents(), [199, 599, 250]);
    assert_eq!(
        promo.per_item.iter().sum::<i64>() - standard.total_cents(),
        -200
    );
}

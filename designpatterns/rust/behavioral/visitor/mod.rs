//! # Visitor
//!
//! A [`ShoppingCart`] holds [`Book`], [`Electronics`] and [`Food`] items.
//! Operations over the cart (tax, shipping, weight, and any later one) are
//! visitors: types implementing [`CartVisitor`]. The item types never change
//! when an operation is added.
//!
//! Each item has [`CartItem::accept`], which calls the visitor method for its
//! own kind (`visitor.visit_book(self)`, ...). That is *double dispatch*: the
//! item's type picks the method, the visitor's type picks the code.
//!
//! Rust note: a single `enum Item { Book(..), .. }` with `match` is the usual
//! Rust answer and is just as exhaustive. The trait form is shown because it
//! is the classic pattern and keeps each item a separate type; the cost is the
//! same as in every language: a new item kind needs a new method on
//! [`CartVisitor`] and on every visitor.
//!
//! Money is `i64` cents and weight `i64` grams; constructors reject negative
//! values. Results match `designpatterns/fixtures/regression/visitor.json`.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Tax rate in percent per item kind.
pub const TAX_PERCENT: [(&str, i64); 3] = [("book", 0), ("electronics", 18), ("food", 5)];

/// An item could not be created.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum VisitorError {
    /// Empty name, negative price or negative weight.
    InvalidItem(String),
    /// [`create_item`] does not know this kind.
    UnknownKind(String),
}

impl fmt::Display for VisitorError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            VisitorError::InvalidItem(why) => write!(f, "invalid item: {why}"),
            VisitorError::UnknownKind(kind) => write!(f, "unknown item kind {kind:?}"),
        }
    }
}

impl std::error::Error for VisitorError {}

/// One operation over the cart: one method per item kind. Visitors keep their
/// own result, so the methods return nothing and take `&mut self`.
pub trait CartVisitor {
    /// Called for every [`Book`].
    fn visit_book(&mut self, book: &Book);
    /// Called for every [`Electronics`] item.
    fn visit_electronics(&mut self, item: &Electronics);
    /// Called for every [`Food`] item.
    fn visit_food(&mut self, item: &Food);
}

/// An element of the cart.
pub trait CartItem: fmt::Debug {
    /// Display name, never empty.
    fn name(&self) -> &str;
    /// Price in cents, `>= 0`.
    fn price_cents(&self) -> i64;
    /// Weight in grams, `>= 0`.
    fn weight_grams(&self) -> i64;
    /// Calls exactly one `visit_*` method of `visitor`: the one for this kind.
    fn accept(&self, visitor: &mut dyn CartVisitor);
}

fn check(name: &str, price_cents: i64, weight_grams: i64) -> Result<(), VisitorError> {
    if name.is_empty() {
        return Err(VisitorError::InvalidItem("name must not be empty".into()));
    }
    if price_cents < 0 || weight_grams < 0 {
        return Err(VisitorError::InvalidItem(
            "price and weight must not be negative".into(),
        ));
    }
    Ok(())
}

// The three item types differ only in their name and in which visitor method
// `accept` calls, so a macro writes them; the `accept` line is the pattern.
macro_rules! cart_item {
    ($(#[$doc:meta])* $ty:ident, $visit:ident) => {
        $(#[$doc])*
        #[derive(Debug, Clone, PartialEq, Eq)]
        pub struct $ty {
            name: String,
            price_cents: i64,
            weight_grams: i64,
        }

        impl $ty {
            /// A validated, immutable item.
            ///
            /// # Errors
            /// [`VisitorError::InvalidItem`] for an empty name or a negative number.
            pub fn new(name: &str, price_cents: i64, weight_grams: i64) -> Result<Self, VisitorError> {
                check(name, price_cents, weight_grams)?;
                Ok($ty { name: name.to_string(), price_cents, weight_grams })
            }
        }

        impl CartItem for $ty {
            fn name(&self) -> &str {
                &self.name
            }
            fn price_cents(&self) -> i64 {
                self.price_cents
            }
            fn weight_grams(&self) -> i64 {
                self.weight_grams
            }
            fn accept(&self, visitor: &mut dyn CartVisitor) {
                visitor.$visit(self)
            }
        }
    };
}

cart_item!(
    /// A book (tax 0 %).
    Book,
    visit_book
);
cart_item!(
    /// An electronics item (tax 18 %).
    Electronics,
    visit_electronics
);
cart_item!(
    /// A food item (tax 5 %).
    Food,
    visit_food
);

/// Builds an item by kind name: `"book"`, `"electronics"` or `"food"`.
///
/// # Errors
/// [`VisitorError::UnknownKind`] or [`VisitorError::InvalidItem`].
pub fn create_item(
    kind: &str,
    name: &str,
    price_cents: i64,
    weight_grams: i64,
) -> Result<Box<dyn CartItem>, VisitorError> {
    Ok(match kind {
        "book" => Box::new(Book::new(name, price_cents, weight_grams)?),
        "electronics" => Box::new(Electronics::new(name, price_cents, weight_grams)?),
        "food" => Box::new(Food::new(name, price_cents, weight_grams)?),
        other => return Err(VisitorError::UnknownKind(other.to_string())),
    })
}

/// The object structure: holds items and walks a visitor over them.
///
/// ```
/// use designpatterns::behavioral::visitor::*;
/// let mut cart = ShoppingCart::new();
/// cart.add(Box::new(Book::new("Dune", 1999, 400).unwrap()))
///     .add(Box::new(Food::new("Coffee", 1250, 1000).unwrap()));
/// let mut tax = TaxVisitor::default();
/// cart.accept(&mut tax);
/// assert_eq!(tax.per_item_cents(), [0, 63]);
/// assert_eq!(tax.total_cents(), 63);
/// ```
#[derive(Debug, Default)]
pub struct ShoppingCart {
    items: Vec<Box<dyn CartItem>>,
}

impl ShoppingCart {
    /// An empty cart.
    pub fn new() -> Self {
        Self::default()
    }

    /// Appends an item; returns the cart for chaining.
    pub fn add(&mut self, item: Box<dyn CartItem>) -> &mut Self {
        self.items.push(item);
        self
    }

    /// The items in insertion order.
    pub fn items(&self) -> &[Box<dyn CartItem>] {
        &self.items
    }

    /// Lets `visitor` see every item, in insertion order.
    pub fn accept(&self, visitor: &mut dyn CartVisitor) {
        for item in &self.items {
            item.accept(visitor);
        }
    }
}

/// `percent` of `amount`, rounded half up: adding 50 before the integer
/// division turns truncation into rounding for non-negative amounts. Whole
/// hundreds are handled apart, because `amount * percent` would overflow for
/// the largest amounts.
fn percent_half_up(amount: i64, percent: i64) -> i64 {
    amount / 100 * percent + (amount % 100 * percent + 50) / 100
}

/// `a / b` rounded up; the usual `(a + b - 1) / b` overflows for the largest `a`.
fn ceil_div(a: i64, b: i64) -> i64 {
    a / b + i64::from(a % b != 0)
}

fn rate(kind: &str) -> i64 {
    TAX_PERCENT
        .iter()
        .find(|(k, _)| *k == kind)
        .map(|(_, r)| *r)
        .expect("every kind has a rate")
}

/// Tax per item: book 0 %, electronics 18 %, food 5 %, rounded half up **per
/// item**. That is what a till does: two 10-cent food items pay 1 + 1 cents,
/// not round(0.5 + 0.5) = 1.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct TaxVisitor {
    amounts: Vec<i64>,
}

impl TaxVisitor {
    /// Tax of each visited item, in visit order.
    pub fn per_item_cents(&self) -> &[i64] {
        &self.amounts
    }

    /// Sum of the rounded item taxes.
    pub fn total_cents(&self) -> i64 {
        self.amounts.iter().sum()
    }
}

impl CartVisitor for TaxVisitor {
    fn visit_book(&mut self, book: &Book) {
        self.amounts
            .push(percent_half_up(book.price_cents(), rate("book")));
    }
    fn visit_electronics(&mut self, item: &Electronics) {
        self.amounts
            .push(percent_half_up(item.price_cents(), rate("electronics")));
    }
    fn visit_food(&mut self, item: &Food) {
        self.amounts
            .push(percent_half_up(item.price_cents(), rate("food")));
    }
}

/// Shipping per item, by weight: book 199 up to 500 g else 399; electronics
/// 499 + 100 per started kilogram; food 25 per started 100 g, at least 150.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct ShippingVisitor {
    amounts: Vec<i64>,
}

impl ShippingVisitor {
    /// Shipping of each visited item, in visit order.
    pub fn per_item_cents(&self) -> &[i64] {
        &self.amounts
    }

    /// Sum of the item shipping charges.
    pub fn total_cents(&self) -> i64 {
        self.amounts.iter().sum()
    }
}

impl CartVisitor for ShippingVisitor {
    fn visit_book(&mut self, book: &Book) {
        // 500 g exactly is still the light rate.
        self.amounts
            .push(if book.weight_grams() <= 500 { 199 } else { 399 });
    }
    fn visit_electronics(&mut self, item: &Electronics) {
        self.amounts
            .push(499 + 100 * ceil_div(item.weight_grams(), 1000));
    }
    fn visit_food(&mut self, item: &Food) {
        self.amounts
            .push((25 * ceil_div(item.weight_grams(), 100)).max(150));
    }
}

/// The operation "added later": total weight. No item type changed for it.
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct WeightVisitor {
    grams: i64,
}

impl WeightVisitor {
    /// Total weight of the visited items in grams.
    pub fn total_grams(&self) -> i64 {
        self.grams
    }
}

impl CartVisitor for WeightVisitor {
    fn visit_book(&mut self, book: &Book) {
        self.grams += book.weight_grams();
    }
    fn visit_electronics(&mut self, item: &Electronics) {
        self.grams += item.weight_grams();
    }
    fn visit_food(&mut self, item: &Food) {
        self.grams += item.weight_grams();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Records which method each item called: proves the double dispatch.
    #[derive(Default)]
    struct Recorder(Vec<String>);

    impl CartVisitor for Recorder {
        fn visit_book(&mut self, b: &Book) {
            self.0.push(format!("book:{}", b.name()));
        }
        fn visit_electronics(&mut self, e: &Electronics) {
            self.0.push(format!("electronics:{}", e.name()));
        }
        fn visit_food(&mut self, f: &Food) {
            self.0.push(format!("food:{}", f.name()));
        }
    }

    fn cart(items: &[(&str, &str, i64, i64)]) -> ShoppingCart {
        let mut cart = ShoppingCart::new();
        for (kind, name, price, weight) in items {
            cart.add(create_item(kind, name, *price, *weight).unwrap());
        }
        cart
    }

    #[test]
    fn accept_calls_the_method_for_the_items_own_kind_in_cart_order() {
        let c = cart(&[
            ("food", "Tea", 300, 100),
            ("book", "Dune", 1999, 400),
            ("electronics", "Cable", 250, 50),
        ]);
        let mut rec = Recorder::default();
        c.accept(&mut rec);
        assert_eq!(rec.0, ["food:Tea", "book:Dune", "electronics:Cable"]);
    }

    #[test]
    fn largest_price_and_weight_do_not_overflow() {
        // price * 18 would panic in a debug build and wrap in a release build.
        let c = cart(&[("electronics", "Yacht", i64::MAX, i64::MAX)]);
        let (mut tax, mut shipping) = (TaxVisitor::default(), ShippingVisitor::default());
        c.accept(&mut tax);
        c.accept(&mut shipping);
        assert_eq!(tax.per_item_cents(), [1_660_206_966_633_859_645]);
        assert_eq!(shipping.per_item_cents(), [922_337_203_685_478_099]);
    }

    #[test]
    fn tax_rates_per_kind_and_total() {
        let c = cart(&[
            ("book", "Dune", 1999, 400),
            ("electronics", "Headphones", 4999, 250),
            ("food", "Coffee", 1250, 1000),
        ]);
        let mut tax = TaxVisitor::default();
        c.accept(&mut tax);
        assert_eq!(tax.per_item_cents(), [0, 900, 63]);
        assert_eq!(tax.total_cents(), 963);
    }

    #[test]
    fn tax_rounds_half_up() {
        let c = cart(&[
            ("food", "Gum", 10, 1),         // 0.5 -> 1
            ("electronics", "Fuse", 25, 1), // 4.5 -> 5
            ("electronics", "Pin", 2, 1),   // 0.36 -> 0
        ]);
        let mut tax = TaxVisitor::default();
        c.accept(&mut tax);
        assert_eq!(tax.per_item_cents(), [1, 5, 0]);
    }

    #[test]
    fn shipping_boundaries() {
        let c = cart(&[
            ("book", "a", 1, 500),
            ("book", "b", 1, 501),
            ("electronics", "c", 1, 0),
            ("electronics", "d", 1, 1000),
            ("electronics", "e", 1, 1001),
            ("food", "f", 1, 600),
            ("food", "g", 1, 601),
        ]);
        let mut ship = ShippingVisitor::default();
        c.accept(&mut ship);
        assert_eq!(ship.per_item_cents(), [199, 399, 499, 599, 699, 150, 175]);
        assert_eq!(ship.total_cents(), 2720);
    }

    #[test]
    fn weight_visitor_is_a_new_operation_without_touching_items() {
        let c = cart(&[("book", "a", 1, 400), ("food", "b", 1, 250)]);
        let mut w = WeightVisitor::default();
        c.accept(&mut w);
        assert_eq!(w.total_grams(), 650);
    }

    #[test]
    fn empty_cart_gives_zero_totals() {
        let c = ShoppingCart::new();
        let (mut t, mut s, mut w) = (
            TaxVisitor::default(),
            ShippingVisitor::default(),
            WeightVisitor::default(),
        );
        c.accept(&mut t);
        c.accept(&mut s);
        c.accept(&mut w);
        assert_eq!(
            (t.total_cents(), s.total_cents(), w.total_grams()),
            (0, 0, 0)
        );
        assert!(t.per_item_cents().is_empty());
    }

    #[test]
    fn items_keeps_insertion_order() {
        let c = cart(&[("food", "x", 1, 1), ("book", "y", 2, 2)]);
        let names: Vec<&str> = c.items().iter().map(|i| i.name()).collect();
        assert_eq!(names, ["x", "y"]);
    }

    #[test]
    fn invalid_items_are_rejected() {
        assert!(matches!(
            Book::new("", 1, 1),
            Err(VisitorError::InvalidItem(_))
        ));
        assert!(matches!(
            Food::new("x", -1, 1),
            Err(VisitorError::InvalidItem(_))
        ));
        assert!(matches!(
            Electronics::new("x", 1, -1),
            Err(VisitorError::InvalidItem(_))
        ));
        assert_eq!(
            create_item("toy", "Ball", 1, 1).unwrap_err(),
            VisitorError::UnknownKind("toy".into())
        );
        // Zero is a valid price and weight (free samples ship too).
        assert!(Food::new("Sample", 0, 0).is_ok());
    }

    #[test]
    fn factory_builds_the_right_kind() {
        let mut rec = Recorder::default();
        for kind in ["book", "electronics", "food"] {
            create_item(kind, "n", 1, 1).unwrap().accept(&mut rec);
        }
        assert_eq!(rec.0, ["book:n", "electronics:n", "food:n"]);
    }
}

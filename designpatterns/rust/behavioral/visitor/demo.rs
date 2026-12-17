//! Runnable demo of the Visitor lesson: tax, shipping and weight are separate
//! visitors over the same `ShoppingCart`, so new operations need no item changes.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example behavioral_visitor
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::visitor::{
    create_item, Book, CartItem, CartVisitor, Electronics, Food, ShippingVisitor, ShoppingCart,
    TaxVisitor, WeightVisitor, TAX_PERCENT,
};

/// A visitor written outside the lesson: counts items per kind, to show
/// adding an operation without touching the item types.
#[derive(Default)]
struct KindCounter {
    books: usize,
    electronics: usize,
    food: usize,
}

impl CartVisitor for KindCounter {
    fn visit_book(&mut self, _book: &Book) {
        self.books += 1;
    }
    fn visit_electronics(&mut self, _item: &Electronics) {
        self.electronics += 1;
    }
    fn visit_food(&mut self, _item: &Food) {
        self.food += 1;
    }
}

/// Fills a cart with one item of each kind, runs every visitor, and shows the
/// errors for an invalid item and an unknown kind.
fn main() {
    println!("== Visitor (ShoppingCart) ==");
    println!("TAX_PERCENT -> {TAX_PERCENT:?}");

    let mut cart = ShoppingCart::new();
    for (kind, name, price, grams) in [
        ("book", "Dune", 1999, 400),
        ("electronics", "Headphones", 8999, 250),
        ("food", "Coffee", 1250, 1000),
    ] {
        match create_item(kind, name, price, grams) {
            Ok(item) => {
                cart.add(item);
            }
            Err(e) => println!("create_item({kind}) -> error: {e}"),
        }
    }
    let names: Vec<&str> = cart.items().iter().map(|i| i.name()).collect();
    println!("cart -> {names:?}");

    // Each visitor walks the same items; double dispatch picks visit_<kind>.
    let mut tax = TaxVisitor::default();
    cart.accept(&mut tax);
    println!(
        "TaxVisitor -> per item {:?}, total {}",
        tax.per_item_cents(),
        tax.total_cents()
    );

    let mut shipping = ShippingVisitor::default();
    cart.accept(&mut shipping);
    println!(
        "ShippingVisitor -> per item {:?}, total {}",
        shipping.per_item_cents(),
        shipping.total_cents()
    );

    let mut weight = WeightVisitor::default();
    cart.accept(&mut weight);
    println!("WeightVisitor -> total {} g", weight.total_grams());

    let mut kinds = KindCounter::default();
    cart.accept(&mut kinds);
    println!(
        "KindCounter (new visitor) -> books {}, electronics {}, food {}",
        kinds.books, kinds.electronics, kinds.food
    );

    // Edge case: visiting an empty cart gives zero totals.
    let mut empty_tax = TaxVisitor::default();
    ShoppingCart::new().accept(&mut empty_tax);
    println!("empty cart TaxVisitor total -> {}", empty_tax.total_cents());

    // Error paths.
    match Book::new("Free?", -1, 100) {
        Ok(b) => println!("Book::new(price -1) -> unexpected {}", b.name()),
        Err(e) => println!("Book::new(\"Free?\", -1, 100) -> error: {e}"),
    }
    match create_item("toy", "Ball", 500, 100) {
        Ok(i) => println!("create_item(\"toy\") -> unexpected {}", i.name()),
        Err(e) => println!("create_item(\"toy\", ..) -> error: {e}"),
    }
}

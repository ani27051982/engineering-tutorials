//! Visitor totals exported through the Template Method exporters.
//!
//! The cart is priced by two visitors (tax and shipping, one amount per
//! item); the per-item amounts become table rows, and the same rows go out
//! once as CSV and once as a Markdown table. Neither pattern knows about the
//! other: the visitors produce integers, the exporters consume strings.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::templatemethod::{create_exporter, CsvExporter, DataExporter};
use designpatterns::behavioral::visitor::{create_item, ShippingVisitor, ShoppingCart, TaxVisitor};

const COLUMNS: [&str; 4] = ["item", "price_cents", "tax_cents", "shipping_cents"];

/// One row per item plus a TOTAL row, all cells as text.
fn cart_report_rows(cart: &ShoppingCart) -> Vec<Vec<String>> {
    let (mut tax, mut shipping) = (TaxVisitor::default(), ShippingVisitor::default());
    cart.accept(&mut tax);
    cart.accept(&mut shipping);
    let mut rows: Vec<Vec<String>> = cart
        .items()
        .iter()
        .zip(tax.per_item_cents().iter().zip(shipping.per_item_cents()))
        .map(|(item, (t, s))| {
            vec![
                item.name().to_string(),
                item.price_cents().to_string(),
                t.to_string(),
                s.to_string(),
            ]
        })
        .collect();
    let total_price: i64 = cart.items().iter().map(|i| i.price_cents()).sum();
    rows.push(vec![
        "TOTAL".into(),
        total_price.to_string(),
        tax.total_cents().to_string(),
        shipping.total_cents().to_string(),
    ]);
    rows
}

fn sample_cart() -> ShoppingCart {
    let mut cart = ShoppingCart::new();
    cart.add(create_item("book", "Dune", 1999, 400).unwrap())
        .add(create_item("electronics", "Headphones", 4999, 250).unwrap())
        .add(create_item("food", "Coffee beans", 1250, 1000).unwrap());
    cart
}

#[test]
fn cart_report_as_csv() {
    let out = create_exporter("csv", &COLUMNS)
        .unwrap()
        .export(&cart_report_rows(&sample_cart()))
        .unwrap();
    assert_eq!(
        out.lines,
        [
            "item,price_cents,tax_cents,shipping_cents",
            "Dune,1999,0,199",
            "Headphones,4999,900,599",
            "Coffee beans,1250,63,250",
            "TOTAL,8248,963,1048",
        ]
    );
}

#[test]
fn cart_report_as_markdown() {
    let out = create_exporter("markdown", &COLUMNS)
        .unwrap()
        .export(&cart_report_rows(&sample_cart()))
        .unwrap();
    assert_eq!(
        out.lines,
        [
            "| item | price_cents | tax_cents | shipping_cents |",
            "| --- | --- | --- | --- |",
            "| Dune | 1999 | 0 | 199 |",
            "| Headphones | 4999 | 900 | 599 |",
            "| Coffee beans | 1250 | 63 | 250 |",
            "| TOTAL | 8248 | 963 | 1048 |",
            "",
            "_4 rows_",
        ]
    );
    assert_eq!(out.steps[out.steps.len() - 2..], ["footer", "close"]);
}

#[test]
fn item_names_with_commas_survive_the_csv_export() {
    let mut cart = ShoppingCart::new();
    cart.add(create_item("food", "Nuts, salted", 400, 200).unwrap());
    let out = CsvExporter::new(&COLUMNS, false)
        .unwrap()
        .export(&cart_report_rows(&cart))
        .unwrap();
    assert_eq!(
        out.lines,
        ["\"Nuts, salted\",400,20,150", "TOTAL,400,20,150"]
    );
}

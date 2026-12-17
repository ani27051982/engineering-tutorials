//! Runnable demo of the Backend for Frontend lesson: one catalog service, two
//! BFFs that shape the same products for a mobile app and a web page.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_backendforfrontend
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::rc::Rc;

use designpatterns::microservices::backendforfrontend::{
    CatalogService, MobileBff, Product, WebBff,
};

fn product(id: &str, name: &str, price_cents: u64, stock: u32) -> Product {
    Product {
        id: id.into(),
        name: name.into(),
        description: format!("{name}, light and durable"),
        price_cents,
        image_url: format!("https://img.example/{id}.jpg"),
        category: "shoes".into(),
        stock,
        weight_grams: 640,
    }
}

/// Lists and shows the same products through the mobile and web BFFs, then
/// shows a page past the end, an unknown product and a bad page size.
fn main() {
    println!("== Backend for Frontend ==");

    let catalog = Rc::new(CatalogService::new(vec![
        product("p1", "Runner", 8999, 12),
        product("p2", "Trail", 10999, 0),
        product("p3", "Sprint", 7999, 4),
    ]));
    println!("catalog count -> {}", catalog.count());

    let mobile = match MobileBff::new(Rc::clone(&catalog), MobileBff::DEFAULT_PAGE_SIZE) {
        Ok(m) => m,
        Err(e) => {
            println!("MobileBff::new -> error: {e}");
            return;
        }
    };
    // Mobile gets small cards and a cursor; no description, no stock count.
    for page in [1, 2] {
        match mobile.product_list(page) {
            Ok(p) => println!(
                "mobile.product_list({page}) -> {:?}, next_page {:?}",
                p.items
                    .iter()
                    .map(|c| format!("{} {} {}", c.id, c.price_cents, c.thumbnail_url))
                    .collect::<Vec<_>>(),
                p.next_page
            ),
            Err(e) => println!("mobile.product_list({page}) -> error: {e}"),
        }
    }
    println!(
        "mobile.product_detail(\"p2\") -> {:?}",
        mobile.product_detail("p2")
    );

    let web = match WebBff::new(
        Rc::clone(&catalog),
        WebBff::DEFAULT_PAGE_SIZE,
        WebBff::DEFAULT_RELATED_LIMIT,
    ) {
        Ok(w) => w,
        Err(e) => {
            println!("WebBff::new -> error: {e}");
            return;
        }
    };
    // Web gets full views, page counts and related products.
    match web.product_list(1) {
        Ok(p) => println!(
            "web.product_list(1) -> {} items, page {}/{}, total {}",
            p.items.len(),
            p.page,
            p.total_pages,
            p.total_items
        ),
        Err(e) => println!("web.product_list(1) -> error: {e}"),
    }
    match web.product_detail("p1") {
        Ok(d) => println!(
            "web.product_detail(\"p1\") -> {:?} in_stock {}, related {:?}",
            d.product.description,
            d.product.in_stock,
            d.related.iter().map(|r| r.id.as_str()).collect::<Vec<_>>()
        ),
        Err(e) => println!("web.product_detail(\"p1\") -> error: {e}"),
    }

    // Edge case and error paths.
    match mobile.product_list(5) {
        Ok(p) => println!(
            "mobile.product_list(5) -> {} items, next_page {:?}",
            p.items.len(),
            p.next_page
        ),
        Err(e) => println!("mobile.product_list(5) -> error: {e}"),
    }
    match web.product_detail("p9") {
        Ok(_) => println!("web.product_detail(\"p9\") -> unexpected ok"),
        Err(e) => println!("web.product_detail(\"p9\") -> error: {e}"),
    }
    match MobileBff::new(catalog, 0) {
        Ok(_) => println!("MobileBff::new(page size 0) -> unexpected ok"),
        Err(e) => println!("MobileBff::new(page size 0) -> error: {e}"),
    }
}
